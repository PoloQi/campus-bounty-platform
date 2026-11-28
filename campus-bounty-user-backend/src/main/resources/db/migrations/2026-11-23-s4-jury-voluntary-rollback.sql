-- 自愿评审增量回滚：保留 TEXT 理由，避免长文本被截断。
USE campus_bounty;

DROP INDEX idx_verdict_public ON t_verdict;
DROP INDEX idx_case_jury_hall ON t_dispute_case;
DROP INDEX idx_jury_reward_day ON t_jury_task;

ALTER TABLE t_jury_task
    DROP CONSTRAINT uk_jury_reward_log,
    DROP COLUMN reward_log_id,
    DROP COLUMN reward_amount,
    DROP COLUMN reward_status;
