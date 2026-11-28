-- ============================================================================
-- S6 · 评价与信用体系 —— 迁移
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 2026-11-22-s4-trust-governance.sql、2026-11-22-s5-liability.sql、
--          2026-11-24-s5-followup.sql
-- 特性   : 幂等。建表用 IF NOT EXISTS，加列/加索引前先查 information_schema，
--          重复执行不报错、不覆盖已有数据。
-- 影响   : t_review 加 14 列（不删不改既有列定义）；新建 t_review_appeal /
--          t_credit_event / t_user_credit；trade_order 加 due_at；
--          t_user.credit_score 仅改默认值，不映射、不回填。
-- 回滚   : 2026-11-26-s6-credit-rollback.sql
-- 日期   : 2026-11-26
-- ----------------------------------------------------------------------------
-- 为什么 t_review.score 是 NULL 而不是文档里的 NOT NULL DEFAULT 5：
--   库里已有 S4/S5 期间产生的一句话评价，它们没有星级。给历史行填 5 星等于
--   平台替用户编造了一次满分评价，口碑分会因此虚高，而且没有任何一行代码或
--   测试会报错——只有人肉看演示才会发现「这人 0 条有效评价却显示 5.00」。
--   NULL 就是明确的事实：这条评价来自没有星级的年代，不参与计分，但仍展示。
--
-- 为什么不动 t_user.credit_score 的定义、只改默认值：
--   S4 建它是为「信用分体系」预留，但 S5/S6 之前 Java 侧从未映射过它，
--   也就是说它没有任何读者。S6 的真值放在 t_user_credit.credit_score，
--   再把这个列接上就会造出「两列不一致时信谁」的问题。这里只做一件事：
--   把默认值从 5.00 改成贝叶斯先验 4.00，让将来万一有人误映射它时，
--   至少拿到的是先验值而不是「新号一律满分」。
--   用 SET DEFAULT 而不是 MODIFY：前者是元数据级操作，不重建表；
--   后者要重写整列定义，且与 S4 脚本的实际定义有任何差异就整条失败。
--
-- 说明：新增列一律追加在表尾，不写 AFTER。
--   列顺序对 JPA 映射和前端无影响，而 AFTER 会额外要求某个既有列一定存在，
--   一旦生产漏跑其中一段，整条 ALTER 会直接失败。
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

-- t_review 要一次加 14 列，合成的 ADD COLUMN 串会超过 GROUP_CONCAT 默认的
-- 1024 字节上限，被静默截断后 ALTER 会语法错误或直接少建列。
SET SESSION group_concat_max_len = 65535;

-- ----------------------------------------------------------------------------
-- 0. 预检：S4 / S5 载体必须已落库，否则这些增量无处挂载
-- ----------------------------------------------------------------------------
SELECT DATABASE() AS current_schema;

SET @s6_hosts = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME IN ('t_review', 't_user', 'trade_order', 't_penalty')
);

SELECT @s6_hosts AS found_host_tables,
       IF(@s6_hosts = 4,
          'OK：S4/S5 载体齐全，可以继续',
          'WARN：缺宿主表，请先按日期序执行 S4 与 S5 迁移') AS precheck;

-- 迁移前留痕：与末尾自检对照，确认本脚本没有动过任何既有行。
-- 这里绝不引用 score 等 S6 新列——首次执行时它们还不存在，会直接 Unknown column；
-- 而已跑过一遍的库上它又能通过，等于一个「只在第一次炸」的脚本，比不写更坏。
SELECT (SELECT COUNT(*) FROM t_review) AS review_before,
       (SELECT COUNT(*) FROM t_user)   AS user_before;


-- ============================================================================
-- 1. t_review：从「一段文字」升级为结构化评价
-- ============================================================================
-- 14 列分三类：
--   评分事实   score + 三项子分 + tags + images
--   治理状态   status（展示与计分许可）、weight（写入期已知可信度）、flags（命中的异常信号）
--   互动补记   reply / replied_at / reply_edit_count、append_content / appended_at
-- 关键取舍：
--   * score 可空且无默认值（见文件头说明）；三项子分同样可空——历史行为 NULL，
--     新表单也允许只打综合分。
--   * status 默认 VISIBLE：新提交默认可见，异常信号由服务层显式改写，
--     而不是靠数据库默认值把用户评价压住。
--   * weight 默认 1.00 是「可信度乘子」，只在写入期与人工处置时变更；
--     夜间重算只读它，绝不回写，否则定时任务会覆盖管理员的处置结论。
--   * content 保持 NOT NULL 不动：纯打星写空串。改可空要重建表，
--     而共享库只有 2 个连接，收益为零。
--   * 追加一次落在原行（append_content / appended_at），不新建行，
--     这样唯一键 uk_review_order_user(order_id, from_user_id) 的语义保持不变。
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @review_cols
FROM (
    SELECT 1  AS pos, 'score' AS name,
           'score TINYINT NULL COMMENT ''综合星级 1-5；NULL 表示 S6 之前的历史评价，不参与口碑分''' AS definition
    UNION ALL SELECT 2, 'score_quality',
           'score_quality TINYINT NULL COMMENT ''子分：质量是否达标，仅本人可见明细'''
    UNION ALL SELECT 3, 'score_speed',
           'score_speed TINYINT NULL COMMENT ''子分：是否准时'''
    UNION ALL SELECT 4, 'score_attitude',
           'score_attitude TINYINT NULL COMMENT ''子分：沟通与服务态度'''
    UNION ALL SELECT 5, 'tags',
           'tags VARCHAR(200) NULL COMMENT ''标签，逗号分隔，最多 5 个'''
    UNION ALL SELECT 6, 'images',
           'images VARCHAR(1000) NULL COMMENT ''配图，逗号分隔的 /uploads/ 相对路径，最多 9 张'''
    UNION ALL SELECT 7, 'status',
           'status VARCHAR(16) NOT NULL DEFAULT ''VISIBLE'' COMMENT ''VISIBLE 展示计分 / FOLDED 展示不计分 / HIDDEN 不展示不计分 / PENDING 待审'''
    UNION ALL SELECT 8, 'weight',
           'weight DECIMAL(3, 2) NOT NULL DEFAULT 1.00 COMMENT ''可信度乘子 0.00-1.00，写入期与人工处置写入'''
    UNION ALL SELECT 9, 'flags',
           'flags VARCHAR(80) NULL COMMENT ''命中的异常信号，逗号分隔，仅管理端可见'''
    UNION ALL SELECT 10, 'reply',
           'reply VARCHAR(500) NULL COMMENT ''被评价方回复'''
    UNION ALL SELECT 11, 'replied_at',
           'replied_at DATETIME NULL COMMENT ''最近一次回复时间，14 天窗口起算点之一'''
    UNION ALL SELECT 12, 'reply_edit_count',
           'reply_edit_count INT NOT NULL DEFAULT 0 COMMENT ''回复已修改次数，上限 3'''
    UNION ALL SELECT 13, 'append_content',
           'append_content VARCHAR(500) NULL COMMENT ''追加内容，每条评价仅一次'''
    UNION ALL SELECT 14, 'appended_at',
           'appended_at DATETIME NULL COMMENT ''追加时间，7 天窗口判定'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_review' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@review_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_review ', @review_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 口碑分批量重算的取数路径：按被评价人取窗口内、已计分的行。
-- 既有 idx_review_to_user(to_user_id, id) 服务不了 created_at 范围过滤，
-- 在只有 2 个连接的库上会让每日重算退化成扫描。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
      AND INDEX_NAME = 'idx_review_scoring'
), 'DO 0',
   'CREATE INDEX idx_review_scoring ON t_review (to_user_id, created_at)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 2. t_review_appeal：评价申诉（30 天窗口，每人一次）
-- ============================================================================
-- 与 t_verdict_appeal（裁决复核）是两类东西：裁决复核动钱，评价申诉只动一条
-- 评价的展示与计分资格。分开建表，治理台才能各排各的队列。
CREATE TABLE IF NOT EXISTS t_review_appeal (
    id           BIGINT       NOT NULL AUTO_INCREMENT,
    review_id    BIGINT       NOT NULL COMMENT '被申诉的评价',
    applicant_id BIGINT       NOT NULL COMMENT '申诉人，只能是评价的接收方',
    type         VARCHAR(24)  NOT NULL COMMENT 'FALSE 虚假 / MALICIOUS 恶意 / IRRELEVANT 无关 / ABUSIVE 不当',
    reason       VARCHAR(500) NOT NULL COMMENT '申诉理由',
    evidence     VARCHAR(1000) NULL COMMENT '证据，逗号分隔的 /uploads/ 路径或文字说明',
    status       VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING / REVIEWING / HANDLED',
    handler_id   BIGINT       NULL COMMENT '处理人（管理员）',
    result       VARCHAR(16)  NULL COMMENT 'UPHELD 成立并隐藏 / FOLD_OR_HIDE 折叠 / REJECTED 驳回',
    comment      VARCHAR(300) NULL COMMENT '处理意见，回给申诉人',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at   DATETIME     NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_review_appeal UNIQUE (review_id, applicant_id),
    INDEX idx_review_appeal_status (status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ============================================================================
-- 3. t_credit_event：信用事件流水（只增不删，账本可重建）
-- ============================================================================
-- 双轨用 track 区分：REPUTE 口碑分（由评价算出来，可重算）、
-- FULFIL 履约分（12 分制，只能由事件累加）、JURY 评审事实（delta=0，只记不加分）。
-- score_after 是当时快照，便于回答「这次变动后他多少分」而不用回放全部历史。
-- delta 记的是**实际生效增量**（clamp 之后的 new - old），所以
--   12 + Σ(delta) == 当前 fulfil_points 恒成立，改判冲正也走得通。
CREATE TABLE IF NOT EXISTS t_credit_event (
    id          BIGINT      NOT NULL AUTO_INCREMENT,
    user_id     BIGINT      NOT NULL,
    track       VARCHAR(16) NOT NULL COMMENT 'REPUTE 口碑 / FULFIL 履约 / JURY 评审事实',
    event_type  VARCHAR(32) NOT NULL COMMENT 'REVIEW / ON_TIME / EARLY / LIABLE / TRAINING / JURY / JURY_AGREE / RESET / REVERSAL',
    delta       DECIMAL(6, 2) NOT NULL COMMENT '实际生效增量，非申请值',
    score_after DECIMAL(6, 2) NOT NULL COMMENT '本条落库后的分数快照',
    ref_type    VARCHAR(16) NULL COMMENT 'PENALTY / ORDER / REVIEW / CASE / ADMIN',
    ref_id      BIGINT      NULL COMMENT '来源单据 id，与 ref_type 组成幂等键',
    note        VARCHAR(200) NULL,
    created_at  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_credit_event_user (user_id, id),
    INDEX idx_credit_event_type (event_type, created_at),
    -- 幂等闸门：同一张处罚单只能被折算一次，服务层靠这三个字段查重
    INDEX idx_credit_event_ref (ref_type, ref_id, event_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


-- ============================================================================
-- 4. t_user_credit：信用当前快照（唯一真值）
-- ============================================================================
-- 不实时聚合的原因：口碑分要 90 天窗口内的全部评价 + 同对人月内计数，
-- 每个列表页都算一边会直接打死 2 连接的共享库；快照表让读侧一次命中。
-- point_month 是月度重置的幂等凭据：服务重启后再次触发同一个月份必须无副作用。
CREATE TABLE IF NOT EXISTS t_user_credit (
    id               BIGINT      NOT NULL AUTO_INCREMENT,
    user_id          BIGINT      NOT NULL,
    credit_score     DECIMAL(3, 2) NOT NULL DEFAULT 4.00 COMMENT '口碑分 0.00-5.00，贝叶斯收缩后的值；默认即先验均值 4.00',
    review_count     INT         NOT NULL DEFAULT 0 COMMENT '参与计分的有效评价数，<4 时展示层隐藏分数',
    fulfil_points    DECIMAL(4, 1) NOT NULL DEFAULT 12.0 COMMENT '履约分 -12.0~12.0，每月 1 日重置',
    point_month      CHAR(7)     NOT NULL COMMENT '履约分所属自然月，如 2026-11；重置幂等靠它',
    orders_completed INT         NOT NULL DEFAULT 0 COMMENT '已完成订单数，无评分时的替代展示',
    ontime_rate      DECIMAL(5, 2) NULL COMMENT '准时率 %；无 due_at 可测时为 NULL，不假装测得 100',
    dispute_rate     DECIMAL(5, 2) NULL COMMENT '纠纷率 %',
    updated_at       DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_user_credit UNIQUE (user_id),
    -- 大厅分档排序与月初批量重置都要按履约分扫，缺它会退化成全表扫
    INDEX idx_user_credit_fulfil (fulfil_points, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 存量用户补一行快照。
-- 放在注册事务里建行只能管住新用户，看板与批量重算都依赖
-- 「t_user_credit 行数 == t_user 行数」这个不变量，所以这里补一次历史。
-- NOT EXISTS 保证幂等：重复执行不会重置任何人已经算出来的分数。
INSERT INTO t_user_credit (user_id, point_month)
SELECT u.id, DATE_FORMAT(NOW(), '%Y-%m')
FROM t_user u
WHERE NOT EXISTS (SELECT 1 FROM t_user_credit c WHERE c.user_id = u.id);


-- ============================================================================
-- 5. trade_order.due_at：承诺完成时间
-- ============================================================================
-- 履约分的「按时 +0.5 / 提前 2 小时 +0.8」需要一个交付期限基准，但
-- trade_post.deadline 是**接单**截止（hasElapsed 用它禁止接单），语义不同，
-- 不能拿来判超时。因此新增列，发帖/下单时按配置写入。
-- 历史行保持 NULL：没有可信起点就不产生时间事件，也不回填——回填出来的
-- 时间会被当成事实读，比缺数据更糟。
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'due_at'
), 'DO 0',
   'ALTER TABLE trade_order ADD COLUMN due_at DATETIME NULL COMMENT ''约定完成时间，履约正向事件的判定基准；NULL 表示 S6 之前的历史单，不参与判定''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 6. t_user.credit_score：默认值对齐先验（仅改默认，不加列、不回填）
-- ============================================================================
-- 先判列是否存在：只跑过 schema.sql 的新库里还没有这一列（它由 S4 脚本添加），
-- 直接 ALTER 会让整条脚本在这里中断。
SET @has_user_credit_col = EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND COLUMN_NAME = 'credit_score');

SET @is_four = IF(@has_user_credit_col,
                  (SELECT COLUMN_DEFAULT FROM information_schema.COLUMNS
                    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user'
                      AND COLUMN_NAME = 'credit_score') = '4.00',
                  TRUE);

SET @sql = IF(@has_user_credit_col = 0 OR @is_four, 'DO 0',
              'ALTER TABLE t_user ALTER COLUMN credit_score SET DEFAULT 4.00');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 7. 迁移自检（以下各项应全部为 OK）
-- ============================================================================
-- 注意：复合索引在 information_schema.STATISTICS 里是「一列一行」，
--       COUNT(*) 会得到 2 或 3 而不是 1，所以判存在只能用 EXISTS / > 0。
SET @review_cols_after = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review'
      AND COLUMN_NAME IN ('score', 'score_quality', 'score_speed', 'score_attitude', 'tags',
                          'images', 'status', 'weight', 'flags', 'reply', 'replied_at',
                          'reply_edit_count', 'append_content', 'appended_at'));

SET @has_review_scoring_idx = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_review' AND INDEX_NAME = 'idx_review_scoring');

SET @s6_tables = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME IN ('t_review_appeal', 't_credit_event', 't_user_credit'));

SET @has_fulfil_idx = (
    SELECT COUNT(*) FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user_credit'
      AND INDEX_NAME = 'idx_user_credit_fulfil');

SET @has_due_at = (
    SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order' AND COLUMN_NAME = 'due_at');
       
SET @user_default_ok = IF(@has_user_credit_col = 0, 1,
    (SELECT COLUMN_DEFAULT FROM information_schema.COLUMNS
      WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user'
        AND COLUMN_NAME = 'credit_score') = '4.00');

SELECT 't_review 新增 14 列' AS check_item, @review_cols_after AS actual, 14 AS expected,
       IF(@review_cols_after = 14, 'OK', 'FAIL') AS result
UNION ALL
SELECT 'idx_review_scoring (to_user_id, created_at)',
       IF(@has_review_scoring_idx > 0, 1, 0), 1,
       IF(@has_review_scoring_idx > 0, 'OK', 'FAIL')
UNION ALL
SELECT '新表 t_review_appeal / t_credit_event / t_user_credit',
       @s6_tables, 3, IF(@s6_tables = 3, 'OK', 'FAIL')
UNION ALL
SELECT 'uk_user_credit + idx_user_credit_fulfil',
       IF(@has_fulfil_idx > 0, 1, 0), 1, IF(@has_fulfil_idx > 0, 'OK', 'FAIL')
UNION ALL
SELECT 'trade_order.due_at',
       IF(@has_due_at > 0, 1, 0), 1, IF(@has_due_at > 0, 'OK', 'FAIL')
UNION ALL
SELECT 't_user.credit_score 默认值为 4.00（或列尚不存在）',
       IF(@user_default_ok = 1, 1, 0), 1, IF(@user_default_ok = 1, 'OK', 'FAIL');

-- ---- 数据不变量 ----
-- 本脚本执行完，已计分的行数必须为 0：既没有默认值也没有回填。
-- 一旦这里出现非 0，说明有人给 score 加了 DEFAULT 或补了 UPDATE，
-- 历史一句话评价就被平台代打成了星级。
SELECT COUNT(*) AS scored_after_migration,
       IF(COUNT(*) = 0, 'OK', 'FAIL') AS result
FROM t_review
WHERE score IS NOT NULL;

-- 星级一旦写了就必须是 1-5
SELECT COUNT(*) AS bad_score_rows
FROM t_review
WHERE score IS NOT NULL AND (score < 1 OR score > 5);

SELECT COUNT(*) AS bad_sub_score_rows
FROM t_review
WHERE score_quality < 1 OR score_quality > 5
   OR score_speed < 1 OR score_speed > 5
   OR score_attitude < 1 OR score_attitude > 5;

-- 快照表行数必须等于用户数：看板、批量重算、月初重置都依赖这条
SELECT (SELECT COUNT(*) FROM t_user) AS users,
       (SELECT COUNT(*) FROM t_user_credit) AS credit_rows,
       IF((SELECT COUNT(*) FROM t_user) = (SELECT COUNT(*) FROM t_user_credit), 'OK', 'FAIL') AS result;

-- 履约分初值一律 12.0，口碑分初值一律先验 4.00
SELECT COUNT(*) AS bad_initial_points
FROM t_user_credit
WHERE fulfil_points <> 12.0 OR credit_score <> 4.00;

-- 迁移未被污染：既有评价行数不减、S5 资产完好
SELECT (SELECT COUNT(*) FROM t_review) AS review_after,
       (SELECT COUNT(*) FROM t_penalty) AS penalty_rows,
       (SELECT COUNT(*) FROM t_rule_catalog) AS rule_rows,
       IF((SELECT COUNT(*) FROM t_rule_catalog) = 17, 'OK', 'FAIL') AS s5_intact;
