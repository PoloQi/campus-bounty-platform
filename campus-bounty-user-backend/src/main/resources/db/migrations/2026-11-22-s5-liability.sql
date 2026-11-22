-- ============================================================================
-- S5 · 判责体系迭代 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已执行 db/schema.sql 及 2026-11-22-s4-trust-governance.sql
-- 特性   : 幂等。建表用 IF NOT EXISTS，加列/加索引先查 information_schema，
--          初始化数据用 INSERT IGNORE（重复执行不会覆盖管理员已调整的比例）。
-- 影响   : 只新增表 / 新增列 / 新增索引 / 新增视图；不删除、不改写既有列定义。
-- 回滚   : 2026-11-22-s5-liability-rollback.sql（会丢失 S5 期间产生的数据）
-- 日期   : 2026-11-22
-- ----------------------------------------------------------------------------
-- 设计依据：docs/校园悬赏平台-Sprint5-6-判责与信用体系规划.md §5.2–§5.6
-- ============================================================================

SET NAMES utf8mb4;

-- 本脚本用 GROUP_CONCAT 拼接多列的 ALTER 语句；t_dispute_case 一次拼 7 列会超过默认 1024 字节
SET SESSION group_concat_max_len = 8192;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

-- ----------------------------------------------------------------------------
-- 0. 预检：S4 的载体必须存在，否则判责维度无处挂载
-- ----------------------------------------------------------------------------
SELECT DATABASE() AS current_schema;

SET @s4_tables = (
    SELECT COUNT(*) FROM information_schema.TABLES
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME IN ('t_dispute_case', 't_verdict', 't_case_evidence', 'trade_order')
);

SELECT @s4_tables AS found_s4_tables,
       IF(@s4_tables = 4,
          'OK：S4 载体齐全，可以继续',
          'WARN：缺少 S4 表，请先执行 2026-11-22-s4-trust-governance.sql') AS precheck;

-- 迁移前留痕：执行完与末尾自检对照
SELECT (SELECT COUNT(*) FROM t_dispute_case) AS case_before,
       (SELECT COUNT(*) FROM t_verdict)      AS verdict_before,
       (SELECT COUNT(*) FROM trade_order)    AS order_before;


-- ============================================================================
-- 1. 新增表（4 张）
-- ============================================================================

-- 1.1 判责规则库：判责不靠主观判断，靠查这张表
--     §5.3 的核心。管理员可维护，但每次变更都要写版本快照（见 1.2）。
CREATE TABLE IF NOT EXISTS t_rule_catalog (
    id BIGINT NOT NULL AUTO_INCREMENT,
    rule_code VARCHAR(32) NOT NULL COMMENT '规则标识，如 LATE_MODERATE',
    reason_code VARCHAR(24) NOT NULL COMMENT '争议类型 NOT_DELIVERED/LATE/MISMATCH/QUALITY/DAMAGE/NO_SHOW/OFF_PLATFORM/ABUSE',
    damage_level VARCHAR(16) NOT NULL DEFAULT 'ANY' COMMENT 'MINOR/MODERATE/MAJOR/SEVERE/TOTAL，不区分损害时填 ANY',
    party_role VARCHAR(8) NOT NULL DEFAULT 'ANY' COMMENT '违约方角色 BUYER/SELLER/ANY，区分同名规则的双方版本',
    default_liability VARCHAR(16) NOT NULL COMMENT 'SELLER/BUYER/BOTH/FORCE_MAJEURE/UNDETERMINED',
    default_ratio DECIMAL(5, 2) NOT NULL COMMENT '退给买家的比例 0.00-1.00，release = amount - refund',
    factors VARCHAR(300) NOT NULL COMMENT '判责要素，管理员逐项核对的清单',
    version INT NOT NULL DEFAULT 1 COMMENT '规则版本，裁决单记录引用版本以便历史复现',
    enabled TINYINT NOT NULL DEFAULT 1 COMMENT '1 启用 / 0 停用，停用不删除',
    updated_by BIGINT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_rule_code UNIQUE (rule_code),
    CONSTRAINT uk_rule_key UNIQUE (reason_code, damage_level, party_role),
    INDEX idx_rule_lookup (reason_code, damage_level, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='判责规则库';

-- 1.2 规则变更留痕：改一条比例不是改个数字，而是改了一个判罚口径
--     留版本快照才能回答"上个月那批案子当时是按什么比例判的"。
CREATE TABLE IF NOT EXISTS t_rule_catalog_history (
    id BIGINT NOT NULL AUTO_INCREMENT,
    rule_code VARCHAR(32) NOT NULL,
    version INT NOT NULL COMMENT '变更后的版本号',
    old_ratio DECIMAL(5, 2) NULL,
    new_ratio DECIMAL(5, 2) NULL,
    old_liability VARCHAR(16) NULL,
    new_liability VARCHAR(16) NULL,
    old_enabled TINYINT NULL,
    new_enabled TINYINT NULL,
    changed_by BIGINT NULL,
    note VARCHAR(300) NULL COMMENT '调整理由，必填建议',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_rule_history UNIQUE (rule_code, version),
    INDEX idx_rule_history_code (rule_code, id),
    INDEX idx_rule_history_time (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='规则变更快照';

-- 1.3 处罚与追偿：钱判给谁是一件事，罚记在谁头上是另一件事
--     S6 上线后 credit_delta 才会真正扣分；此处先落事实，避免判责结果丢失。
CREATE TABLE IF NOT EXISTS t_penalty (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    case_id BIGINT NULL,
    verdict_id BIGINT NULL,
    type VARCHAR(24) NOT NULL COMMENT 'CREDIT_DEDUCT 信用扣分 / COMPENSATE 追偿 / RESTRICT 限制 / WARN 警告',
    source VARCHAR(16) NOT NULL DEFAULT 'VERDICT' COMMENT 'VERDICT 判责产生 / SYSTEM 系统事件 / MANUAL 人工',
    credit_delta DECIMAL(4, 2) NULL COMMENT '信用变动，S6 消费',
    amount DECIMAL(30, 2) NULL COMMENT '应追偿金额，与 wallet 精度对齐',
    recovered_amount DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT '已从余额实际扣回，余额不足时分次扣',
    recover_status VARCHAR(16) NOT NULL DEFAULT 'NONE' COMMENT 'NONE 不涉及 / PENDING / PARTIAL / DONE / WAIVED 核销',
    status VARCHAR(16) NOT NULL DEFAULT 'APPLIED' COMMENT 'APPLIED 生效 / REVOKED 撤销（改判时）',
    note VARCHAR(300) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_penalty_user (user_id, id),
    INDEX idx_penalty_case (case_id),
    INDEX idx_penalty_verdict (verdict_id),
    INDEX idx_penalty_recover (recover_status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='处罚与追偿';

-- 1.4 裁决复核申请：7 天窗口、每方 1 次、复核人必须换人
CREATE TABLE IF NOT EXISTS t_verdict_appeal (
    id BIGINT NOT NULL AUTO_INCREMENT,
    verdict_id BIGINT NOT NULL,
    case_id BIGINT NOT NULL COMMENT '冗余，用于按案件做一次限次校验',
    applicant_id BIGINT NOT NULL,
    stage VARCHAR(8) NOT NULL DEFAULT 'L3' COMMENT 'L3 换人复核 / L4 教师终审',
    reason VARCHAR(500) NOT NULL,
    evidence VARCHAR(1000) NULL COMMENT '复核阶段补交的证据说明',
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        COMMENT 'PENDING / REVIEWING / UPHELD 维持 / OVERTURNED 改判 / PARTIAL 部分改判 / REJECTED 不予受理',
    reviewer_id BIGINT NULL COMMENT '复核人，必须 != 原裁决人',
    new_verdict_id BIGINT NULL COMMENT '改判后生成的新裁决单，原单标记 REJECTED/作废',
    result VARCHAR(16) NULL,
    comment VARCHAR(500) NULL,
    expire_at DATETIME NULL COMMENT '受理截止，通常为裁决生效 + 7 天',
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    handled_at DATETIME NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_verdict_appeal UNIQUE (verdict_id, applicant_id),
    INDEX idx_verdict_appeal_status (status, id),
    INDEX idx_verdict_appeal_case (case_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='裁决复核申请';


-- ============================================================================
-- 2. 变更既有表
-- ============================================================================

-- 2.1 t_dispute_case：补判责三维 + 复核窗口 + 逾期标记
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @case_cols
FROM (
    SELECT 1 AS pos, 'liability' AS name,
           'liability VARCHAR(16) NULL COMMENT ''SELLER/BUYER/BOTH/FORCE_MAJEURE/UNDETERMINED''' AS definition
    UNION ALL SELECT 2, 'damage_level',
           'damage_level VARCHAR(16) NULL COMMENT ''MINOR/MODERATE/MAJOR/SEVERE/TOTAL'''
    UNION ALL SELECT 3, 'rule_code',
           'rule_code VARCHAR(32) NULL COMMENT ''命中的规则，便于复现判责依据'''
    UNION ALL SELECT 4, 'rule_version',
           'rule_version INT NULL COMMENT ''判责时引用的规则版本'''
    UNION ALL SELECT 5, 'liability_note',
           'liability_note VARCHAR(300) NULL COMMENT ''判责理由摘要，进案件时间线'''
    UNION ALL SELECT 6, 'appeal_deadline',
           'appeal_deadline DATETIME NULL COMMENT ''复核申请截止，裁决生效 + 7 天'''
    UNION ALL SELECT 7, 'late_respond',
           'late_respond TINYINT NOT NULL DEFAULT 0 COMMENT ''被诉方是否逾期未答辩，1 表示视为放弃抗辩'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_dispute_case' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@case_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_dispute_case ', @case_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 复核窗口扫描：找出已生效但仍在申请期内的案件
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case'
      AND INDEX_NAME = 'idx_case_appeal_deadline'
), 'DO 0', 'CREATE INDEX idx_case_appeal_deadline ON t_dispute_case (status, appeal_deadline)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 2.2 t_verdict：裁决单从"给多少钱"升级为"按哪条规则、什么责任、什么比例"
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @verdict_cols
FROM (
    SELECT 1 AS pos, 'liability' AS name,
           'liability VARCHAR(16) NULL COMMENT ''责任归属，与 t_dispute_case 一致''' AS definition
    UNION ALL SELECT 2, 'damage_level',
           'damage_level VARCHAR(16) NULL COMMENT ''损害程度档位'''
    UNION ALL SELECT 3, 'ratio',
           'ratio DECIMAL(5, 2) NULL COMMENT ''退款比例，refund = order.amount * ratio'''
    UNION ALL SELECT 4, 'rule_code',
           'rule_code VARCHAR(32) NULL COMMENT ''依据的规则，管理员手改时记录原规则'''
    UNION ALL SELECT 5, 'rule_version',
           'rule_version INT NULL COMMENT ''规则版本，保证历史裁决可复现'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 't_verdict' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@verdict_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE t_verdict ', @verdict_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 2.3 t_case_evidence：举证轮次（首发 1 轮 + 补充 1 轮，防止无限拉锯）
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_case_evidence' AND COLUMN_NAME = 'round_no'
), 'DO 0',
   'ALTER TABLE t_case_evidence ADD COLUMN round_no TINYINT NOT NULL DEFAULT 1 COMMENT ''举证轮次，1 首发 / 2 补充''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.STATISTICS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_case_evidence'
      AND INDEX_NAME = 'idx_evidence_round'
), 'DO 0', 'CREATE INDEX idx_evidence_round ON t_case_evidence (case_id, party, round_no)');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- 2.4 trade_order：取消分级（谁取消、为什么、扣多少违约金）
--     违约金不从冻结额之外收，直接决定 refund / release 的拆分，不动资金守恒。
SELECT GROUP_CONCAT(CONCAT('ADD COLUMN ', d.definition) ORDER BY d.pos SEPARATOR ', ')
INTO @order_cols
FROM (
    SELECT 1 AS pos, 'cancel_by' AS name,
           'cancel_by VARCHAR(16) NULL COMMENT ''BUYER/SELLER/ADMIN/SYSTEM''' AS definition
    UNION ALL SELECT 2, 'cancel_reason',
           'cancel_reason VARCHAR(200) NULL COMMENT ''取消原因，用于统计与申诉核对'''
    UNION ALL SELECT 3, 'cancel_penalty',
           'cancel_penalty DECIMAL(30, 2) NOT NULL DEFAULT 0.00 COMMENT ''违约金金额，从退款中扣除并放给守约方'''
    UNION ALL SELECT 4, 'cancelled_at',
           'cancelled_at DATETIME NULL COMMENT ''取消时刻'''
) AS d
LEFT JOIN information_schema.COLUMNS AS c
    ON c.TABLE_SCHEMA = DATABASE() AND c.TABLE_NAME = 'trade_order' AND c.COLUMN_NAME = d.name
WHERE c.COLUMN_NAME IS NULL;

SET @sql = IF(@order_cols IS NULL, 'DO 0', CONCAT('ALTER TABLE trade_order ', @order_cols));
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;


-- ============================================================================
-- 3. 初始化规则（15 条业务规则 + 2 条系统兜底）
-- ============================================================================
-- 说明 1：用 INSERT IGNORE 而不是 ON DUPLICATE KEY UPDATE。
--         管理员上线后调过比例，重跑迁移不能把它改回去。
-- 说明 2：default_ratio 统一是"退给买家的比例"。
--         买家担责时该值会很大（如买家爽约退 80%），不能凭字面理解成"罚买家 80%"。
-- 说明 3：party_role 区分同名规则的双方版本，NO_SHOW 是唯一需要两条的争议类型。
INSERT IGNORE INTO t_rule_catalog
    (rule_code, reason_code, damage_level, party_role, default_liability, default_ratio, factors)
VALUES
-- --- 业务规则 15 条（对应 §5.3）---
('NOT_DELIVERED_TOTAL', 'NOT_DELIVERED', 'TOTAL',    'ANY',    'SELLER',        1.00, '有无交付凭证；是否超过约定 deadline；卖家是否失联 >48h'),
('LATE_MINOR',          'LATE',          'MINOR',    'ANY',    'SELLER',        0.10, '迟延 1h 内；已交付且质量合格'),
('LATE_MODERATE',       'LATE',          'MODERATE', 'ANY',    'SELLER',        0.30, '迟延 1-6h；或影响买家后续安排'),
('LATE_MAJOR',          'LATE',          'MAJOR',    'ANY',    'SELLER',        0.50, '迟延 >6h；或导致服务目的落空'),
('MISMATCH_MINOR',      'MISMATCH',      'MINOR',    'ANY',    'SELLER',        0.30, '次要项不符（包装、格式、附加要求）'),
('MISMATCH_MAJOR',      'MISMATCH',      'MAJOR',    'ANY',    'SELLER',        0.50, '核心项不符但仍有部分价值'),
('MISMATCH_SEVERE',     'MISMATCH',      'SEVERE',   'ANY',    'SELLER',        1.00, '完全不是约定内容，如代做 A 课交 B 课'),
('QUALITY_MINOR',       'QUALITY',       'MINOR',    'ANY',    'SELLER',        0.30, '可用但有明显瑕疵'),
('QUALITY_MAJOR',       'QUALITY',       'MAJOR',    'ANY',    'SELLER',        0.50, '需大量返工'),
('QUALITY_TOTAL',       'QUALITY',       'TOTAL',    'ANY',    'SELLER',        1.00, '完全不可用（抄袭、错误答案）'),
('DAMAGE_MAJOR',        'DAMAGE',        'MAJOR',    'ANY',    'SELLER',        1.00, '取送件场景；有无交接凭证；退款上限为标的物价值'),
('NO_SHOW_SELLER',      'NO_SHOW',       'MODERATE', 'SELLER', 'SELLER',        0.20, '约定时间地点；卖家未到场且未提前告知；买家白等'),
('NO_SHOW_BUYER',       'NO_SHOW',       'MODERATE', 'BUYER',  'BUYER',         0.80, '买家未到场且未告知；退 80%，20% 作卖家时间成本补偿'),
('OFF_PLATFORM',        'OFF_PLATFORM',  'ANY',      'ANY',    'UNDETERMINED',  0.00, '平台不担保；仅记录信用事件，不动用托管资金'),
('ABUSE_APPEAL',        'ABUSE',         'ANY',      'ANY',    'BUYER',         0.00, '一学期申诉 >=3 次且全部驳回；驳回并计罚'),
-- --- 系统兜底 2 条（不参与业务下拉；reason_code 为保留伪值，不对应账单争议类型）---
--     注意：这两条的 reason_code 必须各不相同，否则 (ANY,ANY,ANY) 会撞 uk_rule_key 被 IGNORE 掉。
('FORCE_MAJEURE',       'FORCE_MAJEURE', 'ANY',      'ANY',    'FORCE_MAJEURE', 1.00, '极端天气/突发疾病/校园封控；全额退但不记责任、不扣信用分'),
('NO_EVIDENCE_BOTH',    'NO_EVIDENCE',   'ANY',      'ANY',    'BOTH',          0.50, '双方均逾期未举证；各承担一半，案件不得挂起');


-- ============================================================================
-- 4. 统计视图：判责结果 + 规则版本，供管理端看板与复盘直接用
-- ============================================================================
CREATE OR REPLACE VIEW v_verdict_liability AS
SELECT v.id            AS verdict_id,
       v.case_id,
       v.order_id,
       v.source,
       v.reason_code,
       v.rule_code,
       v.rule_version,
       v.liability,
       v.damage_level,
       v.ratio,
       v.release_amount,
       v.refund_amount,
       v.status        AS verdict_status,
       v.created_by,
       v.reviewed_by,
       v.executed_at,
       v.created_at,
       c.stage,
       c.appellant_role,
       c.late_respond
FROM t_verdict AS v
LEFT JOIN t_dispute_case AS c ON c.id = v.case_id;


-- ============================================================================
-- 5. 迁移自检（执行后请核对本结果集，最后一张应全为 OK）
-- ============================================================================
SELECT '新增表 4 张' AS check_item, COUNT(*) AS actual, 4 AS expected,
       IF(COUNT(*) = 4, 'OK', 'FAIL') AS result
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE()
  AND TABLE_NAME IN ('t_rule_catalog', 't_rule_catalog_history', 't_penalty', 't_verdict_appeal')
UNION ALL
SELECT 't_dispute_case 新列 7 个', COUNT(*), 7, IF(COUNT(*) = 7, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case'
  AND COLUMN_NAME IN ('liability', 'damage_level', 'rule_code', 'rule_version',
                      'liability_note', 'appeal_deadline', 'late_respond')
UNION ALL
SELECT 't_verdict 新列 5 个', COUNT(*), 5, IF(COUNT(*) = 5, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_verdict'
  AND COLUMN_NAME IN ('liability', 'damage_level', 'ratio', 'rule_code', 'rule_version')
UNION ALL
SELECT 't_case_evidence 新列 1 个', COUNT(*), 1, IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_case_evidence'
  AND COLUMN_NAME = 'round_no'
UNION ALL
SELECT 'trade_order 新列 4 个', COUNT(*), 4, IF(COUNT(*) = 4, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'trade_order'
  AND COLUMN_NAME IN ('cancel_by', 'cancel_reason', 'cancel_penalty', 'cancelled_at')
UNION ALL
SELECT '规则条数（15+2）', COUNT(*), 17, IF(COUNT(*) = 17, 'OK', 'FAIL')
FROM t_rule_catalog
UNION ALL
SELECT 'v_verdict_liability 视图', COUNT(*), 1, IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.VIEWS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'v_verdict_liability';

-- 规则覆盖检查：任一 (reason, damage, party) 组合必须唯一命中一条
SELECT reason_code, damage_level, party_role, COUNT(*) AS cnt,
       IF(COUNT(*) = 1, 'OK', 'DUPLICATE') AS result
FROM t_rule_catalog
GROUP BY reason_code, damage_level, party_role
ORDER BY reason_code, damage_level;

-- 比例合法性：应在 0.00-1.00 之间，且默认责任为 UNDETERMINED/OFF_PLATFORM 时为 0
SELECT COUNT(*) AS invalid_ratio_rows
FROM t_rule_catalog
WHERE default_ratio < 0 OR default_ratio > 1;
