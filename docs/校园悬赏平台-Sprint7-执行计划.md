# 校园悬赏平台 · Sprint 7 执行计划（从「机制齐备」到「跑得起来」）

> **For agentic workers:** 本文件是 Sprint 7 的唯一执行依据。按 Task 0 → Task 14 顺序执行，每个 Task 独立跑测试、独立提交。步骤用 `- [ ]` 跟踪。
>
> **分支：** `feature/s7-matching-runtime`（已基于 `main` 创建）
> **目标依据：** `docs/校园悬赏平台-Sprint7-迭代目标.md`
> **计划交付位置：** 本文件内容落盘为 `docs/校园悬赏平台-Sprint7-执行计划.md`

**Goal:** 不新增业务模型，把 S4–S6 已经正确的机制接到「用户能感知、系统能自转」的轨道上：陪审没人投时自动递补、双边市场可翻页可搜索可订阅可邀请、已经做对的凭证与文档真正可见。

**Architecture:** 沿用 Spring Boot 单体分层。新增四块能力，均复用既有漏斗：`dispute` 内扩展陪审递补（不新建案件模型）；`trade` 内扩展大厅 keyset 分页、邀请状态机、凭证校验；新增 `subscription` 包（由 `trade` 发布成功后直接调用匹配，订阅侧不反向依赖 trade 的写入路径）；`admin` 只增加只读校验入口。前端沿用原生 presenter，仅给私信页增加一条**页内软导航**契约，不引入状态管理库。

**Tech Stack:** Java 17 · Spring Boot 4.1.2 · Spring Data JPA · MySQL 8（生产 `ddl-auto=validate` + 手写迁移，Hikari 池仅 2 连接）· H2 MySQL 兼容模式（测试 `create-drop`）· JUnit 5 · Vue 3 · Vite 5 · 原生 DOM presenter。

**Spec:** `docs/校园悬赏平台-Sprint7-迭代目标.md`；现状证据见其附录 A，本计划第一节给出核对后的修正。

---

## Context

S4 回答「钱安全」，S5 回答「判得公」，S6 回答「人可信」。三者都是机制正确，但三处「只有设计、没有运行保障」：陪审票源无递补、大厅/搜索/达人榜/邀请无撮合动线、凭证摘要与接口文档无人读取。S7 只做运行保障，不碰 §1.2 已验收口径。

开工前的事实基线（已核对源码）：

- `JuryService.openVoting` 置 `VOTING`、`voteDeadline = now + 24h`，`sweepExpired` 到期无条件下 `escalate`；中间没有任何提醒。
- 大厅 `GET /api/trade/posts` 返回 `List<TradePost>` 全量，四档排序已在 JPQL 中实现，但无分页、无列表 DTO。
- `SearchService` 把全部 `VISIBLE` 社区帖读入 JVM 再 `contains`，交易帖只 `title LIKE`；空关键词等价全量。
- 定向邀请复用 `trade_post + trade_order`，无邀请状态、无配额、无拒绝、无过期解冻。
- 凭证 `digest` 已生成，用户端订单详情已展示前 16 位；缺的是**校验入口、管理员读取、历史无摘要语义**。
- 私信切人整页重建的根因有三处：`App.vue` 的 `watch(route.fullPath)`、`<main :key="-view.id">`、`communication.js` 中 `peer` 是 `const`。
- 通知 WS `/ws/notify` 未被 Vite 与 nginx 代理，O-5 上线前必须补。

---

## 一、与目标文档的偏差（先读，避免按文档误实现）

| 文档写法 | 代码事实 | 本计划处理 |
|---|---|---|
| O-8「凭证摘要没有任何读取方，没有任何角色能看到」 | `DeliveryView` 已含 `digest`，`marketplace.js:438` 已展示前 16 位；`GET /api/trade/orders/{id}/delivery` 仅当事人可读 | 改为「已有展示、缺校验入口与管理员视图」。不重建展示，只补 `verify`、管理员入口、`NO_DIGEST` 历史语义 |
| O-2「冷进入合计 2 次会话接口、2 次握手」 | 原因明确：`loadConversations()` 在初始化与 `socket.onopen` 各调一次；socket 只在 `ctx.signal` abort 时关闭 | 用 single-flight 收敛为 1 次；socket 在页面生命周期内只建一次 |
| O-1「合格评审口径复用 `globalDisqualification`」 | 该方法是 `private` 单用户查询；批量候选不能逐人调用（2 连接池） | 抽出只读 `JuryEligibilityService`，提供单用户与批量候选两种入口，判定条件只写一处；批量 SQL 用 `LEFT JOIN t_user_credit` + `COALESCE`，缺信用行按先验 4.00 / 最高档处理，不能因内连接把存量用户全排除 |
| O-1「擅长分类与案件 `reasonCode` 匹配」 | `reasonCode` 与 `TradePost.category` 之间没有字典映射，项目也没有分类字典表 | 不手写映射表；用两条批量查询取「历史同 `category` 有效投票数」与「历史同 `reasonCode` 有效投票数」，加权排序（`category×2 + reasonCode`） |
| O-1「累计 3 票立即定案」 | 现有 `tallyIfSettled` 是「买方或卖方**单边** 3 票」定案，2:1 不会定案 | 保持单边 3 票；轮次触发条件用 `max(buyerVotes, sellerVotes) < 3`。不改总票数，否则 2:1 无法判谁担责 |
| O-1「+24h/+36h 触发」 | 现有 `DisputeScheduler` 只查 `voteDeadline <= now` | 扫描条件改为「截止到期 **或** 轮次到期」；不改这里，轮次永远不会触发 |
| O-3 直接改 `GET /api/trade/posts` | 首页 `home.js` 与多个既有测试/管理脚本都按「数组」消费该接口 | **保留旧接口不动**，新增 `GET /api/trade/hall` 供大厅分页；首页迁移列为后续项，不在本迭代波及其他页面 |
| O-3「档位变化不重不漏」 | keyset 只能保证「插入/删除」不偏移；若发布者履约档位在翻页途中真实变化，排序键变化仍会重复或漏项 | cursor 携带 `tierEpoch`（`max(t_user_credit.updated_at)`）与 `snapshotMaxId`；epoch 变化时返回 40000「排序已更新，请重新翻页」，前端回第一页。接单导致行退出大厅时仍严格不重不漏 |
| O-4「标题与正文都参与匹配」 | 社区 `Post` 没有 `title` 字段，只有 `content` 与 `tags` | 交易帖匹配 `title + description`；社区帖匹配 `content + tags`。不虚构 title 列 |
| O-6「每行显示最近活跃」 | 全仓没有 `last_login/last_active` 字段 | 以「作为卖家的最近一笔订单 `updated_at`」派生；不新增登录埋点与个人数据字段（红线 7） |
| O-3「分类、关键词、金额区间、排序进 URL」 | 现有大厅只支持 `keyword/category/sort`，金额区间前后端都没有 | 新增 `minPrice/maxPrice`；前端筛选栏补金额区间输入 |
| O-9「以路由清单为基准比对」 | 无 OpenAPI、无路由清单脚本；`§1.4` 停留在 S2 | 新增只读审计脚本 `scripts/docs/route_audit.py`（只比对、不生成文档）；文档补齐 5 个缺失模块与新增参数 |
| O-7「按产品决定不做配额——这条要改」 | 当前确无配额 | 每日配额固定 5 次，进配置 `app.trade.invite-daily-quota`，不商品化 |
| O-1 总窗口 | 文档 D-1 建议 48h，当前代码 24h | **已拍板 48h**：T0 开案 → +24h 首轮 → +36h 次轮 → +48h 兜底 |
| O-7 邀请建模 | 当前无独立邀请表；一条定向帖 = 一条邀请 | **已拍板扩展 `trade_post`**：`invite_status/invite_read_at/invite_expire_at` + 独立屏蔽表，不新建邀请主表 |

---

## 二、已拍板口径（执行时不得再改）

1. **D-1 投票总窗口 48h**：`voting_started_at + 24h` 首轮邀 5 人，`+36h` 次轮邀 10 人，`+48h` 票不足升 L3。任何时刻**单边**累计 3 票立即定案（与现有 `tallyIfSettled` 一致；2:1 继续投票），后续轮次取消。
2. **D-2 两轮不重叠**：次轮候选必须排除首轮已推者；同一案同一人只推一次（唯一键兜底）。
3. **D-3 邀请不计评审经历**：只有实际投票才写 `JURY` 事实与 `agreeCount`；仅收到邀请不产生任何信用事件或扣分。
4. **D-4 达人榜保持登录可见**：现有 `SecurityConfig` 已要求 JWT，不开放匿名。
5. **D-5 订阅默认关闭**：没有订阅行即完全静默；订阅是加速，不是看单门槛。
6. **D-6 邀请每日配额 5**：`app.trade.invite-daily-quota:5`；只能按自然日重置，不得购买或积分兑换。
7. **D-7 不做中文分词**：本迭代用 `LIKE` + 索引可用的过滤 + 硬性分页上限；不承诺中文分词质量，不引入外部搜索。
8. **O-3 只做 keyset**：排序键 `(tier, id desc)` 稳定唯一；`cursor` 为 opaque 字符串；前端页码只作展示，刷新以 `cursor` 为准。禁用 offset。
9. **O-2 只给私信页开软导航**：同 route、仅 args 变化的 hash 更新不触发整页 `render()`；其他页面维持「换页即重建」。
10. **O-7 状态机以 `trade_post.invite_status` 为准**：`PENDING / ACCEPTED / REJECTED / EXPIRED / WITHDRAWN`；资金与订单状态仍以 `trade_order` 为准，两者在同一事务内同步，不允许单独变更。
11. **O-8 摘要算法不改**：保持 `orderId|sellerId|note|images|files|createdAt` 的 SHA-256，避免历史凭证全部失效；只新增校验入口，并把「分隔符/时区」的已知边界写进文档。
12. **O-5 每日上限 5 条**：`app.subscription.daily-push-cap:5`；超出后每人每天只保留一条汇总通知，不逐条刷屏。
13. **匿名性由类型保证**：榜单、凭证、订阅任何 DTO 都不得新增 username / 学院 / 联系方式字段；昵称缺失用「同学 #id」。
14. **所有新增文案不得出现**「征信 / 信用记录 / 评分体系」；统一「平台内评价分 / 履约分 / 邀请」。

---

## 三、Global Constraints

- 包根 `com.campus.bounty`；新增 `subscription` 包与 `trade`、`credit` 平级。
- 统一 `ApiResponse<T>`；业务错误抛 `BizException`（HTTP 200 + code 40000）；时间 `LocalDateTime`；金额 `BigDecimal`；JWT 无状态。
- **生产 `ddl-auto=validate`**：实体列名/可空性/精度/长度必须与迁移脚本逐字一致。H2 照实体建表，永远不会发现列名写错；每个新列/新表都要进迁移契约测试。
- **迁移方式**：无 Flyway。SQL 放 `db/migrations/`，按日期序执行，每份配 `-rollback.sql`，幂等风格照 `2026-11-28-bounty-invite.sql`（`information_schema` + `PREPARE/EXECUTE` + 末尾自检）。
- **2 连接池纪律**：`@Scheduled` 方法本身不得标 `@Transactional`；扫描 id → 逐条调用另一个 bean 的短事务；单条失败 `catch RuntimeException` 不中断整轮；禁止 N+1 逐用户查询，能批量就批量。
- **通知类型列宽 24**：新增常量集中到 `NotificationTypes`；先算长度再命名。
- **每次改动后日终对账仍 `BALANCED`**：涉及冻结/解冻的 Task（O-7）必须跑 `ReconService`。
- **前端无测试框架**：验收 = `npm run build` + 手工清单；O-2 的接口调用次数用 DEV 埋点 `window.__chatDebug` 或浏览器网络面板断言。
- **每个 Task 结束必须能单独跑测试并提交**；注释只写「为什么」。
- **不改 S6 口径**：口碑分贝叶斯参数、履约 12 分制、FulfilTier 五档、判责五档、达人榜门槛与排序、评审事实 `delta=0`，一律不动。

---

## 四、数据模型变更

### 4.1 迁移文件

| 文件 | 内容 |
|---|---|
| `db/migrations/2026-11-29-s7-jury-ladder.sql`（+ rollback） | `t_dispute_case` 加 `voting_started_at`、`jury_round`；新建 `t_jury_invite` |
| `db/migrations/2026-11-29-s7-invite-state.sql`（+ rollback） | `trade_post` 加 `invite_status/invite_read_at/invite_expire_at` 与两个索引；新建 `t_invite_block`；回填历史定向帖 |
| `db/migrations/2026-11-29-s7-subscription.sql`（+ rollback） | 新建 `t_bounty_subscription`、`t_subscription_digest`；`t_notification` 加 `(user_id, type, created_at)` 索引 |

### 4.2 表结构

```sql
-- 陪审递补留痕：早结案/升级时把 PENDING 置 CANCELLED
CREATE TABLE t_jury_invite (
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
);

-- 邀请屏蔽：被邀请人拒绝时可选「不再接收此人邀请」
CREATE TABLE t_invite_block (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  invitee_id BIGINT NOT NULL,
  publisher_id BIGINT NOT NULL,
  created_at DATETIME NOT NULL,
  UNIQUE KEY uk_invite_block (invitee_id, publisher_id)
);

-- 新单订阅
CREATE TABLE t_bounty_subscription (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  keyword VARCHAR(50) NULL,
  category VARCHAR(30) NULL,
  min_amount DECIMAL(10,2) NULL,
  enabled TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL,
  updated_at DATETIME NOT NULL,
  KEY idx_subscription_user (user_id, enabled)
);

-- 每日汇总（超出单推上限后只保留一条）
CREATE TABLE t_subscription_digest (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  user_id BIGINT NOT NULL,
  digest_date DATE NOT NULL,
  item_count INT NOT NULL,
  notification_id BIGINT NULL,
  UNIQUE KEY uk_subscription_digest (user_id, digest_date)
);
```

`trade_post` 回填规则（只在 `invite_status IS NULL` 时执行，幂等）：

```sql
UPDATE trade_post p
LEFT JOIN trade_order o ON o.post_id = p.id
SET p.invite_status = CASE
      WHEN o.status IN ('IN_PROGRESS','CONFIRMING','DISPUTED','COMPLETED','AFTER_SALE','REFUNDED') THEN 'ACCEPTED'
      WHEN o.status = 'CANCELLED' THEN 'WITHDRAWN'
      WHEN p.deadline IS NOT NULL AND p.deadline <= NOW() THEN 'EXPIRED'
      ELSE 'PENDING'
    END,
    p.invite_expire_at = p.deadline
WHERE p.invited_seller_id IS NOT NULL AND p.invite_status IS NULL;
```

### 4.3 实体与配置

- `TradePost` 加 `InviteStatus inviteStatus`、`LocalDateTime inviteReadAt`、`LocalDateTime inviteExpireAt`。
- `DisputeCase` 加 `LocalDateTime votingStartedAt`、`int juryRound`。
- 新实体：`JuryInvite`（含 `status/expireAt`）、`InviteBlock`、`BountySubscription`、`SubscriptionDigest`。
- 新配置类：`JuryProperties`（`app.jury`：`vote-window-hours=48`、`round1-after-hours=24`、`round2-after-hours=36`、`round1-size=5`、`round2-size=10`、`max-pending-invites=3`）；`SubscriptionProperties`（`app.subscription`：`daily-push-cap=5`、`max-per-user=10`）。
- `TradeProperties` 加 `inviteDailyQuota=5`。

---

## 五、接口清单

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/trade/posts` | 登录 | **保持原样**（数组），供首页、既有测试与管理脚本消费，本迭代不改 |
| GET | `/api/trade/hall` | 登录 | 新增：`minPrice/maxPrice/cursor/size` → `HallPageView`；大厅改用此接口 |
| GET | `/api/trade/posts/facets` | 登录 | 分类计数，替代前端「再拉一次全量」 |
| GET | `/api/search` | 登录 | 新增 `sort/cursorPosts/cursorTradePosts/size`；返回分组分页对象 |
| GET | `/api/subscriptions` | 登录 | 我的订阅 |
| POST | `/api/subscriptions` | 登录 | 创建订阅（keyword/category/minAmount 至少一项） |
| PATCH | `/api/subscriptions/{id}` | 登录 | 启停（`enabled`） |
| DELETE | `/api/subscriptions/{id}` | 登录 | 退订 |
| GET | `/api/credit/takers?category=` | 登录 | 达人榜分类筛选；行内新增近 30 天单量、接单余量、最近活跃、可邀标记 |
| GET | `/api/trade/invites/mine?box=received\|sent` | 登录 | 邀请收件箱 / 我发出的邀请；返回状态与已读 |
| GET | `/api/trade/invites/quota` | 登录 | 今日配额与剩余 |
| POST | `/api/trade/invites/posts/{postId}/read` | 被邀请人 | 标记已读 |
| POST | `/api/trade/invites/orders/{orderId}/reject` | 被邀请人 | `{block:true}` 可同时屏蔽发布者 |
| POST | `/api/trade/invites/orders/{orderId}/withdraw` | 发布者 | 撤回待回应邀请并解冻 |
| POST | `/api/admin/orders/{id}/delivery/verify` | ADMIN | 重算摘要并与存储值比对 |
| GET | `/api/jury/cases/{id}` | 合格评审 | 返回新增 `votingStartedAt/inviteRound`（既有字段扩展，不新增路径） |

响应形状（执行时以此为准）：

```jsonc
// GET /api/trade/hall
{ "items": [ /* TradePost */ ], "nextCursor": "djF8cmFua3wwfDEyM3wxMnwxfGFiYw", "hasMore": true }

// GET /api/search
{ "keyword": "快递", "empty": false,
  "posts":      { "items": [], "nextCursor": null, "hasMore": false },
  "tradePosts": { "items": [], "nextCursor": "aWQ6MTIz", "hasMore": true } }

// POST /api/admin/orders/{id}/delivery/verify
{ "orderId": 1, "deliveryId": 9, "status": "CONSISTENT|MISMATCH|NO_DIGEST",
  "matches": true, "digestShort": "a1b2c3d4e5f6", "storedDigestShort": "a1b2c3d4e5f6",
  "checkedAt": "2026-11-29T10:00:00" }
```

---

## 六、文件结构（新增部分）

```
campus-bounty-user-backend/src/main/java/com/campus/bounty/
├─ dispute/
│  ├─ JuryInvite.java / JuryInviteRepository.java / JuryInviteStatus.java
│  ├─ JuryEligibilityService.java           # 从 JuryService 抽出的公开资格判定
│  └─ JuryProperties.java
├─ trade/
│  ├─ InviteStatus.java / InviteBlock.java / InviteBlockRepository.java
│  ├─ InviteService.java / InviteExpiryScheduler.java
│  ├─ HallCursor.java
│  └─ dto/HallPageView.java / HallFacetView.java / InviteQuotaView.java
├─ common/
│  └─ LikePattern.java                      # 大厅/搜索共用的 LIKE 转义
├─ subscription/
│  ├─ BountySubscription.java / BountySubscriptionRepository.java
│  ├─ SubscriptionDigest.java / SubscriptionDigestRepository.java
│  ├─ SubscriptionService.java / SubscriptionMatcher.java
│  ├─ SubscriptionController.java / SubscriptionProperties.java
│  └─ dto/SubscriptionView.java
├─ search/
│  └─ dto/SearchPageView.java / SearchGroupView.java
└─ admin/
   └─ AdminDeliveryController.java

frontend/
├─ subscriptions.js                         # 新订阅页 presenter
└─ （修改）App.vue / communication.js / marketplace.js / takers.js / SearchView.vue

scripts/docs/route_audit.py                 # 路由清单与文档差集审计（只读）
```

---

## 七、任务拆分

### Task 0：开工基线与目标文档入库（1h）

**Files** `docs/校园悬赏平台-Sprint7-迭代目标.md`（当前未跟踪）

- [ ] **Step 1** `git status` 确认仅目标文档未跟踪；提交 `docs(s7): 纳入 Sprint7 迭代目标`，避免后续 diff 混入。
- [ ] **Step 2** 基线全绿：`cd campus-bounty-user-backend && ./mvnw.cmd -q test`。
- [ ] **Step 3** 双前端基线：`cd frontend && npm ci && npm run build`；`cd admin-frontend && npm run build`。
- [ ] **Step 4** 记录基线提交 hash 到 Task 14 的验收记录素材中。

---

### Task 1：O-1 陪审三级递补——数据、候选与调度（7h）

**Files** Create `db/migrations/2026-11-29-s7-jury-ladder.sql`（+ rollback）、`dispute/JuryInvite.java`、`JuryInviteRepository.java`、`JuryInviteStatus.java`、`JuryEligibilityService.java`、`JuryProperties.java`；Modify `dispute/DisputeCase.java`、`DisputeCaseRepository.java`、`JuryTaskRepository.java`、`JuryService.java`（含 `sweepExpired` 包装）、`DisputeScheduler.java`、`notification/NotificationTypes.java`；Test `dispute/JuryLadderTest.java`、`dispute/MigrationContractJuryLadderTest.java`

**Interfaces**

- 迁移：`t_dispute_case` 加 `voting_started_at DATETIME NULL`、`jury_round TINYINT NOT NULL DEFAULT 0`；回填在途 VOTING 案件 `voting_started_at = DATE_SUB(vote_deadline, INTERVAL 24 HOUR)`（旧窗口按 24h 反推仅用于历史案，新案一律写真实 T0）。新建 `t_jury_invite(case_id, juror_id, round_no, status, invited_at, expire_at)`，唯一键 `(case_id,juror_id)`，索引 `(juror_id,status,expire_at)`、`(case_id,round_no)`。
- `JuryEligibilityService.globalReason(userId)` / `caseReason(caseId, userId)`：把 `JuryService` 现有两个 private 方法原样搬出，条件只写一处；`JuryService` 改为委托，行为不变。
- `JuryService.openVoting(caseId)`：`votingStartedAt=now`、`juryRound=0`、`voteDeadline=now+voteWindowHours`。
- `DisputeCaseRepository` 新增轮次扫描：
  ```java
  @Query("""
  select c.id from DisputeCase c
  where c.status = com.campus.bounty.dispute.CaseStatus.VOTING and c.verdictId is null
    and (c.voteDeadline <= :now
         or (c.juryRound < 1 and c.votingStartedAt <= :round1Before)
         or (c.juryRound < 2 and c.votingStartedAt <= :round2Before))
  order by c.id
  """)
  List<Long> findVotingDueForSweep(now, round1Before, round2Before, Pageable page);
  ```
  **必须替换**现有「只查 `voteDeadline <= now`」的 VOTING 段，否则轮次永远不会触发。
- `JuryService.sweepVoting(caseId, now)`（`@Transactional`，`sweepExpired` 保留为 `sweepVoting(caseId, now)` 的包装以免改旧测试）：
  1. 锁案；非 `VOTING` 或已有 `verdictId` → 返回。
  2. **先判截止**：`now >= voteDeadline` → 批量把该案 `PENDING` 邀请置 `CANCELLED` → `markLegacyMissing` → `escalate`；返回。
  3. `max(buyerVotes, sellerVotes) >= 3` → 取消 `PENDING` 邀请（正常已由 `vote()` 结案）；返回。
  4. `juryRound < 1 && now >= start+24h` → `issueRound(1, 5)`；`juryRound=1`。
  5. `juryRound < 2 && now >= start+36h` → `issueRound(2, 10)`；`juryRound=2`。
  - 调度器错过 36h 时允许同一轮 sweep 先补首轮再补次轮；但**已经到 48h 时不得补发**，必须先升级。
  - `issueRound` 即使候选为 0 也要推进 `juryRound` 并保存，否则每个扫描周期都会重试。
  - `conclude()` 与 `escalate()` 内同样批量把本案 `PENDING` 邀请置 `CANCELLED`，不能只依赖调度器；否则第三票定案后邀请列表仍显示「待回应」。
- `issueRound` 候选：一条 JPQL 取全部合格候选（校园规模，`PageRequest.of(0, 500)`），返回 `JurorCandidate(userId, fulfilPoints)` 投影，再做批量擅长度查询与 Java 排序。**禁止**先按履约分截断再算擅长，否则低分高擅长者会被静默丢失。
  ```java
  @Query("""
  select new com.campus.bounty.dispute.JurorCandidate(u.id, coalesce(c.fulfilPoints, :defaultFulfil))
  from User u left join UserCredit c on c.userId = u.id
  where u.role = 'STUDENT' and u.status = 'ACTIVE'
    and coalesce(c.fulfilPoints, :defaultFulfil) >= :juryFloor
    and coalesce(c.creditScore, :priorMean) >= :minRepute
    and not exists (select s.id from JurorStat s
                    where s.userId = u.id and s.suspendedUntil > :now)
    and u.id not in :excluded
    and (select count(o.id) from TradeOrder o
         where o.status in (COMPLETED, AFTER_SALE, REFUNDED)
           and (o.buyerId = u.id or o.sellerId = u.id)) >= :minCompleted
    and (select count(i.id) from JuryInvite i
         where i.jurorId = u.id and i.status = PENDING and i.expireAt > :now) < :maxActiveInvites
  order by coalesce(c.fulfilPoints, :defaultFulfil) desc, u.id asc
  """)
  List<JurorCandidate> findEligibleJurors(... Pageable page);
  ```
  `excluded` = 当事人 + `TradeOrderRepository.findCounterparties(parties)` + 本案已投 `JuryTask` + 本案已推 `JuryInvite`，再补 `-1L` 防止空 `IN` 列表。阈值全部来自 `JuryProperties`/`FulfilTier`，不写死 4.0/6.0。
- 排序所需的批量统计（三条，禁止 N+1，均按 `jurorId in :ids` 分组）：
  - 同 `category` 有效投票数；
  - 同 `reasonCode` 有效投票数；
  - 近 30 天有效投票数（`t.votedAt >= :recentSince`）。
  - 排序：`sameCategory×2 + sameReasonCode` 降序 → 履约分降序 → 近 30 天评审数降序 → `userId` 升序。
- 通知：类型 `JURY_INVITE`，`refId=caseId`，文案「案件 #id 邀请你参与评审，可忽略、不影响信用；邀请不是派单，席位满后仍可能无法投票」。

- [ ] **Step 1** 失败测试：`zero_vote_case_sends_five_invites_after_twenty_four_hours`、`two_vote_case_sends_ten_more_at_thirty_six_hours_without_overlap`、`three_vote_case_settles_early_and_sends_no_invitation`、`split_two_one_does_not_settle`、`zero_vote_case_escalates_at_forty_eight_hours_with_reason`、`invitations_create_no_credit_events_or_penalties`、`same_juror_is_never_invited_twice_for_one_case`、`pending_invite_cap_is_respected`、`ineligible_party_and_counterparty_are_excluded`、`empty_candidate_pool_still_advances_the_round`、`round_markers_survive_scheduler_restart`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现（测试用 `JdbcTemplate` 改 `voting_started_at/vote_deadline` 造 24h/36h/48h 场景，禁止 `Thread.sleep`；15 名评审用 JDBC 批量插订单，不要逐个走发布/接单）→ **Step 4** 回归 `JuryCourtTest,JuryRatioTest,JuryEligibilityGateTest` → **Step 5** Commit `feat(s7): 小法庭票源三级递补与定向邀请`

---

### Task 2：O-1 前端阶段提示与邀请文案（3h）

**Files** Modify `dispute/JuryCaseView.java`、`JuryService.java`（视图组装）、`frontend/dispute.js`、`frontend/communication.js`（通知映射）；Test 复用 `JuryLadderTest`

**Interfaces**

- `JuryCaseView` 新增 `votingStartedAt`、`inviteRound`、`expectedCloseAt`（= `voteDeadline`）。
- 案件页头部显示「预计结案：{voteDeadline}」与阶段标签：`自愿评审中` / `已邀请 N 位评审` / `即将转管理员`；文案统一「邀请你评审，可忽略，不影响信用」。
- 通知点击映射：`JURY_INVITE` → `#/jury/case/{refId}`；`noticeTypes` 增加中文名「评审邀请」。

- [ ] **Step 1** 后端视图字段断言并入 `JuryLadderTest` → **Step 2** 改 `dispute.js` 阶段条与 `communication.js` 深链 → **Step 3** `cd frontend && npm run build` → **Step 4** 手工：造 0 票案件，查看阶段从「自愿评审中」变为「已邀请 5 位评审」 → **Step 5** Commit `feat(s7): 小法庭阶段提示与评审邀请文案`

---

### Task 3：O-3 大厅 keyset 分页后端（6h）

**Files** Create `trade/HallCursor.java`、`trade/dto/HallPageView.java`、`trade/dto/HallFacetView.java`、`common/LikePattern.java`；Modify `trade/TradePostRepository.java`、`TradePostService.java`、`TradeController.java`；Test `trade/HallPagingTest.java`

**Interfaces**

- **保留 `GET /api/trade/posts` 原样**；新增 `GET /api/trade/hall`：`type/category/keyword/minPrice/maxPrice/sort=rank|time/cursor/size(默认 12, 上限 50)` → `HallPageView(items, nextCursor, hasMore)`。
- `GET /api/trade/posts/facets`：同筛选条件（不含 category）→ `List<HallFacetView(category,count)>`；一条聚合查询，替代前端「再拉一次全量」。
- 排序实现用**单条 JPQL + `Pageable`**，不写原生派生表、不做二次 `findAllById`：
  ```java
  @Query("""
  select p from TradePost p
  left join UserCredit c on c.userId = p.publisherId
  where p.status = com.campus.bounty.trade.PostStatus.OPEN
    and (p.type <> com.campus.bounty.trade.PostType.BOUNTY or p.deadline is null or p.deadline > :now)
    and (:type is null or p.type = :type)
    and (:category is null or p.category = :category)
    and (:kw is null or p.title like :kwPattern escape '\\')
    and (:minPrice is null or p.price >= :minPrice)
    and (:maxPrice is null or p.price <= :maxPrice)
    and p.invitedSellerId is null
    and (:hideBlocked = false or c.fulfilPoints is null or c.fulfilPoints >= 0)
    and p.id <= :snapshotMaxId
    and (:cursorId < 0
         or case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                 when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                 when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                 else 3 end > :cursorTier
         or (case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                  when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                  when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                  else 3 end = :cursorTier and p.id < :cursorId))
  order by case when coalesce(c.fulfilPoints, 12.0) >= 10 then 0
                when coalesce(c.fulfilPoints, 12.0) >= 6 then 1
                when coalesce(c.fulfilPoints, 12.0) >= 3 then 2
                else 3 end asc, p.id desc
  """)
  List<TradePost> searchRankedPage(..., int cursorTier, long cursorId, long snapshotMaxId, Pageable pageable);
  ```
  - 首屏 `cursorTier=-1, cursorId=-1`；**不要用 `null` 当游标参数**（H2 推断不出类型）。
  - 每页 `PageRequest.of(0, size+1)`，多 1 条判 `hasMore` 并裁掉。
  - `snapshotMaxId = select max(p.id) from TradePost p`（首屏计算并写进 cursor），后续页排除新发布帖，保证快照稳定。
  - `tierEpoch = select max(c.updatedAt) from UserCredit c` 也写进 cursor；后续页若不一致 → `BizException("排序已更新，请重新翻页")`，前端回第一页。这样「翻页途中履约档位真实变化」不会静默重复/漏项。
- `sort=time` 单独一条 `id` keyset（`p.id < :cursorId`），保持既有「不隐藏负履约分」语义；`sort=rank` 保持 `hideBlocked=true`。
- `HallCursor`：`Base64Url("v1|rank|<tier>|<id>|<snapshotMaxId>|<tierEpochMillis>|<filterFp>")`；`filterFp` = `type|category|keyword|sort|minPrice|maxPrice` 的 SHA-256 前 12 位。解码失败、sort 不符、fingerprint 不符 → `BizException("翻页游标无效")`。
- `LikePattern`：把 `\`、`%`、`_` 转义后再包 `%...%`，大厅与搜索共用；关键词输入 `%` 不再等于全匹配。

- [ ] **Step 1** 失败测试：`hall_pages_through_five_tiers_without_gaps_or_duplicates`（30 条/5 档）、`accepting_an_order_mid_pagination_does_not_duplicate_or_skip`、`tier_change_mid_pagination_is_rejected_with_clear_message`、`new_post_after_first_page_is_not_in_later_pages`、`cursor_is_opaque_and_bound_to_filters`、`like_wildcards_are_treated_as_literal`、`invited_posts_are_absent_from_every_page_and_facet`、`facets_match_hall_visibility`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现（JPQL + `Pageable`；`facets` 聚合）→ **Step 4** 回归 `HallQueryTest,InviteTest` → **Step 5** Commit `feat(s7): 大厅 keyset 分页与分类计数`

---

### Task 4：O-3 前端大厅分页与金额筛选（4h）

**Files** Modify `frontend/marketplace.js`、`frontend/marketplace.css`

- [ ] **Step 1** 删除「同时拉两次全量」：列表走 `GET /api/trade/hall`，分类计数走 `facets`；首页 `home.js` 暂不动（保持旧接口）。
- [ ] **Step 2** URL 参数：`category/keyword/minPrice/maxPrice/sort/cursor/p`；筛选变更重置 `cursor` 与 `p=1`；刷新后从 URL 恢复。
- [ ] **Step 3** 分页 UI：上一页用 `history.back()`（浏览器历史保存前一个 cursor），下一页用 `nextCursor` + `p+1`；显示「第 p 页」；`hasMore=false` 禁用下一页；移除「显示其余 N 条」。
- [ ] **Step 4** 游标失效处理：后端返回「排序已更新，请重新翻页」时，清空 `cursor/p` 回第一页并提示，不静默重复。
- [ ] **Step 5** 手工：5 档数据逐页翻到底，URL 刷新一致；接力翻页无重复 → `npm run build` + Commit `feat(s7): 大厅显式翻页与金额区间筛选`

---

### Task 5：O-4 搜索下沉到数据库（5h）

**Files** Create `search/dto/SearchPageView.java`、`SearchGroupView.java`；Modify `search/SearchService.java`、`SearchController.java`、`community/PostRepository.java`、`trade/TradePostRepository.java`；Modify `frontend/SearchView.vue`；Test `search/SearchDatabaseTest.java`

**Interfaces**

- `GET /api/search?keyword=&sort=relevance|time&size=20&cursorPosts=&cursorTradePosts=`。
- 空/空白关键词：`empty=true`，两组均为空，不执行全量查询。
- 社区：`status='VISIBLE' and (content like :kwPattern escape '\\' or tags like :kwPattern escape '\\')`；相关度 = content 命中优先，其次 tags，再 `id desc`。
- 交易：`status='OPEN'`、未过期、`invited_seller_id is null`、`(title like :kwPattern escape '\\' or description like :kwPattern escape '\\')`；相关度 = title 命中优先，其次 description，再 `id desc`。
- 关键词统一走 Task 3 的 `LikePattern`（转义 `\ % _`），输入 `%` 不再等于全匹配。
- 两组各自 keyset（`id < :afterId`）、`size+1` 判 `hasMore`；单次响应上限 `2×size`，不把全表载入应用。
- 前端 `SearchView.vue`：分组展示、每组独立「下一页」（cursor 进 URL `pc/tc`）、排序切换、空关键词提示。

- [ ] **Step 1** 失败测试：`search_two_thousand_rows_returns_bounded_page`、`title_keyword_is_found`、`pagination_is_stable_without_duplicates`、`blank_keyword_returns_empty_not_full_table`、`invited_posts_are_absent_from_search`、`community_tags_are_searchable`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现后端 → **Step 4** 改 `SearchView.vue` + `npm run build` → **Step 5** Commit `feat(s7): 搜索下沉数据库并支持分页排序`

---

### Task 6：O-5 新单订阅后端与通知代理（6h）

**Files** Create `db/migrations/2026-11-29-s7-subscription.sql`（+ rollback）、`subscription/*`（实体、仓库、服务、控制器、配置、匹配器、DTO）；Modify `trade/TradePostService.java`（发布后调用订阅匹配）、`notification/NotificationTypes.java`、`NotificationRepository.java`、`NotificationService.java`、`frontend/vite.config.js`、`frontend/nginx.conf`；Test `subscription/SubscriptionNotifyTest.java`

**Interfaces**

- 不使用领域事件：`TradePostService.publish` 与 `publishService` 在**新建成功路径**末尾直接调用 `subscriptionService.onPublished(post)`，整体 `try/catch` 只记日志，订阅失败不影响发布。理由：`@TransactionalEventListener(AFTER_COMMIT)` 在 2 连接池下会一边占着原事务连接一边开新事务，连接成本高于收益；直接调用复用同一连接，通知与发布同事务提交/回滚。
- **定向邀请不发订阅**：`publishInvite` 走 `buildBounty`，但 `onPublished` 只在 `publish`/`publishService` 调用，不放进 `buildBounty`；`invitedSellerId != null` 时也直接跳过。
- 匹配：关键词在 `title + description` 中 `contains`（忽略大小写），分类等值，金额 ≥ `minAmount`；排除发布者本人。
- 每日上限：`NotificationRepository.countByUserIdAndTypeAndCreatedAtGreaterThanEqual` 查当日 `BOUNTY_MATCH` 通知数；未达上限 → 单条推送，`refId=postId`；达到上限 → 更新/创建当日 `t_subscription_digest`，并只保留一条 `BOUNTY_MATCH_DIGEST` 通知。新增 `NotificationService.rewriteContent(id, content)`（只改内容、**不发布 `NotificationPushed`**），避免汇总每次递增都触发一条 WS。
- 接口：`GET/POST/PATCH/DELETE /api/subscriptions`；每人最多 10 条；`keyword/category/minAmount` 至少一项。
- 通知类型：`BOUNTY_MATCH`(13)、`BOUNTY_MATCH_DIGEST`(19)，均 ≤24。
- 代理：`vite.config.js` 与 `nginx.conf` 增加 `^/ws/notify`，与 `/ws/chat` 同配置。

- [ ] **Step 1** 失败测试：`matching_post_pushes_notification_with_deep_link`、`non_matching_post_is_silent`、`daily_cap_merges_into_one_digest`、`unsubscribed_user_receives_nothing`、`invited_post_never_triggers_subscription`、`subscription_requires_at_least_one_condition`、`notification_ws_is_proxied_in_dev_and_nginx`（读配置文件断言）
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现 → **Step 4** 回归 `NotifyRealtimeTest,NotificationFlowTest` → **Step 5** Commit `feat(s7): 新单订阅匹配、每日上限与通知代理`

---

### Task 7：O-5 前端订阅入口（4h）

**Files** Create `frontend/subscriptions.js`；Modify `frontend/App.vue`（路由集合/标题/导航分组/分发）、`frontend/marketplace.js`（大厅「订阅当前筛选」）、`frontend/communication.js`（通知映射）

- [ ] **Step 1** 新路由 `#/subscriptions`：列表、启用开关、删除、创建表单；空态说明「默认关闭，订阅后才推送」。
- [ ] **Step 2** 大厅筛选栏加「订阅这类新单」，预填当前 `category/keyword/minPrice`。
- [ ] **Step 3** 通知映射：`BOUNTY_MATCH` → `#/trade/{refId}`；`BOUNTY_MATCH_DIGEST` → `#/bounties`。
- [ ] **Step 4** 手工：订阅「分类=跑腿 + 关键词=快递」→ 发布匹配单收到通知；发布不匹配单无通知 → **Step 5** `npm run build` + Commit `feat(s7): 用户端订阅管理与大厅订阅入口`

---

### Task 8：O-6 达人榜从荣誉墙变入口（5h）

**Files** Modify `credit/dto/TakerRowView.java`、`credit/TakerBoardService.java`、`credit/TakerBoardController.java`、`credit/UserCreditRepository.java`、`trade/TradeOrderRepository.java`、`frontend/takers.js`；Test `credit/TakerBoardEntryTest.java`

**Interfaces**

- `GET /api/credit/takers?category=`；分类条件 = 该用户在已完成订单中至少一单属于该分类。筛选时把该分类强制放进返回的 `categories` 首位（即使它不在原 Top2），保证「榜上每人的擅长分类包含该分类」可直接验证。
- `TakerRowView` 新增：`int recentCompleted30d`、`int activeOrders`、`int concurrentLimit`、`boolean invitable`、`LocalDateTime lastActiveAt`。
- 批量查询（禁止逐人）：
  - 近 30 天完成数：`confirmed_at >= since` 且状态 `COMPLETED/AFTER_SALE/REFUNDED`，按 seller 分组。
  - 在途数：状态 `IN_PROGRESS/CONFIRMING/DISPUTED`，按 seller 分组。
  - 最近活跃：`max(updated_at)`，按 seller 分组。
- `invitable = 当前档位可接单 && activeOrders < concurrentLimit`；前端按钮禁用显示「暂不可邀」；后端 `requireInvitee` 仍独立拒绝（前端不作为唯一防线）。屏蔽关系由 Task 9 的邀请接口统一处理，不在榜单 DTO 中暴露。
- 隐私不变：仍不含 username/学院/联系方式。

- [ ] **Step 1** 失败测试：`category_filter_only_returns_takers_with_that_category`、`full_capacity_taker_is_not_invitable`、`backend_rejects_invite_even_if_frontend_allows`、`board_invite_lands_in_invitee_inbox`、`taker_rows_never_expose_identity`、`last_active_is_derived_from_seller_orders`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现后端 → **Step 4** 改 `takers.js`（分类 chips 由首次榜单聚合、余量/活跃展示、按钮禁用）→ **Step 5** `npm run build` + Commit `feat(s7): 达人榜分类筛选、接单余量与邀请动线`

---

### Task 9：O-7 邀请有成本、有状态（7h）

**Files** Create `db/migrations/2026-11-29-s7-invite-state.sql`（+ rollback）、`trade/InviteStatus.java`、`InviteBlock.java`、`InviteBlockRepository.java`、`InviteService.java`、`InviteExpiryScheduler.java`、`trade/dto/InviteQuotaView.java`；Modify `trade/TradePost.java`、`TradePostService.java`、`TradeController.java`、`TradeOrderService.java`（接单置 `ACCEPTED`；新增内部取消）、`TradeProperties.java`、`notification/NotificationTypes.java`；Test `trade/InviteStateTest.java`、`trade/MigrationContractInviteStateTest.java`

**状态机（单一事务内同步 post/order/wallet）**

| 当前 | 触发 | 动作 | 结果 |
|---|---|---|---|
| `NULL` | `publishInvite` | 建帖/建单/冻结 | `PENDING`，`invite_expire_at = post.deadline` |
| `PENDING` | 被邀请人接单 | 现有 `accept` 校验通过后置位 | `ACCEPTED`、帖子 `LOCKED`、订单 `IN_PROGRESS`、钱保持冻结 |
| `PENDING` | 被邀请人拒绝 | 解冻 → 订单 `CANCELLED` → 帖子 `CLOSED`；可选写 `t_invite_block` | `REJECTED`，通知发布者 |
| `PENDING` | 发布者撤回 | 同上，通知被邀请人 | `WITHDRAWN` |
| `PENDING` | 发布者取消订单（现有 `cancel`） | 必须同步置位，否则过期调度会二次解冻 | `WITHDRAWN` |
| `PENDING` | `invite_expire_at <= now` | 同上，通知发布者 | `EXPIRED` |
| 其余 | 重复请求 | 幂等返回当前状态，不再解冻/通知 | — |

**Interfaces**

- 发布邀请检查顺序（同一事务、发布者 user 行锁内）：幂等键命中先返回 → `requireInvitee` 资格/容量预检 → 屏蔽表 `exists(invitee=被邀请人, publisher=发布者)` → 当日配额 → 建帖/建单/冻结 → `PENDING` + `invite_expire_at=post.deadline` → 通知。被屏蔽时文案用「对方当前不接受邀请」，不暴露「屏蔽」。
- 配额口径：**按当日已创建邀请数计，包含被拒绝/过期/撤回的邀请**；否则发布者可反复「邀请—拒绝」绕过配额骚扰。索引 `(publisher_id, created_at)`。
- 统一取消原语 `cancelPendingInvite(order, post, cancelBy, reason, targetStatus)`：状态守卫（订单必须 `PENDING && sellerId==null`，帖子 `invite_status==PENDING`）→ `walletService.unfreeze` → 订单 `CANCELLED` → 帖子 `CLOSED` + 目标状态。**所有取消路径必须收敛到这里**（拒绝/撤回/过期/发布者取消），否则会重复解冻。
- `GET /api/trade/invites/mine?box=received|sent`：返回 `status/read/readAt/expireAt`；`sent` 额外返回 `inviteeId/inviteeNickname`（昵称缺失用「同学 #id」），供发布者看已读与撤回。
- `GET /api/trade/invites/quota`：`{limit, used, remaining, resetAt}`。
- `POST /api/trade/invites/posts/{postId}/read`（只锁帖子）、`POST /api/trade/invites/orders/{orderId}/reject {block}`、`POST /api/trade/invites/orders/{orderId}/withdraw`。
- `accept` 新增：`invite_status` 必须 `PENDING`，`invite_expire_at` 未过；锁顺序保持现有 `order → post`。
- `extendDeadline`：帖子截止延长时，若邀请仍 `PENDING`，同步 `invite_expire_at = newDeadline`；已过期不允许「延长复活」，必须重新邀请（消耗新配额）。
- `BountyExpiryScheduler` 的 `findDueBountyNoticeIds` 增加 `p.invited_seller_id is null`：定向邀请由新调度器负责过期与解冻，否则会出现「提醒延长」与「自动解冻」同时发生的矛盾文案。
- `InviteExpiryScheduler`：`${app.trade.invite-expiry-scan-ms:60000}`，扫描 `PENDING && invite_expire_at <= now` 的订单 id，逐条短事务；与 `accept` 并发时只有一个赢家，失败方返回「邀请已处理」而不是 500。
- 屏蔽写入用 `INSERT ... ON DUPLICATE KEY UPDATE`（或捕获唯一键冲突后忽略），避免并发重复插入。
- 不产生任何信用事件或扣分；拒绝不处罚被邀请人。

- [ ] **Step 1** 失败测试：`invite_over_daily_quota_is_rejected_with_remaining`、`idempotency_key_does_not_double_freeze_or_notify`、`rejecting_with_block_prevents_future_invites_and_notifications`、`expired_invite_unfreezes_and_notifies_publisher`、`withdraw_unfreezes_and_notifies_invitee`、`buyer_cancel_marks_withdrawn_and_never_double_unfreezes`、`accepting_an_expired_invite_is_rejected`、`extending_deadline_moves_invite_expiry`、`bounty_expiry_reminder_is_suppressed_for_invited_posts`、`recon_stays_balanced_after_reject_cancel_and_expiry`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现（锁顺序统一 `order → post`；复用 `WalletService.unfreeze`，不复制资金逻辑）→ **Step 4** 回归 `InviteTest,DeliverOrderTest,BountyExpiryFlowTest` + `ReconService` → **Step 5** Commit `feat(s7): 定向邀请状态机、配额、拒绝屏蔽与过期解冻`

---

### Task 10：O-7 前端邀请状态与操作（5h）

**Files** Modify `frontend/takers.js`、`frontend/communication.js`、`frontend/App.vue`（标题/分组如需）、`frontend/styles/*.css`

- [ ] **Step 1** 邀请页加「收到的 / 我发出的」切换（同路由 `?box=sent`），状态 chip：待回应/已接受/已拒绝/已过期/已撤回。
- [ ] **Step 2** 收到邀请：打开即 `read`；显示未读点；「接单」走既有 `accept`；「拒绝」弹窗含「不再接收此人邀请」复选框。
- [ ] **Step 3** 我发出的：显示已读/未读、撤回按钮、过期时间、剩余配额。
- [ ] **Step 4** 通知深链：拒绝/过期/撤回 → `#/invites?box=sent`；新邀请 → `#/trade/{postId}` 保持不变。
- [ ] **Step 5** `npm run build` + 手工五状态 + Commit `feat(s7): 用户端邀请状态、拒绝屏蔽与配额展示`

---

### Task 11：O-8 交付凭证可校验（4h）

**Files** Create `trade/dto/DeliveryVerifyView.java`、`admin/AdminDeliveryController.java`；Modify `trade/DeliveryService.java`、`trade/dto/DeliveryView.java`、`admin/AdminQueries.java`（订单详情带交付摘要）、`frontend/marketplace.js`（短摘要 / 无摘要）、`admin-frontend/src/api/admin.ts`、`admin-frontend/src/views/orders/OrderDetailView.vue`、`admin-frontend/src/views/disputes/DisputeDetailView.vue`；Test `trade/DeliveryDigestVerifyTest.java`

**Interfaces**

- `DeliveryService.verify(orderId)`：取最新交付；`digest == null` → `NO_DIGEST`；否则用**同一算法**重算并比较 → `CONSISTENT / MISMATCH`；返回短摘要（前 12 位）。
- `POST /api/admin/orders/{id}/delivery/verify`：仅 ADMIN；管理端订单详情与争议详情都可通过订单 id 调用。
- 当事人：`DeliveryView` 增加 `digestShort`（`digest` 为空时返回 null，前端显示「无摘要」）；不新增当事人校验接口。
- 摘要算法不改；文档写明覆盖字段、分隔符与「含 `|` 字符的已知边界」。
- 非当事人仍由 `deliveryView` 的参与方校验拒绝。

- [ ] **Step 1** 失败测试：`intact_delivery_verifies_consistent`、`changing_one_character_in_note_breaks_the_digest`、`non_participant_cannot_read_delivery`、`legacy_delivery_without_digest_reports_no_digest`、`admin_can_verify_from_order_and_dispute_contexts`
- [ ] **Step 2** 运行确认失败 → **Step 3** 实现后端 → **Step 4** 管理端两页加「校验」按钮与结论展示 → **Step 5** `cd admin-frontend && npm run build` + Commit `feat(s7): 交付凭证校验与管理员比对入口`

---

### Task 12：O-2 私信页内切换不再整页重建（6h）

**Files** Modify `frontend/App.vue`、`frontend/communication.js`、`frontend/communication.css`；可选 `frontend/core.js`（仅复用 `routeHref`）

**软导航契约（App.vue）**

- `render()` 开始时清空 `softNavigator`。
- `ctx.setSoftNavigator(fn)`：登记当前 route 的页内处理器；页面 abort 时自动注销。
- `watch(route.fullPath)`：`readPage` 后若 `view.value && destination.route === view.value.route && softNavigator`，调用 `softNavigator(destination)`：
  - 返回 `true` → 同步 `view.value.hash/args` 与 `context.value.hash/args`，`return`，**不 `scrollTo`、不 `render()`**；
  - 返回 `false` 或抛错 → 回退整页 `render()`。
- 其他页面不注册 handler，行为完全不变。

**communication.js 改造**

- `peer` 由 `const` 改为状态对象 `{ peer, historySeq }`；在 `loadConversations()` 之前注册 `ctx.setSoftNavigator`。
- 布局拆成「左侧栏 + `[data-chat-host]`」；`switchPeer` 只替换 host 内的聊天区并重绑表单，不重建 `<main>`。从「无 peer 空状态」切到有 peer 时一次性写入 `chatPanel(peer)`；已有聊天窗口时只更新 header/history，不整块替换，避免丢失正在输入的内容。
- 历史按 peer 分区：`histories: Map<peerId, {items, loaded, controller}>`；切人只 abort 该 peer 的 controller；响应回来用 `state.peer === peerId` + 递增 `historySeq` 双重校验，丢弃过期响应。
- `savedMessages` 不再全局共享，改为各 bucket 的 `items`；禁止跨会话合并。
- 会话列表 single-flight：`conversationsPromise` 复用，初始化与 `socket.onopen` 合计只发 1 次 `/api/chat/conversations`；失败时清空 promise 允许重连重试。
- WebSocket 页面生命周期内只建一次；`onmessage` 的 ACK、接收、未读 toast 全部读取当前 `state.peer`。`pending` 记录发送时的 `peerId`，切人后的旧 ACK 只结束旧 pending，不写入新会话。
- 点击侧栏会话与搜索结果链接：给 `a` 加 `data-peer-id`，委托监听 `preventDefault` 后调 `ctx.go('messages', id)`（走 router，保证地址栏和 `route.fullPath` 同步，再由 watcher 走软切换）。**点击当前会话时直接返回**，避免 `ctx.go` 的同 hash 分支触发整页 `render()`。
- 冷启动 `#/messages/{id}` 与现在一致；无 peer 时自动选中最近会话改用 `ctx.go('messages', latest)`，会走软切换，不再整页重建。
- 切到 `recent` 中不存在的 peer 时，按需补 `GET /api/users/{id}/summary`（现有逻辑只在初始 peer 执行一次，要移进 `switchPeer`）。
- socket 关闭只在 `ctx.signal` abort（离开 messages 路由）时发生；软切换绝不关闭/重建 socket。
- 切人后聚焦输入框、仅聊天区滚动到底，不执行 `window.scrollTo(0,0)`。
- DEV 埋点：`window.__chatDebug = {conversations, sockets, renders, switches}`，供验收断言。

- [ ] **Step 1** 先手工复现基线：连续切 5 人，网络面板记录 `/api/chat/conversations` 2 次、WS 1 次、`history` 若干次
- [ ] **Step 2** 实现软导航契约 + `communication.js` 改造（先注册 handler，再 `loadConversations`）
- [ ] **Step 3** 手工验收：连切 5 人 `conversations=1`、`sockets=1`、`history=5`；保存 `document.querySelector('main')` 引用，切换后仍是同一节点；无「加载中…」；第 3 个会话历史正确、不串记录；冷启动 `#/messages/{id}` 正常
- [ ] **Step 4** 回归其他路由（首页/大厅/个人中心/达人榜/小法庭）仍整页重建正常 → **Step 5** `npm run build` + Commit `feat(s7): 私信页内会话切换与软导航`

---

### Task 13：O-9 接口文档与实现同源（5h）

**Files** Modify `docs/用户端后端接口文档.md`；Create `scripts/docs/route_audit.py`

- [ ] **Step 1** 重写 `§1.4 接口总览`：补 `credit`、`jury`、`invites`、`takers`、`subscriptions`、`delivery verify`；每行标注「实现状态 / 前端调用方」。
- [ ] **Step 2** 正文补模块章节：信用与达人榜、小法庭、定向邀请状态、订阅、凭证校验；同步本次变更的参数与响应形状（大厅/搜索从数组改对象）。
- [ ] **Step 3** 写只读审计脚本：解析 `*Controller.java` 的类级 `@RequestMapping` + 方法级 `@GetMapping/@PostMapping/...`（含同文件字符串常量），与文档中反引号包裹的 `METHOD /path` 做差集；差集非空退出码 1。
- [ ] **Step 4** 运行 `python scripts/docs/route_audit.py`，差集为 0；随机抽 10 个接口按文档调通。
- [ ] **Step 5** Commit `docs(s7): 接口文档补齐与路由清单审计脚本`

---

### Task 14：验收矩阵、演示数据与 S7 验收记录（6h）

**Files** Create `S7AcceptanceMatrixTest.java`；Modify `demo/DemoDataSeeder.java`、`docs/校园悬赏平台-Sprint7-迭代目标.md`（§七 待确认项置为已定）、Create `docs/校园悬赏平台-Sprint7-验收记录.md`

**演示数据（`app.demo.enabled=true`，幂等）**

- 30 条大厅悬赏覆盖 5 个履约档位，含分类/金额/关键词，便于翻页与筛选。
- 3 个小法庭案件：0 票（可推进到 24h/36h/48h）、2 票、3 票；时间字段可直接改库演示。
- 邀请五状态各一条 + 一条被屏蔽关系。
- 2 条订阅 + 一条已超日上限的汇总。
- 一条已生成 digest 的交付，供「改一个字符后失配」现场演示。

- [ ] **Step 1** 写 `S7AcceptanceMatrixTest`，覆盖第八节全部断言
- [ ] **Step 2** 补齐演示数据；确保重复执行不产生重复行
- [ ] **Step 3** 文档：S7 目标 §七 D-1～D-7 标注「已定 + 取值」；写 `Sprint7-验收记录.md`（结论/交付清单/验收场景/偏差/演示步骤/红线复核/遗留）
- [ ] **Step 4** 全量验证（见第九节）
- [ ] **Step 5** Commit `test(s7): S7 验收矩阵、演示数据与验收记录`

---

## 八、验收矩阵

| 编号 | 判定标准 | Task | 自动化断言 |
|---|---|---|---|
| O-1.1 | 0 票案件 24h 后产生 5 条邀请，收件人资格逐条可查 | 1 | `zero_vote_case_sends_five_invites_after_twenty_four_hours` |
| O-1.2 | 2 票案件 36h 后第二批 10 条且与首轮无交集 | 1 | `two_vote_case_sends_ten_more_at_thirty_six_hours_without_overlap` |
| O-1.3 | 单边 3 票案件窗口结束前定案，期间无邀请；2:1 不定案、继续投票 | 1 | `three_vote_case_settles_early_and_sends_no_invitation`、`split_two_one_does_not_settle` |
| O-1.4 | 始终 0 票 → `ESCALATED`，双方收到含原因通知 | 1 | `zero_vote_case_escalates_at_forty_eight_hours_with_reason` |
| O-1.5 | 邀请不产生履约分或评审事实负向事件 | 1 | `invitations_create_no_credit_events_or_penalties` |
| O-2.1 | 连切 5 个会话，conversations=1、WS=1、history=5 | 12 | 手工网络面板 + `window.__chatDebug` |
| O-2.2 | `<main>` 不被替换，不出现「加载中…」 | 12 | 手工 DOM 断言 |
| O-2.3 | 第 3 个会话历史正确、不串记录 | 12 | 手工 |
| O-2.4 | `#/messages/{id}` 冷启动行为一致 | 12 | 手工 |
| O-3.1 | 30 条覆盖 5 档，逐页取完 ID 集合等于全量且无重复 | 3 | `hall_pages_through_five_tiers_without_gaps_or_duplicates` |
| O-3.2 | 翻页途中接单（行退出大厅）不重不漏；新发布帖不插入后续页；真实档位重算返回「排序已更新」而非静默重复/漏项 | 3 | `accepting_an_order_mid_pagination_does_not_duplicate_or_skip`、`new_post_after_first_page_is_not_in_later_pages`、`tier_change_mid_pagination_is_rejected_with_clear_message` |
| O-3.3 | 刷新 URL 后筛选与页码一致 | 4 | 手工 |
| O-3.4 | 定向帖任何页、任何筛选都不出现 | 3 | `invited_posts_are_absent_from_every_page_and_facet` |
| O-4.1 | 2000 条数据单次搜索不把全表载入应用 | 5 | `search_two_thousand_rows_returns_bounded_page` |
| O-4.2 | 标题关键词可搜到 | 5 | `title_keyword_is_found` |
| O-4.3 | 分页稳定、翻到底不重复 | 5 | `pagination_is_stable_without_duplicates` |
| O-4.4 | 空关键词返回空而不是全量 | 5 | `blank_keyword_returns_empty_not_full_table` |
| O-5.1 | 订阅匹配单 → 通知并深链详情 | 6 | `matching_post_pushes_notification_with_deep_link` |
| O-5.2 | 不匹配单 → 完全无通知 | 6 | `non_matching_post_is_silent` |
| O-5.3 | 超日上限 → 合并一条汇总 | 6 | `daily_cap_merges_into_one_digest` |
| O-5.4 | 退订后不推；定向帖不进订阅 | 6 | `unsubscribed_user_receives_nothing`、`invited_post_never_triggers_subscription` |
| O-6.1 | 分类筛选后每人的擅长分类包含该分类 | 8 | `category_filter_only_returns_takers_with_that_category` |
| O-6.2 | 接单已满显示「暂不可邀」且后端拒绝 | 8 | `full_capacity_taker_is_not_invitable`、`backend_rejects_invite_even_if_frontend_allows` |
| O-6.3 | 榜上发起的邀请与收件箱一致 | 8 | `board_invite_lands_in_invitee_inbox` |
| O-6.4 | 榜单 DTO 不含身份字段 | 8 | `taker_rows_never_expose_identity` |
| O-7.1 | 超配额拒绝并提示剩余额度 | 9 | `invite_over_daily_quota_is_rejected_with_remaining` |
| O-7.2 | 幂等键不重复冻结、不重复通知 | 9 | `idempotency_key_does_not_double_freeze_or_notify` |
| O-7.3 | 拒绝 + 屏蔽后不可再邀、不再通知 | 9 | `rejecting_with_block_prevents_future_invites_and_notifications` |
| O-7.4 | 过期未回应自动解冻并通知，无冻结残留 | 9 | `expired_invite_unfreezes_and_notifies_publisher`、`recon_stays_balanced_after_reject_and_expiry` |
| O-8.1 | 正常凭证比对一致 | 11 | `intact_delivery_verifies_consistent` |
| O-8.2 | 改 `note` 一个字符后失配并给出结论 | 11 | `changing_one_character_in_note_breaks_the_digest` |
| O-8.3 | 非当事人访问摘要被拒 | 11 | `non_participant_cannot_read_delivery` |
| O-8.4 | 历史无摘要展示「无摘要」且不报错 | 11 | `legacy_delivery_without_digest_reports_no_digest` |
| O-9.1 | 路由清单与文档差集为空 | 13 | `python scripts/docs/route_audit.py` 退出码 0 |
| O-9.2 | 随机抽 10 个接口按文档可调通 | 13 | 手工 |
| O-9.3 | 文档不再与实现矛盾 | 13 | 人工复核 + 审计脚本 |

**三类判据同时满足：** 每条功能判据都有断言；O-1.1/O-3.2/O-5.3/O-8.2 同时是「失败态可演示」；O-1、O-5、O-7 的断言全部通过直接调用调度器/服务完成，不点任何按钮。

---

## 九、Verification

```bash
# 0) 基线
cd campus-bounty-user-backend && ./mvnw.cmd -q test

# 1) 单 Task 迭代
./mvnw.cmd -q test -Dtest=JuryLadderTest
./mvnw.cmd -q test -Dtest=HallPagingTest,SearchDatabaseTest,SubscriptionNotifyTest
./mvnw.cmd -q test -Dtest=TakerBoardEntryTest,InviteStateTest,DeliveryDigestVerifyTest
./mvnw.cmd -q test                       # 全量回归（含 S4/S5/S6）

# 2) 迁移在真库执行，每个脚本跑两次验幂等
mysql --host=mysql5.sqlpub.com --port=3310 -u campus_user -p campus_bounty \
  < campus-bounty-user-backend/src/main/resources/db/migrations/2026-11-29-s7-jury-ladder.sql
# 其余两份同理；再各跑一次确认无副作用

# 3) 用 MySQL 启动后端，验 ddl-auto=validate
# Expected: 无 SchemaManagementException，正常监听 8080

# 4) 前端构建
cd frontend && npm run build
cd admin-frontend && npm run build

# 5) 文档同源
python scripts/docs/route_audit.py           # 差集必须为 0

# 6) 资金守恒
./mvnw.cmd -q test -Dtest=ReconServiceTest
```

**端到端手工链（Task 14 Step 4 必跑）：**

0 票案件 → 24h 首轮 5 条邀请 → 36h 次轮 10 条且不重叠 → 48h 升 L3 双方收到原因 → 2:1 案件不定案继续投票 → 大厅 30 条五档逐页翻到底、翻页途中接一单不重不漏、新发布帖不插入后续页 → 改一个发布者履约档位后继续翻页，返回「排序已更新」并回第一页 → 搜索标题关键词命中、翻页稳定、空关键词不返回全量 → 订阅「跑腿+快递」收到推送、不匹配单静默、超限合并、退订停止 → 达人榜按分类筛选、满员显示「暂不可邀」、榜上发起邀请进入收件箱 → 被邀请人拒绝并屏蔽、发布者不再能邀 → 未回应邀请到期自动解冻、发布者取消待回应邀请只解冻一次且对账 `BALANCED` → 管理员打开订单/争议详情校验凭证一致 → 手工改 `t_delivery.note` 一个字符后校验失配 → 私信连切 5 人只 1 次会话接口、1 次 WS、`<main>` 不重建 → 路由审计差集 0。

---

## 十、风险与未决

| 风险 | 处理 |
|---|---|
| 分页 JPQL 的 `CASE` 排序在 H2 与 MySQL 生成计划不同 | 所有分页/候选查询都写 H2 集成测试；生产再用 MySQL 启一次验证；不做原生派生表 |
| keyset 游标被篡改、与 sort/筛选混用 | Base64Url + sort/fingerprint 校验；非法游标直接 40000，不静默重置 |
| 翻页途中履约档位真实变化 | cursor 携带 `tierEpoch`；变化时返回「排序已更新，请重新翻页」，前端回第一页；不承诺静默不重不漏 |
| 旧 `GET /api/trade/posts` 仍全量，首页未迁移 | 本迭代只让大厅走 `/api/trade/hall`；旧接口保留给首页/测试/管理脚本，首页迁移列为后续项并在文档留痕 |
| 搜索 `LIKE '%kw%'` 扫描行数大 | 本迭代只保证「应用内存有界」：硬性 `size` 上限 + keyset；不承诺 DB 扫描行数，D-7 明确不做分词；文档写清 |
| 订阅匹配在发布事务内执行，可能拖慢发布 | 一次批量取匹配订阅；不逐订阅查询；整个匹配 `try/catch` 不影响发布成功 |
| 陪审候选查询复杂、可能拖慢调度 | 一次批量查询 + `limit`；`t_jury_invite` 两个索引；调度逐案短事务 |
| 陪审邀请通知疲劳（15 条/案 × 多案） | `maxActiveInvites` 限制在持数量；文案明确「可忽略、不保证席位」；是否再加每日邀请上限列为待观察项 |
| 邀请状态与订单状态漂移 | 状态变更只在单一事务内、先锁订单再锁帖子；每个转换写「幂等」测试；迁移回填后以 `trade_post.invite_status` 为准 |
| 过期解冻遗漏导致资金残留 | Task 9 强制 `ReconService` 断言 `BALANCED`；调度器单条异常不中断整轮 |
| 私信软导航误伤其他页面 | handler 只在 `messages` 注册；watcher 仅在 route 相同时走软路径；回归全部路由 |
| 前端无自动化测试，O-2/O-3 断言只能手工 | DEV 埋点 `window.__chatDebug` + 浏览器网络面板；验收记录写清操作步骤与期望数值 |
| `/ws/notify` 代理遗漏导致订阅推送在开发/生产失效 | Task 6 增加 vite/nginx 配置断言；手工开两个窗口验证红点 |
| 48h 窗口使案件周期变长 | 案件页展示预计结案时间与阶段；升级通知写明原因 |
| 凭证摘要分隔符含 `|` 的理论歧义 | 不改算法（兼容历史），文档写明覆盖字段与边界；校验只做「当前值 vs 存储摘要」 |
| 文档再次掉队 | Task 13 的审计脚本作为验收判据，而不是口头要求 |
| 演示数据重复播种 | `DemoDataSeeder` 全部按幂等键/存在性判断，重复执行不产生重复行 |

---

## 附录 A · 现状证据索引（S7 核对版）

| 结论 | 证据位置 |
|---|---|
| 投票窗口 24h、单边 3 票定案、票不足即升级 | `dispute/JuryService.java` 常量区、`sweepExpired()` |
| 自愿投票、无中间提醒 | `JuryService.openVoting()`；`DisputeScheduler.sweep()` 仅到期调用 `sweepExpired` |
| 大厅无分页且直接返回实体 | `trade/TradeController.java:75-82`；`TradePostRepository.searchRanked` |
| 搜索全量载入内存且交易帖只匹配标题 | `search/SearchService.java:19-27` |
| 达人榜无分类筛选、无余量 | `credit/TakerBoardService.java:31-55`；`dto/TakerRowView.java` |
| 邀请无配额、无状态 | `POST /api/trade/invites`；`TradePostService.publishInvite`；`2026-11-28-bounty-invite.sql` |
| 凭证摘要无校验入口 | `trade/DeliveryService.java:110-121`；`DeliveryView` 已含 digest |
| 私信切人整页重建 | `frontend/App.vue:196-199,301-305`；`communication.js:528-871` |
| 接口文档缺 4 个模块 | `docs/用户端后端接口文档.md` 全文检索 `credit/jury/invites/takers` 为 0 |
| 通知 WS 未代理 | `frontend/core.js:217`；`frontend/vite.config.js:22-26`；`frontend/nginx.conf:15-30` |
| 取消订单可解冻 | `trade/TradeOrderService.cancel:319-363`；`WalletService.unfreeze` |