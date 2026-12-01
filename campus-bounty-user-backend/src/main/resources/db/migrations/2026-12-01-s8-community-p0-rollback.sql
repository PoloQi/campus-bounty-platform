-- Sprint 8 社区 P0 回滚：先删索引再删列，最后删表。
ALTER TABLE t_notification DROP COLUMN actor_id;

DROP INDEX idx_post_hot ON t_post;

ALTER TABLE t_post DROP COLUMN hot_score;

ALTER TABLE t_post DROP COLUMN favorite_count;

DROP TABLE IF EXISTS t_post_favorite;
