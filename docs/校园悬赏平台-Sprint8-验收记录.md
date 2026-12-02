# 校园悬赏平台 Sprint 8 — 社区模块 P0 验收记录

> 分支：`feature/s8-community` ｜ 日期：2026-12-01
> 对应计划：`校园悬赏平台-Sprint8-社区模块迭代计划.md`

---

## 1. 交付内容

### 后端

| 文件 | 变化 |
| --- | --- |
| `community/Post.java` | 新增 `favoriteCount`、`hotScore` |
| `community/PostFavorite.java` | 新增收藏实体 |
| `community/PostFavoriteRepository.java` | 新增，含「按收藏时间」分页查询 |
| `community/FavoriteRow.java` | 收藏分页的行投影（收藏 ID 作游标） |
| `community/FavoriteService.java` | 收藏切换 + 热度刷新 |
| `community/PostStatsService.java` | 热度公式与重算 |
| `community/FeedSort.java` | `latest` / `hot` |
| `community/PostService.java` | 游标分页、详情、收藏列表、liked/favorited 回显、标签归一化、评论数合并统计 |
| `community/CommentService.java` | 点赞/评论/回复写入通知 + 热度刷新 |
| `community/CommunityController.java` | 4 个新接口 |
| `community/dto/PostPage.java` | 分页响应 |
| `community/dto/PostResp.java` | 新增 3 字段，改为 setter 构造 |
| `PostRepository` / `PostLikeRepository` / `CommentRepository` | 分页、整词标签、批量计数、批量点赞查询 |
| `notification/*` | 3 个新类型；`actor_id` 与按人去重 |
| `common/LikePattern.java` | 新增 `token()` |
| `db/migrations/2026-12-01-s8-community-p0.sql`（+ rollback） | 收藏表、两列、两索引、`actor_id` |
| `test/community/CommunityFeedTest.java` | 新增 11 条验收用例 |

### 前端

- `communication.js`：接入 `/feed` 与 `/posts/{id}`；新增「热门 / 我的收藏」两个 tab；无限滚动（`IntersectionObserver`）；骨架屏；点赞/收藏态回显与切换动画；侧栏改为真实热度数据 + 真实头像。
- `communication.css`：`is-on` 选中态、`comm-pulse` 反馈动画、骨架屏样式、单图封面尺寸（含详情页放宽）。

### 文档与脚本

- `docs/校园悬赏平台-Sprint8-社区模块迭代计划.md`（新增）
- `docs/用户端后端接口文档.md`（社区章节重写为 6.1–6.13）
- `scripts/community/seed_sprint8.py`（可重复执行的演示数据播种）

---

## 2. 自动化测试

```
CommunityFeedTest    11/11 通过
LikeCommentTest       6/6  通过
PostServiceTest       6/6  通过
合计                 23/23
```

覆盖点：标签整词匹配、游标翻页不重不漏、热门翻页不重不漏、liked/favorited 回显、
收藏按时间倒序、已删除帖子不可查、点赞按人去重、不同点赞人各得一条通知、
自赞自评不通知、回复同时通知楼主与被回复者、非法游标回落首页。

---

## 3. 实测记录（远程库 + 真实接口）

环境：后端 8081（新代码）、前端 5180、数据库 `campus_bounty`。

| 验收项 | 结果 |
| --- | --- |
| `GET /posts/{id}` 对已删除帖子（#11）返回「帖子不存在」 | ✅ |
| `/feed?size=3` 全量翻页：7 页 21 条，去重后 21 条，顺序严格 id 倒序 | ✅ |
| 标签 `运动` 只命中 4 条真正带该标签的帖子（不再命中「运动长跑」） | ✅ |
| 热门排序：5 赞 + 2 收藏 + 2 评论的帖子排第一 | ✅ |
| 一次 feed 请求的 SQL 数与帖子数无关 | ✅（分组统计替代逐条 count） |
| 点赞后刷新页面，按钮保持已赞态 | ✅ |
| 收藏后「我的收藏」立即出现该帖，取消后移除 | ✅ |
| 5 人点赞同一帖子 → 作者收到 5 条通知（修复前只有 1 条） | ✅ |
| 同一天反复点赞/取消只产生 1 条通知 | ✅ |
| 长文帖在列表截断为 250 字 + 省略号，详情完整 | ✅ |
| 单图渲染为封面（460px），不再缩成 165px 缩略图 | ✅ |
| 图片经 `/uploads/**` 正常返回 `image/jpeg` | ✅ |

---

## 4. 过程中发现并修复的问题

1. **点赞通知被第一个人吃掉**：`hasNotificationSince` 只按 (接收人, 类型, refId) 判断，
   缺少「谁触发的」这一维，导致同一条帖子当天只有第一个点赞的人能触发通知。
   修复：`t_notification.actor_id` + 带 actorId 的去重条件，并补了一条用例锁定行为。
2. **热度公式对低互动量失效**：沿用 Reddit 的 `log10(max(votes,1))` 时 1 个赞 = 0 分，
   校园帖子只有三五个赞，热门排序与最新排序看不出差别。改为 `log10(1+votes)`。
3. **单图被压成缩略图**：`grid-template-columns: repeat(auto-fill, minmax(165px, 1fr))`
   让一张图只占一列，封面感全无。加 `:only-child` 规则放开到 460px（详情页 660px）。

---

## 5. 遗留（P1/P2，未在本期实现）

卡片封面优先的两种形态（有图/无图）、图片灯箱、话题实体与聚合页、发布器改造（话题选择 / @ / 草稿）、
评论楼中楼与按赞排序、栏目模板化、创作者等级、求助一键转悬赏。

---

## 6. 运行提示

迁移已应用到远程库。**必须重启后端进程**才能生效：

```bash
cd campus-bounty-user-backend
JAVA_HOME="C:\Program Files\Java\jdk-17" ./mvnw spring-boot:run
```

播种脚本（幂等，可重复执行）：

```bash
python scripts/community/seed_sprint8.py   # 默认打 http://localhost:8081，按需改 BASE
```
