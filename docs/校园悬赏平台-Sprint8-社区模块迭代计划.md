# 校园悬赏平台 Sprint 8 — 社区模块迭代计划

> 版本：v1.0 ｜ 编写日期：2026-12-01 ｜ 分支：`feature/s8-community`
>
> 本文档对应 PB-18～PB-20（社区与找搭子）的第一次实质迭代。
> Sprint 2 交付的是「能发帖、能点赞、能评论」，本期要解决的是「发出去还有人看、有人回应、有人再来」。

---

## 1. 背景与判断

### 1.1 一句话诊断

社区目前**不是"简陋"，是"没有机制"**：帖子发出去之后既没有第二次被看见的机会，也没有任何回执告诉作者"有人回应了你"。这两个断点让内容无法形成回路，剩下所有工作（发帖器、卡片样式）都只是在装饰一个静止的功能。

### 1.2 现状证据（代码级）

| 位置 | 事实 | 影响 |
| --- | --- | --- |
| `PostService.java:35` `feed()` | 无分页，一次性返回全部 `VISIBLE` 帖子，仅 `id desc` | 帖子过百后首屏变慢；新帖 3 天后永久沉底，无二次曝光 |
| `PostRepository.java:20` | 标签筛选 `p.tags like :kw` | `%运%` 会命中「运动」，前端被迫用 `labels.includes(tag)` 二次纠正 |
| `PostResp` | 无 `liked` 字段 | 点赞后刷新页面，按钮状态丢失，只剩一个数字 |
| `CommunityController` | 无 `GET /posts/{id}` | 详情页拉全量 feed 再 `find()`（`communication.js:282` 注释已自认） |
| `CommentService` / `toggleLike` | 不写任何通知 | 被点赞、被评论、被回复，作者全程无感知 —— **社区死亡率最高的原因** |
| `communication.js:197` `renderSideExtra` | 侧栏「热门话题/活跃同学」由当前页已加载帖子现算 | 是假数据；分页后会更失真；「活跃同学」只渲染昵称首字，连真实头像都没用 |
| `comments` 计数 | 每条帖子一次 `countByPostId` | 14 条帖子 = 15 次查询，典型 N+1 |

### 1.3 前端观感问题的真实来源

现有视觉系统（暖纸底 `#f6f1e7`、砖红 `#b23a1e`、16px 圆角面板）本身是对的，问题在于**卡片没有信息层级**：

- 整页几乎全是 13–14px 正文，靠 1px 分隔线切块，有图和没图的帖子长得完全一样；
- 图片点击直接 `target="_blank"` 新开标签页，没有灯箱；
- 加载态只有一行「正在加载帖子…」，没有骨架屏；
- 发帖器是裸 `textarea` + 手打英文逗号的标签框；
- 现有 14 条帖子 **没有一条带图**（`images` 全为空），这就是"看起来像后台列表"的直接原因。

> 结论：先有内容形态（图文、封面），再有版式。纯文字信息流的优化上限很低。

---

## 2. 对标结论

调研对象：小红书、知乎、即刻／豆瓣小组、Reddit、校园墙（真实竞品）。

### 2.1 采纳

| 来源 | 机制 | 落到本项目 |
| --- | --- | --- |
| 小红书 | CES 评分：赞×1、藏×1、评×4、转×4、关注×8 —— 刻意让"愿意留"的行为压过"随手点" | 收藏作为一等互动；收藏数进热度权重（权重 4） |
| 小红书 | 双列瀑布流把"选择权"交给用户，点击本身即强偏好信号 | **暂不引入**：双列需要供给密度，当前 14 条帖子会一眼见底。先做单列卡片 + 封面 |
| 知乎 | 话题是实体（DAG），关注话题才收到该话题内容 | P1：拆成「栏目（求助/搭子/二手/失物/树洞）+ 自由 tag」两层，tag 建表 |
| 知乎 | 赞同影响排序与作者权重，低质内容折叠 | P1：评论按赞排序 + 折叠；P2：作者权重 |
| Reddit | `hot = log10(max(votes,1)) + t/45000`，时间项让新帖有机会，票数能顶上来 | **P0 采纳**，见 §5.3。写入时增量计算，无需定时任务 |
| 即刻／豆瓣 | 广场负责发现，圈子负责归属；「实时在线人数」营造在场感 | P2：栏目化 + 在线人数 |
| 校园墙 | 87% 大学生用过；认可度：实用信息 73%、闲置 68%、生活便利 53%、情感倾诉 44%；痛点是广告/诈骗/隐私 | **P2 核心方向**：栏目模板化 + 与悬赏打通 |

### 2.2 明确不采纳

- **不做推荐算法**。没有行为数据，协同过滤跑不起来；`hot` 排序已经能解决"没有分发"。
- **不做匿名树洞（本期）**。匿名是校园墙最强的吸引力，但没有配套审核就是隐私与舆情风险。放到 P2，且必须先有举报分类与人工审核闭环。
- **不做双列瀑布流**。供给密度不足时双列会让空态更明显。

### 2.3 差异化判断（最重要的一条）

不要把社区做成小红书。校园社区 73% 的需求是"快速获取实用信息"，而**悬赏、技能服务、信用体系本来就在你们平台里**。真正的护城河是：

> 社区 = 交易的入口与沉淀。求助帖一键转悬赏 → 订单完成后自动生成晒单帖 → 晒单帖带可下单入口。

小红书给不了这个，这是本项目独有的飞轮。P0 不实现，但 P0 的数据结构（收藏、热度、详情接口）是它的前置条件。

---

## 3. 范围

### P0（本期，1 个 Sprint）

修正确性与回路，不改视觉语言：

1. `GET /api/community/posts/{id}` 帖子详情接口
2. 游标分页（`latest` / `hot` 两种排序），替代全量返回
3. `PostResp` 增加 `liked` / `favorited`，点赞收藏状态可回显
4. 收藏：`t_post_favorite` 表 + 切换接口 + 我的收藏
5. 互动通知：点赞 / 评论 / 回复写入 `t_notification`
6. 修复：标签筛选精确匹配、评论计数 N+1、侧栏假数据
7. 前端接入 + 骨架屏 + 无限滚动

### 不在本期

栏目化、话题实体表、图片灯箱、@提及、草稿、匿名树洞、创作者等级、双列布局 —— 全部 P1/P2。

---

## 4. 数据模型

### 4.1 迁移脚本

`src/main/resources/db/migrations/2026-12-01-s8-community-p0.sql`

```sql
-- 收藏：与 post_like 同构，(post_id, user_id) 唯一
CREATE TABLE IF NOT EXISTS t_post_favorite (
    id BIGINT NOT NULL AUTO_INCREMENT,
    post_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_post_favorite_user UNIQUE (post_id, user_id),
    INDEX idx_post_favorite_user (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 帖子：收藏计数 + 热度分（写入时增量维护，读取直接走索引）
ALTER TABLE t_post
    ADD COLUMN favorite_count INT NOT NULL DEFAULT 0 AFTER like_count,
    ADD COLUMN hot_score DOUBLE NOT NULL DEFAULT 0 AFTER favorite_count;

CREATE INDEX idx_post_hot ON t_post (status, hot_score DESC, id DESC);

-- 通知的触发者：仅社区互动使用，可空
ALTER TABLE t_notification
    ADD COLUMN actor_id BIGINT NULL AFTER ref_id;
```

### 4.2 回滚

`2026-12-01-s8-community-p0-rollback.sql`

```sql
ALTER TABLE t_notification DROP COLUMN actor_id;
DROP TABLE IF EXISTS t_post_favorite;
DROP INDEX idx_post_hot ON t_post;
ALTER TABLE t_post DROP COLUMN hot_score, DROP COLUMN favorite_count;
```

### 4.3 为什么热度存成列

`hot_score` 只在「发帖 / 点赞 / 取消赞 / 评论 / 收藏 / 取消收藏」时变化（时间项在发帖时固定），因此是**写时增量**计算，不需要定时任务重算，也不需要读时全表计算。读取直接 `order by hot_score desc, id desc` 走 `idx_post_hot`。

---

## 5. P0 设计

### 5.1 接口契约

全部返回 `ApiResponse<T>`；`code=0` 为成功。

#### ① 帖子详情（新增）

```
GET /api/community/posts/{id}
→ PostResp
```

- 仅 `VISIBLE` 可见；不存在或已删除统一返回 `BizException("帖子不存在")`，前端展示「这条帖子已删除或不可查看」。
- 返回 `liked` / `favorited`，供前端渲染按钮态。

#### ② 信息流（新增，分页 + 排序）

```
GET /api/community/feed?sort=latest|hot&tag=&cursor=&size=20
→ { items: PostResp[], nextCursor: string|null, hasMore: boolean }
```

- `sort` 缺省 `latest`。
- `cursor` 为不透明字符串，前端原样回传，不得解析。
- `size` 上限 50，缺省 20。
- `tag` 精确匹配（`FIND_IN_SET`），不再做子串匹配。

#### ③ 兼容列表（保留）

```
GET /api/community/posts?tag=&limit=50
→ PostResp[]
```

保留数组形态，供首页「社区」栏目、个人中心计数继续使用；内部改为最多返回 `limit` 条（默认 50），不再无界返回。

#### ④ 我的收藏（新增）

```
GET /api/community/favorites?cursor=&size=20
→ { items: PostResp[], nextCursor, hasMore }
```

只返回仍为 `VISIBLE` 的帖子；被治理删除的自动移出列表。

#### ⑤ 收藏切换（新增）

```
POST /api/community/posts/{id}/favorite
→ Integer   // 切换后的收藏数
```

与点赞一致：重复调用即取消；`(post_id, user_id)` 唯一约束兜底。

#### ⑥ 点赞（行为变更）

`POST /api/community/posts/{id}/like` 返回值不变（当前点赞数），但**新增**：首次点赞写入通知；取消赞不写、也不撤回已发通知。

### 5.2 状态回显的查询方式

`feed` / `detail` 需要两个布尔量。禁止逐条查（N+1）：

```java
// 一次 IN 查询拿全
List<PostLike> likes = likeRepository.findByUserIdAndPostIdIn(uid, ids);
List<PostFavorite> favs = favoriteRepository.findByUserIdAndPostIdIn(uid, ids);
Set<Long> likedIds = ...;
```

评论数同样合并为一条分组统计：

```java
@Query("select c.postId, count(c) from Comment c where c.postId in :ids group by c.postId")
List<Object[]> countByPostIds(@Param("ids") Collection<Long> ids);
```

### 5.3 热度算法

```java
// 权重取自小红书 CES 的相对关系：评论比点赞"贵"，收藏代表"以后要用"
double votes = likeCount + 3.0 * commentCount + 4.0 * favoriteCount;
double order = Math.log10(1 + votes);
double seconds = createdAt.toEpochSecond(ZoneOffset.ofHours(8));
hotScore = order + (seconds - 1134028003) / 45000.0;
```

- 分母 `45000` 沿用 Reddit：约 12.5 小时的时间项增量等于 1 个数量级的分数差。
- **刻意偏离 Reddit 原式**：原式是 `log10(max(votes,1))`，于是 1 个赞等于 0 分。这对动辄上万赞的 Reddit 无所谓，但校园社区一条帖子只有三五个赞，那样「热门」排序对互动完全没有反应，看起来和「最新」一模一样。改成 `log10(1+votes)` 后：1 赞 = 0.30 分（≈3.7 小时）、3 赞 = 0.60 分（≈7.5 小时）、10 赞 = 1.04 分（≈13 小时），与这个体量匹配。
- 时间项在发帖时固定，因此分数只随互动变化，可在写入时算完存库。
- 零互动的新帖分数为 `log10(1)=0` + 时间项，因此**凭时间就能进前排**，不会永远沉底，这是 `hot` 与 `latest` 的关键区别。

### 5.4 通知

在 `NotificationTypes` 新增三个常量（沿用既有「refId 指向被操作对象」的约定，此处 `refId = postId`）：

| 类型 | 触发 | 接收人 | 文案 |
| --- | --- | --- | --- |
| `POST_LIKE` | 首次点赞 | 帖子作者 | `{昵称} 赞了你的帖子「{摘要}」` |
| `POST_COMMENT` | 评论帖子 | 帖子作者 | `{昵称} 评论了你的帖子「{摘要}」` |
| `POST_REPLY` | 回复评论 | 被回复评论的作者 | `{昵称} 回复了你的评论` |

规则：

- **不自通知**：操作者与接收人相同时跳过。
- **回复同时通知楼主**（当楼主既不是回复者、也不是被回复者时），否则楼主会漏消息。
- **点赞去重按「谁点的」**：`t_notification.actor_id` 记录触发者，去重条件是
  `(接收人, 类型, refId, actorId, 当天)`。少了 actorId 这一维会出现这样的缺陷：
  同一条帖子当天第一个点赞的人吃掉唯一一次通知，后面四个人的点赞全部静默——
  这是本期实现过程中实测到并修掉的问题。
- 摘要取正文前 20 字并折叠换行，超出加 `…`。
- 通知投递复用既有 `NotificationService.push` → `NotificationPushed` 事件 → WebSocket，前端红点与列表无需新逻辑。
- `actor_id` 可空：交易类 27 个调用点不关心触发者，不做回填。

### 5.5 前端改造点（`communication.js` / `communication.css`）

1. `community()` 改用 `/feed`，引入 `sort` tab（最新／热门），用 `IntersectionObserver` 触底加载。
2. 首屏与翻页都先渲染 3 张骨架卡片，替换纯文字加载态。
3. `postCard()` 增加收藏按钮与 `liked`/`favorited` 态；点赞后本地即时改样式并弹一下，失败回滚。
4. `postDetail()` 改用 `GET /posts/{id}`，不再拉全量 feed。
5. 侧栏「热门话题/活跃同学」改为真实数据：取 `/feed?sort=hot&size=20` 的标签与作者聚合；标题改为「热门话题」，并明确标注是热度序而非当前页。
6. 新增「我的收藏」tab。
7. 移除 `community()` 里对 `tag` 的二次 `labels.includes()` 过滤（后端已精确匹配）。

---

## 6. 验收标准

### 后端

- [ ] `GET /posts/{id}` 对不存在/已删除帖子返回业务错误，不返回 500
- [ ] `GET /feed` 游标翻页无重复、无遗漏（含 `hot` 排序下分数相同的边界）
- [ ] `size` 超过 50 被截断为 50；`cursor` 非法时按首页处理而非报错
- [ ] `liked` / `favorited` 与 `post_like` / `t_post_favorite` 实际数据一致
- [ ] 重复点赞不产生第二条 `post_like`，`like_count` 不受影响
- [ ] 重复收藏同理
- [ ] 标签 `运` 不再命中「运动」
- [ ] 一次 feed 请求的 SQL 条数与帖子数无关（无 N+1）
- [ ] 点赞/评论/回复各产生 1 条通知；自己给自己的帖子互动不产生通知
- [ ] 同一天对同一帖子反复点赞只产生 1 条通知

### 前端

- [ ] 刷新后点赞按钮保持已赞样式
- [ ] 收藏后「我的收藏」立即出现该帖
- [ ] 滚动到底自动加载，到底显示「已经看到全部 N 条」
- [ ] 骨架屏在慢网下可见
- [ ] 帖子被治理删除后，详情页展示「已删除或不可查看」而非白屏

---

## 7. 测试数据与账号

### 7.1 已有账号

| 账号 | 昵称 | user_id | 用途 |
| --- | --- | --- | --- |
| `2764495668@qq.com` | 阿漆 | 33 | 主视角：发帖、被点赞、被评论 |
| `PoloQi` | PoloQi | 21 | 互动方：点赞、收藏、评论、回复 |

密码均为 `2351233qaz`。

### 7.2 原则

- 账号名必须是**像真人**的昵称，禁止出现 `test`、`demo`、`测试账号` 一类字符串。
- 数据必须**走真实接口**（登录 → 发帖 → 点赞 → 评论），不直接 INSERT 业务表，否则计数与明细会不一致，跑一次完整性校验就露馅。
- 图片通过 AI 生成后放进 `uploads/`，以 `/uploads/<uuid>.<ext>` 相对路径写入 `images` 字段，与真实上传产物同构。

### 7.3 覆盖矩阵

| 场景 | 验证点 |
| --- | --- |
| 图文帖（多图） | 卡片封面、图片网格、详情页大图 |
| 纯文字帖 | 无图卡片的层级差异 |
| 长文帖（>250 字） | 列表截断 + 详情完整 |
| 被赞 3 次以上 | `hot` 排序能把旧帖顶上来 |
| 被收藏 2 次 | 收藏数、我的收藏列表 |
| 带图回复 + 楼中楼 | `replyToId` 展示、`POST_REPLY` 通知 |
| 已删除帖 | 不出现在 feed / 搜索 / 收藏 |

---

## 8. 风险与回滚

| 风险 | 处理 |
| --- | --- |
| 远程共享库连接数只有 2，迁移期间并发请求会超时 | 迁移在低峰执行；`DROP INDEX` 与 `ADD COLUMN` 分成独立语句逐条执行 |
| `hot_score` 与明细不一致（如直接改库） | 提供重算 SQL（见下），写入路径全部经过 service |
| 老前端仍按数组消费 `/posts` | 该接口形态保持不变，仅新增 `/feed` |
| 通知泛滥 | 点赞按天去重；文案长度上限 300 字符（字段约束） |

重算 SQL（对账用，非日常）：

```sql
UPDATE t_post p SET
  p.favorite_count = (SELECT COUNT(*) FROM t_post_favorite f WHERE f.post_id = p.id),
  p.comment_count  = 0;  -- 评论数不落列，此处仅示意
```

> 注：`hot_score` 重算需要脚本，见 `scripts/community/recompute_hot.py`（P1 补）。

---

## 9. 后续（P1 / P2 摘要）

**P1 — 换掉界面**
卡片封面优先（图/首句标题化）、图片灯箱与九宫格、话题实体与聚合页、发布器（话题选择替代手打逗号、@提及、草稿）、评论楼中楼一层 + 评论点赞 + 按赞排序、骨架屏与「有新动态」提示条。

**P2 — 长出机制**
栏目模板化（失物/二手/树洞/求助，每栏目独立表单降低创作门槛）、创作者等级与周榜、社区贡献值接入信用体系、求助一键转悬赏、订单完成生成晒单帖、举报分类化与志愿版主。

---

## 10. 文档维护

- 代码落地后，在 `docs/校园悬赏平台-Sprint8-验收记录.md` 补齐验收勾选与截图。
- 接口变更同步更新 `docs/用户端后端接口文档.md` 的社区章节。
