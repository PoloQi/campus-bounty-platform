-- Sprint 8 社区 P0：收藏表 + 热度分
--
-- 逐条执行：远程共享库连接数只有 2，DDL 与索引分开跑，避免一条长事务把池占满。

CREATE TABLE IF NOT EXISTS t_post_favorite (
    id BIGINT NOT NULL AUTO_INCREMENT,
    post_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_post_favorite_user UNIQUE (post_id, user_id),
    INDEX idx_post_favorite_user (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

ALTER TABLE t_post
    ADD COLUMN favorite_count INT NOT NULL DEFAULT 0 AFTER like_count;

ALTER TABLE t_post
    ADD COLUMN hot_score DOUBLE NOT NULL DEFAULT 0 AFTER favorite_count;

CREATE INDEX idx_post_hot ON t_post (status, hot_score DESC, id DESC);

-- 通知加「触发者」。
--
-- 原先判断「今天是否已经提醒过」只能按 (接收人, 类型, refId)，缺了"谁触发的"这一维，
-- 于是同一条帖子当天第一个点赞的人吃掉唯一一次通知，后面四个人点赞作者全都收不到。
-- 可空：交易类通知不关心触发者，不必回填。
ALTER TABLE t_notification
    ADD COLUMN actor_id BIGINT NULL AFTER ref_id;
