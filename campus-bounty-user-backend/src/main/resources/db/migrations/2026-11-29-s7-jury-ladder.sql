-- ============================================================================
-- 小法庭票源三级递补 —— 数据库迁移（前向脚本）
-- ----------------------------------------------------------------------------
-- 目标库 : campus_bounty       (MySQL 8.0+ / InnoDB / utf8mb4)
-- 前置   : 已对当前库执行过 db/schema.sql 及 2026-11-22 ~ 2026-11-28 迁移
-- 特性   : 幂等。只新增两列与一张邀请留痕表，不改写既有业务列。
-- 影响   : t_dispute_case 加 voting_started_at / jury_round；
--          新建 t_jury_invite 记录每一轮邀请了谁、是否已回应。
-- 回滚   : 2026-11-29-s7-jury-ladder-rollback.sql
-- 日期   : 2026-11-29
-- ============================================================================

SET NAMES utf8mb4;

-- 目标库：如你的库名不是 campus_bounty，只改这一行
USE campus_bounty;

SELECT DATABASE() AS current_schema;

-- ----------------------------------------------------------------------------
-- 1. t_dispute_case：投票起点与已发出的轮次
--    轮次必须落库，不能放内存——调度器重启后若从 0 重来，
--    同一批人会被重复邀请，而唯一键会让整轮插入失败。
-- ----------------------------------------------------------------------------
SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'voting_started_at'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN voting_started_at DATETIME NULL COMMENT ''投票窗口起点 T0，轮次按它与 now 的差值触发''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

SET @sql = IF(EXISTS (
    SELECT 1 FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'jury_round'
), 'DO 0', 'ALTER TABLE t_dispute_case ADD COLUMN jury_round TINYINT NOT NULL DEFAULT 0 COMMENT ''已发出的邀请轮次：0 未发、1 首轮、2 次轮''');
PREPARE s FROM @sql;
EXECUTE s;
DEALLOCATE PREPARE s;

-- ----------------------------------------------------------------------------
-- 2. 历史在途案件回填 T0
--    旧版本窗口是 24h，只能按 vote_deadline - 24h 反推；
--    只回填仍在投票中且没有 T0 的案件，新案一律由 openVoting 写真实 T0。
-- ----------------------------------------------------------------------------
UPDATE t_dispute_case
SET voting_started_at = DATE_SUB(vote_deadline, INTERVAL 24 HOUR),
    jury_round = 0
WHERE status = 'VOTING'
  AND verdict_id IS NULL
  AND vote_deadline IS NOT NULL
  AND voting_started_at IS NULL;

-- ----------------------------------------------------------------------------
-- 3. t_jury_invite：每个案件每一轮邀请了谁
--    与 t_jury_task 的区别：邀请不等于参评，投票才产生任务与信用事实。
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_jury_invite (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  case_id BIGINT NOT NULL,
  juror_id BIGINT NOT NULL,
  round_no TINYINT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  invited_at DATETIME NOT NULL,
  expire_at DATETIME NOT NULL,
  UNIQUE KEY uk_jury_invite_case_juror (case_id, juror_id),
  KEY idx_jury_invite_juror (juror_id, status, expire_at),
  KEY idx_jury_invite_case_round (case_id, round_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='小法庭评审邀请留痕：邀请不计评审经历';

-- ----------------------------------------------------------------------------
-- 4. 自检
-- ----------------------------------------------------------------------------
SELECT 't_dispute_case.voting_started_at' AS check_item,
       IF(COUNT(*) = 1, 'OK', 'FAIL') AS result
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'voting_started_at'
UNION ALL
SELECT 't_dispute_case.jury_round',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_dispute_case' AND COLUMN_NAME = 'jury_round'
UNION ALL
SELECT 't_jury_invite',
       IF(COUNT(*) = 1, 'OK', 'FAIL')
FROM information_schema.TABLES
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_jury_invite'
UNION ALL
SELECT 'uk_jury_invite_case_juror',
       IF(COUNT(*) > 0, 'OK', 'FAIL')
FROM information_schema.STATISTICS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 't_jury_invite'
  AND INDEX_NAME = 'uk_jury_invite_case_juror';
