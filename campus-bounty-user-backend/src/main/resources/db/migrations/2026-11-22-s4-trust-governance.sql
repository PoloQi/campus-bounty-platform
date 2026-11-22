-- ============================================================================
-- S4 · 信任与治理迭代 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-18 系列迁移
-- 特性   : 幂等。全部 DDL 先查 information_schema 再执行，可整段重复运行。
-- 影响   : 只新增表 / 新增列 / 新增索引 / 新增视图，不删除、不改写既有列定义；
--          唯一一次数据搬运是 t_appeal -> t_dispute_case（只增不删）。
-- 回滚   : 2026-11-22-s4-trust-governance-rollback.sql
-- 日期   : 2026-11-22
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

-- ----------------------------------------------------------------------------
-- 0. 预检：确认连到了正确的库、基础表齐全（不阻断执行，只提示）
-- ----------------------------------------------------------------------------
SELECT DATABASE() AS current_schema;

SET @base_tables = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME IN ('t_user', 'wallet', 'wallet_log', 'trade_post', 'trade_order', 't_appeal')
);

SELECT @base_tables AS found_base_tables,
       IF(@base_tables = 6,
          'OK：基础表齐全，可以继续',
          'WARN：基础表不全，请先对当前库执行 db/schema.sql 再跑本脚本') AS precheck;

-- 迁移前留痕：执行完可与末尾的第 5 节自检对照
SELECT (SELECT COUNT(*) FROM t_appeal)   AS appeal_before,
       (SELECT COUNT(*) FROM trade_order) AS order_before,
       (SELECT COUNT(*) FROM wallet_log)  AS wallet_log_before;


-- ============================================================================
-- 1. 新增表（8 张）
-- ============================================================================

-- 1.1 支付单：充值必须先有单据，禁止"点一下余额就涨"
CREATE TABLE IF NOT EXISTS t_payment_order (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_no VARCHAR(32) NOT NULL COMMENT '支付单号，对外唯一标识',
    user_id BIGINT NOT NULL,
    amount DECIMAL(30, 2) NOT NULL COMMENT '充值金额，与 wallet 精度对齐',
    channel VARCHAR(16) NOT NULL DEFAULT 'MOCK' COMMENT 'MOCK / ALIPAY / WECHAT',
    status VARCHAR(16) NOT NULL DEFAULT 'CREATED' COMMENT 'CREATED / PAID / CLOSED / FAILED',
    channel_txn_id VARCHAR(64) NULL COMMENT '渠道流水号，用于回调幂等',
    idempotency_key VARCHAR(36) NOT NULL COMMENT '客户端幂等键',
    expire_at DATETIME NULL COMMENT '超时关单时间',
    paid_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_payment_order_no UNIQUE (order_no),
    CONSTRAINT uk_payment_idem UNIQUE (user_id, idempotency_key),
    CONSTRAINT uk_payment_txn UNIQUE (channel, channel_txn_id),
    INDEX idx_payment_user (user_id, id),
    INDEX idx_payment_status (status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='充值支付单';

-- 1.2 交付单：每次交付都留凭证，线下交付附核销码
CREATE TABLE IF NOT EXISTS t_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    seller_id BIGINT NOT NULL,
    mode VARCHAR(16) NOT NULL DEFAULT 'ONLINE' COMMENT 'ONLINE / OFFLINE',
    note VARCHAR(500) NOT NULL COMMENT '交付说明，必填',
    images VARCHAR(1000) NULL COMMENT '凭证图片，逗号分隔',
    files VARCHAR(1000) NULL COMMENT '凭证文件，逗号分隔',
    digest CHAR(64) NULL COMMENT '凭证摘要 SHA-256，用于防篡改比对',
    verify_code CHAR(6) NULL COMMENT '线下核销码（6 位数字）',
    verify_expire_at DATETIME NULL,
    verified_at DATETIME NULL,
    verify_fail_count INT NOT NULL DEFAULT 0 COMMENT '核销失败次数，防暴力猜码',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_delivery_order (order_id, id),
    INDEX idx_delivery_code (order_id, verify_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='交付凭证与核销码';

-- 1.3 争议案件：t_appeal 的演进形态，承载申诉 / 售后 / 五层漏斗
CREATE TABLE IF NOT EXISTS t_dispute_case (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    case_type VARCHAR(16) NOT NULL COMMENT 'APPEAL 交易纠纷 / AFTER_SALE 售后',
    stage VARCHAR(8) NOT NULL DEFAULT 'L1' COMMENT 'L1 规则 / L2 小法庭 / L3 管理员 / L4 教师',
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN'
        COMMENT 'OPEN 受理 / EVIDENCE 举证 / VOTING 投票 / VERDICT 待复核 / RESOLVED / WITHDRAWN / ESCALATED',
    from_status VARCHAR(16) NOT NULL COMMENT '争议发生时订单所处状态，用于撤回回滚',
    appellant_id BIGINT NOT NULL,
    respondent_id BIGINT NULL COMMENT '被申诉方，由订单双方推导',
    appellant_role VARCHAR(8) NOT NULL COMMENT 'BUYER / SELLER',
    reason_code VARCHAR(24) NOT NULL
        COMMENT 'NOT_DELIVERED / MISMATCH / QUALITY / OFF_PLATFORM / OTHER',
    reason VARCHAR(500) NOT NULL,
    assignee_id BIGINT NULL COMMENT '当前承办人，否决权改派时变更',
    buyer_challenge_used TINYINT NOT NULL DEFAULT 0 COMMENT '买家否决权是否已用（每方 1 次）',
    seller_challenge_used TINYINT NOT NULL DEFAULT 0 COMMENT '卖家否决权是否已用（每方 1 次）',
    proposal_refund DECIMAL(30, 2) NULL COMMENT 'L0 自助协商：提议退给买家的金额',
    proposal_by BIGINT NULL,
    proposal_expire_at DATETIME NULL,
    legacy_appeal_id BIGINT NULL COMMENT '迁移来源 t_appeal.id，用于幂等与追溯',
    legacy_outcome VARCHAR(24) NULL COMMENT '迁移来源 t_appeal.outcome',
    legacy_admin_id BIGINT NULL COMMENT '迁移来源 t_appeal.admin_id',
    verdict_id BIGINT NULL COMMENT '当前生效裁决单',
    respond_deadline DATETIME NULL COMMENT '被申诉方答辩截止',
    vote_deadline DATETIME NULL COMMENT 'L2 投票截止',
    closed_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_case_legacy_appeal UNIQUE (legacy_appeal_id),
    INDEX idx_case_order (order_id, status),
    INDEX idx_case_stage (stage, status, id),
    INDEX idx_case_appellant (appellant_id, id),
    INDEX idx_case_respondent (respondent_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='争议案件（申诉/售后/小法庭）';

-- 1.4 证据与陈述：只增不删，落库即带时间戳
CREATE TABLE IF NOT EXISTS t_case_evidence (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    uploader_id BIGINT NOT NULL,
    party VARCHAR(8) NOT NULL COMMENT 'BUYER / SELLER',
    type VARCHAR(16) NOT NULL COMMENT 'STATEMENT 陈述 / IMAGE 图片 / FILE 文件 / CHAT 聊天快照',
    content VARCHAR(500) NULL COMMENT '文字陈述或图片说明',
    url VARCHAR(300) NULL COMMENT '附件地址',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_evidence_case (case_id, id),
    INDEX idx_evidence_uploader (uploader_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='案件证据与陈述';

-- 1.5 陪审任务：一人一案一条，投完不可改
CREATE TABLE IF NOT EXISTS t_jury_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    juror_id BIGINT NOT NULL,
    vote VARCHAR(8) NULL COMMENT 'BUYER / SELLER，NULL 表示未投',
    reason VARCHAR(300) NULL COMMENT '投票理由，可选',
    assigned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    voted_at DATETIME NULL,
    expire_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_jury_case_juror UNIQUE (case_id, juror_id),
    INDEX idx_jury_juror (juror_id, voted_at),
    INDEX idx_jury_case_vote (case_id, vote),
    INDEX idx_jury_expire (expire_at, vote)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='小法庭陪审任务';

-- 1.6 裁决单：只描述资金归属，不直接动钱（maker-checker 的第一半）
CREATE TABLE IF NOT EXISTS t_verdict (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    source VARCHAR(8) NOT NULL COMMENT 'RULE / JURY / ADMIN / TEACHER',
    release_amount DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT '放款给卖家',
    refund_amount DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT '退款给买家',
    reason_code VARCHAR(24) NOT NULL,
    comment VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        COMMENT 'PENDING 待复核 / APPROVED 已复核 / REJECTED 驳回 / EXECUTED 已执行',
    created_by BIGINT NULL COMMENT '裁决人',
    reviewed_by BIGINT NULL COMMENT '复核人，必须 != created_by',
    reject_reason VARCHAR(500) NULL,
    executed_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_verdict_case (case_id, id),
    INDEX idx_verdict_status (status, id),
    INDEX idx_verdict_order (order_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='裁决单（裁决与出款分离）';

-- 1.7 对账结果：日终核对的落库证据
CREATE TABLE IF NOT EXISTS t_recon_result (
    id BIGINT NOT NULL AUTO_INCREMENT,
    biz_date DATE NOT NULL,
    frozen_sum DECIMAL(30, 2) NOT NULL COMMENT 'wallet.frozen 合计',
    inflight_sum DECIMAL(30, 2) NOT NULL COMMENT '在途订单冻结额合计',
    escrow_sum DECIMAL(30, 2) NOT NULL COMMENT '托管科目合计',
    diff DECIMAL(30, 2) NOT NULL COMMENT 'frozen_sum - inflight_sum',
    user_mismatch_count INT NOT NULL DEFAULT 0 COMMENT '单用户不平的账号数',
    detail VARCHAR(500) NULL COMMENT '差异明细摘要（前若干用户）',
    status VARCHAR(16) NOT NULL COMMENT 'BALANCED / DIFF / PARTIAL（含 NULL 历史行）',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_recon_date UNIQUE (biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资金对账结果';

-- 1.8 陪审员表现：入池资格与连续缺席暂停
CREATE TABLE IF NOT EXISTS t_juror_stat (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    voted_count INT NOT NULL DEFAULT 0 COMMENT '累计有效投票',
    agree_count INT NOT NULL DEFAULT 0 COMMENT '与终局一致的次数',
    missed_count INT NOT NULL DEFAULT 0 COMMENT '累计超时未投',
    consecutive_missed INT NOT NULL DEFAULT 0 COMMENT '连续缺席，用于暂停判定',
    suspended_until DATETIME NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_juror_user UNIQUE (user_id),
    INDEX idx_juror_suspended (suspended_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='陪审员表现统计';


-- ============================================================================
-- 2. 变更既有表
-- ============================================================================

-- 2.1 wallet_log：双分录。account 区分可用/冻结账户，frozen_after 记录冻结余额快照
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @wallet_log_cols
FROM (
    SELECT 1 AS pos, 'account' AS name,
           'account VARCHAR(16) NOT NULL DEFAULT ''AVAILABLE'' COMMENT ''AVAILABLE 可用 / FROZEN 冻结''' AS definition
    UNION ALL SELECT 2, 'frozen_after',
           'frozen_after DECIMAL(30, 2) NULL COMMENT ''本条流水发生后的冻结余额；历史行为 NULL'''
    UNION ALL SELECT 3, 'payment_order_id',
           'payment_order_id BIGINT NULL COMMENT ''充值入账对应的支付单'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'wallet_log' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@wallet_log_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE wallet_log ', @wallet_log_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wallet_log' AND INDEX_NAME = 'idx_wallet_log_account'
), 'DO 0', 'CREATE INDEX idx_wallet_log_account ON wallet_log (user_id, account, id)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 2.2 trade_order：确认时间 + 售后窗口截止
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @order_cols
FROM (
    SELECT 1 AS pos, 'confirmed_at' AS name,
           'confirmed_at DATETIME NULL COMMENT ''买家确认（或超时自动确认）时刻''' AS definition
    UNION ALL SELECT 2, 'after_sale_deadline',
           'after_sale_deadline DATETIME NULL COMMENT ''售后追索窗口截止，默认 confirmed_at + 7 天'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'trade_order' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@order_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE trade_order ', @order_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 支撑自动确认 / 售后窗口扫描（避免全表扫 CONFIRMING 与 COMPLETED）
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order'
      AND INDEX_NAME = 'idx_trade_order_status_updated'
), 'DO 0', 'CREATE INDEX idx_trade_order_status_updated ON trade_order (status, updated_at)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 2.3 t_user：身份认证与信用（S5 使用，此处一次建好避免二次迁移）
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @user_cols
FROM (
    SELECT 1 AS pos, 'college' AS name, 'college VARCHAR(40) NULL COMMENT ''学院''' AS definition
    UNION ALL SELECT 2, 'major', 'major VARCHAR(40) NULL COMMENT ''专业'''
    UNION ALL SELECT 3, 'grade', 'grade VARCHAR(8) NULL COMMENT ''年级，如 2024'''
    UNION ALL SELECT 4, 'verify_status',
           'verify_status VARCHAR(16) NOT NULL DEFAULT ''NONE'' COMMENT ''NONE 未认证 / PENDING 待审 / VERIFIED 已认证 / REJECTED 驳回'''
    UNION ALL SELECT 5, 'credit_score',
           'credit_score DECIMAL(3, 2) NOT NULL DEFAULT 5.00 COMMENT ''信用分 0.00-9.99'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_user' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@user_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_user ', @user_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 陪审候选池查询：verify_status + credit_score 过滤
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user' AND INDEX_NAME = 'idx_user_jury_pool'
), 'DO 0', 'CREATE INDEX idx_user_jury_pool ON t_user (role, status, verify_status, credit_score)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 3. 兼容视图
-- ============================================================================
-- 说明：设计文档 §5.2 的视图定义写成了从 t_dispute_case 取
--       outcome / admin_id / admin_comment / handled_at 四列，
--       而新表并不存在这四个列名，直接执行会报 Unknown column。
--       兼容期的真实需求是"旧代码仍能按老名字查申诉"，因此这里将视图
--       定义为 t_appeal 的镜像；等 t_appeal 下线时，改为映射 t_dispute_case 并保留
--       legacy_outcome / legacy_admin_id 两列即可。
CREATE OR REPLACE VIEW v_appeal_legacy AS
SELECT a.id,
       a.order_id,
       a.appellant_id,
       a.reason,
       a.from_status,
       a.status,
       a.outcome,
       a.admin_id,
       a.admin_comment,
       a.created_at,
       a.handled_at
FROM t_appeal AS a;


-- ============================================================================
-- 4. 历史数据迁移：t_appeal -> t_dispute_case
-- ============================================================================
-- 保留 t_appeal 原表（兼容期两个 Sprint），仅做单向搬运；
-- legacy_appeal_id 上的唯一键保证重复执行不会产生重复案件。
START TRANSACTION;

INSERT INTO t_dispute_case
    (order_id, case_type, stage, status, from_status,
     appellant_id, respondent_id, appellant_role,
     reason_code, reason,
     legacy_appeal_id, legacy_outcome, legacy_admin_id,
     closed_at, created_at)
SELECT a.order_id,
       'APPEAL',
       'L3',
       CASE a.status
            WHEN 'RESOLVED' THEN 'RESOLVED'
            WHEN 'WITHDRAWN' THEN 'WITHDRAWN'
            WHEN 'OPEN' THEN 'OPEN'
            ELSE 'RESOLVED'
       END,
       a.from_status,
       a.appellant_id,
       CASE WHEN o.buyer_id = a.appellant_id THEN o.seller_id ELSE o.buyer_id END,
       CASE WHEN o.buyer_id = a.appellant_id THEN 'BUYER' ELSE 'SELLER' END,
       'OTHER',
       a.reason,
       a.id,
       a.outcome,
       a.admin_id,
       a.handled_at,
       a.created_at
FROM t_appeal AS a
LEFT JOIN trade_order AS o ON o.id = a.order_id
LEFT JOIN t_dispute_case AS d ON d.legacy_appeal_id = a.id
WHERE d.id IS NULL;

COMMIT;

-- 回填：历史钱包流水的 account 一律 AVAILABLE，frozen_after 保持 NULL（不伪造历史）
-- account 列已带 DEFAULT 'AVAILABLE'，存量行在 ALTER 时已被填充，此处只做兜底确认。
UPDATE wallet_log SET account = 'AVAILABLE' WHERE account IS NULL OR account = '';


-- ============================================================================
-- 5. 迁移自检（执行后请核对本结果集）
-- ============================================================================
SELECT '新增表 8 张' AS check_item,
       COUNT(*) AS actual,
       8 AS expected,
       IF(COUNT(*) = 8, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN ('t_payment_order', 't_delivery', 't_dispute_case', 't_case_evidence',
                     't_jury_task', 't_verdict', 't_recon_result', 't_juror_stat')
UNION ALL
SELECT 'wallet_log 新列 3 个', COUNT(*), 3, IF(COUNT(*) = 3, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'wallet_log'
  AND COLUMN_NAME IN ('account', 'frozen_after', 'payment_order_id')
UNION ALL
SELECT 'trade_order 新列 2 个', COUNT(*), 2, IF(COUNT(*) = 2, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order'
  AND COLUMN_NAME IN ('confirmed_at', 'after_sale_deadline')
UNION ALL
SELECT 't_user 新列 5 个', COUNT(*), 5, IF(COUNT(*) = 5, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_user'
  AND COLUMN_NAME IN ('college', 'major', 'grade', 'verify_status', 'credit_score')
UNION ALL
SELECT 'v_appeal_legacy 视图', COUNT(*), 1, IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.VIEWS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'v_appeal_legacy';

-- 迁移结果对照：appeal_migrated 应等于 appeal_before（第 0 节输出的数字）
SELECT (SELECT COUNT(*) FROM t_appeal)                            AS appeal_rows,
       (SELECT COUNT(*) FROM t_dispute_case WHERE case_type = 'APPEAL') AS appeal_migrated,
       (SELECT COUNT(*) FROM t_dispute_case)                       AS case_total,
       IF((SELECT COUNT(*) FROM t_appeal) = (SELECT COUNT(*) FROM t_dispute_case WHERE case_type = 'APPEAL'),
          'OK', 'MISMATCH')                                        AS migration_result;
