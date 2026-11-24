-- 校园悬赏平台 · S4 自愿评审、评审奖励与匿名公示
-- 在 2026-11-22-s4-trust-governance.sql 之后执行。

USE campus_bounty;

ALTER TABLE t_jury_task
    MODIFY COLUMN reason TEXT NULL,
    ADD COLUMN reward_status VARCHAR(16) NULL AFTER expire_at,
    ADD COLUMN reward_amount DECIMAL(10, 2) NULL AFTER reward_status,
    ADD COLUMN reward_log_id BIGINT NULL AFTER reward_amount,
    ADD CONSTRAINT uk_jury_reward_log UNIQUE (reward_log_id);

CREATE INDEX idx_jury_reward_day ON t_jury_task (juror_id, reward_status, voted_at);
CREATE INDEX idx_case_jury_hall ON t_dispute_case (stage, status, vote_deadline, verdict_id);
CREATE INDEX idx_verdict_public ON t_verdict (source, status, created_at);

-- 历史随机任务保留原记录，不补造奖励；新有效投票才会有 GRANTED / DAILY_CAPPED。
