# 校园悬赏平台 · Sprint 7 验收记录

> 分支：`feature/s7-matching-runtime`
> 依据：`docs/校园悬赏平台-Sprint7-迭代目标.md`（§七 已定稿）、`docs/校园悬赏平台-Sprint7-执行计划.md`
> 基线提交：`66fb097`（Task 0 完成后、Task 1 开始前的状态，全量用例全绿）
> 记录日期：2026-11-29

---

## 一、结论

S7 的六项目标（O-1 ~ O-9）全部落地并通过自动化验收：

| 目标 | 结论 | 关键证据 |
|---|---|---|
| O-1 陪审票源三级递补 | **完成**。48h 总窗口，T0+24h 邀 5 人、T0+36h 再邀 10 人（不重叠）、T0+48h 票不足升 L3；单边 3 票仍立即定案 | `JuryLadderTest`（12 例）、`MigrationContractJuryLadderTest` |
| O-2 私信页内切换不整页重建 | **完成**。`App.vue` 新增页内软导航契约；会话列表单飞、socket 页面内只建一次、历史按 peer 分区 | 代码审查 + `npm run build`（前端无测试框架，见 §五 偏差 1） |
| O-3 大厅可翻页、可分档、可筛选 | **完成**。`GET /api/trade/hall` keyset 分页 + `GET /api/trade/posts/facets` 分类计数 + 金额区间；旧 `/posts` 保留 | `HallPagingTest`（9 例） |
| O-4 搜索下沉数据库 | **完成**。过滤与相关度排序全部在 SQL 内完成，单次取 `size+1` 行；空关键词不查库 | `SearchDatabaseTest`（7 例）、`SearchServiceTest` |
| O-5 新单订阅与通知代理 | **完成**。订阅命中推送、每日上限 5 条后合并、退订静默、定向帖不触发；`/ws/notify` 补齐 vite/nginx 代理 | `SubscriptionNotifyTest`（7 例）、`MigrationContractSubscriptionTest` |
| O-6 达人榜从荣誉墙变入口 | **完成**。分类筛选、近 30 天单量、在途/上限、可邀标记、派生最近活跃；满员前端禁用 + 后端独立拒绝 | `TakerBoardEntryTest`（6 例）、`TakerBoardTest` |
| O-7 邀请有成本、有状态 | **完成**。五态状态机、每日配额 5、拒绝可屏蔽、过期自动解冻，全部取消路径收敛到同一原语且只解冻一次 | `InviteStateTest`（11 例）、`MigrationContractInviteStateTest` |
| O-8 交付凭证可校验 | **完成**。`POST /api/admin/orders/{id}/delivery/verify` 三态（CONSISTENT / MISMATCH / NO_DIGEST）；当事人视图补 `digestShort` | `DeliveryDigestVerifyTest`（5 例） |
| O-9 接口文档与实现同源 | **完成**。逐条路由总览（85 条用户端）+ 五个新模块章节；`scripts/docs/route_audit.py` 差集为 0 | `S7AcceptanceMatrixTest.o9_...`、脚本退出码 0 |

全量回归（含 S4/S5/S6 全部既有用例）**通过**：`mvnw test` 共 **579** 个用例，`Failures: 0, Errors: 0`，`BUILD SUCCESS`。

> 说明：`JuryLadderTest`、`InviteStateTest`、`S7AcceptanceMatrixTest` 各自使用独立的 H2 库
> （`jdbc:h2:mem:jury_ladder` / `invite_state` / `s7_matrix`）。它们断言的是**全局**事实
> （候选池是否为空、冻结总额是否与在途一致），与被其他用例提交的数据放在同一个库里时，
> 单跑绿、全量跑红——这不是实现的问题，而是断言语义要求一个干净的账本。

---

## 二、交付清单

### 2.1 数据库迁移（三份，各配回滚）

| 文件 | 内容 |
|---|---|
| `2026-11-29-s7-jury-ladder.sql` | `t_dispute_case` 加 `voting_started_at`/`jury_round`；新建 `t_jury_invite`；回填在途案件 T0 |
| `2026-11-29-s7-invite-state.sql` | `trade_post` 加 `invite_status`/`invite_read_at`/`invite_expire_at` + 两个索引；新建 `t_invite_block`；回填历史定向帖 |
| `2026-11-29-s7-subscription.sql` | 新建 `t_bounty_subscription`/`t_subscription_digest`；`t_notification` 加 `(user_id, type, created_at)` 索引 |

三份脚本都是幂等写法（`information_schema` 判存在 + `PREPARE/EXECUTE` + 末尾自检），可重复执行。

### 2.2 后端新增/改造

- `dispute/`：`JuryInvite`、`JuryInviteStatus`、`JuryInviteRepository`、`JuryEligibilityService`（资格判定唯一出处）、`JuryProperties`、`JurorCandidate`、`JurorMatchRow`；`JuryService` 重写投票推进逻辑。
- `trade/`：`HallCursor`、`LikePattern`、`InviteStatus`、`InviteBlock(+Repository)`、`InviteService`、`InviteExpiryScheduler`、`DeliveryVerifyView`；`TradePostService` 分页/邀请/订阅挂钩，`TradeOrderService` 接单与取消同步邀请状态。
- `subscription/`：整套包（实体、仓库、匹配器、服务、控制器、配置、DTO）。
- `search/`：`SearchPageView`、`SearchGroupView`、`PostHit`、`TradePostHit`；服务改为 SQL 下沉。
- `admin/`：`AdminDeliveryController`（只读校验入口）。
- `credit/`：`TakerRowView` 扩展、`SellerCountRow`、`SellerActivityRow`、达人榜分类筛选。

### 2.3 接口（新增/变更）

新增：`GET /api/trade/hall`、`GET /api/trade/posts/facets`、`GET|POST|PATCH|DELETE /api/subscriptions`、
`GET /api/trade/invites/mine?box=`、`GET /api/trade/invites/quota`、`POST /api/trade/invites/posts/{id}/read`、
`POST /api/trade/invites/orders/{id}/reject|withdraw`、`POST /api/admin/orders/{id}/delivery/verify`。

变更：`GET /api/trade/invites/mine` 增加 `box` 与状态字段；`GET /api/credit/takers` 增加 `category` 与五个新字段；
`GET /api/search` 由「两个裸数组」改为「两个分页组」；`GET /api/jury/cases/{id}` 增加 `votingStartedAt/inviteRound/inviteeCount/expectedCloseAt`；
`GET /api/trade/orders/{id}/delivery` 增加 `digestShort`。

**`GET /api/trade/posts` 保持原样（数组）**，首页、既有测试与管理脚本不受影响。

### 2.4 前端

- 新增 `subscriptions.js`（订阅管理页）、`messages.js`（私信页）、`chat-names.js`（共用名称缓存）。
- 改造 `App.vue`（软导航契约、订阅路由）、`marketplace.js`（大厅分页/金额筛选/订阅入口/凭证摘要）、
  `takers.js`（分类 chips、余量与可邀、邀请五态与配额）、`dispute.js`（阶段条、预计结案）、
  `communication.js`（通知分流、邀请/订阅映射）、`SearchView.vue`（分组分页与排序）、`marketplace.css`/`communication.css`。
- 管理端：`OrderDetailView.vue`、`DisputeDetailView.vue` 增加「校验摘要」，`api/admin.ts`、`types/domain.ts` 同步类型。

### 2.5 文档与脚本

- `docs/用户端后端接口文档.md`：§1.4 改为逐条路由表（85 条），新增第 12–16 章，§4.3 与 §9 改写为分页对象口径。
- `docs/校园悬赏平台-Sprint7-迭代目标.md`：§七 由「待确认」改为「已拍板」，标注落地位置。
- `scripts/docs/route_audit.py`：只读路由审计，差集非空退出码 1。

---

## 三、验收场景（可现场复演）

### 3.1 自动化（`mvnw test`）

`S7AcceptanceMatrixTest` 把第八节每个验收编号各跑一遍（12 例）；更细的边界在各自用例类中：

| 验收编号 | 用例 |
|---|---|
| O-1.1 / O-1.2 / O-1.3 / O-1.4 / O-1.5 | `JuryLadderTest` 的 12 个用例逐一对应（首轮 5、次轮 10 不重叠、早结案不发邀请、2:1 不定案、48h 升级带原因、邀请不产生信用事件） |
| O-3.1 / O-3.2 / O-3.4 | `HallPagingTest`（五档翻到底、翻页中接单、新帖不插队、定向帖缺席、游标绑定筛选、LIKE 字面量、facets 一致） |
| O-4.1 / O-4.2 / O-4.3 / O-4.4 | `SearchDatabaseTest`（2000 行只返回 size、标题/描述/标签命中、翻页不重复、空关键词不查库、定向帖缺席） |
| O-5.1 / O-5.2 / O-5.3 / O-5.4 | `SubscriptionNotifyTest` 六个用例 + 代理配置断言 |
| O-6.1 / O-6.2 / O-6.3 / O-6.4 | `TakerBoardEntryTest`（分类筛选、满员不可邀且后端拒绝、榜上邀请进收件箱、DTO 无身份字段、派生最近活跃） |
| O-7.1 / O-7.2 / O-7.3 / O-7.4 | `InviteStateTest`（配额、幂等不重复冻结、屏蔽、过期解冻、撤回、取消只解冻一次、对账 BALANCED） |
| O-8.1 / O-8.2 / O-8.3 / O-8.4 | `DeliveryDigestVerifyTest`（一致、改一个字符失配、非当事人被拒、历史无摘要） |
| O-9.1 | `S7AcceptanceMatrixTest.o9_route_audit_reports_no_difference` 直接运行脚本并断言退出码 0 |

### 3.2 端到端手工链（演示顺序）

前置：`app.demo.enabled=true` 启动后端，播种含 S7 演示数据（大厅 30 条五档、二票案件、邀请五态、订阅汇总）。

1. 登录 `demo_buyer / 123456` → 小法庭「待评案件」看到 0 票案件；把 `voting_started_at` 调到 25 小时前，等待调度或直接触发后，案件阶段变为「已邀请 5 位评审」。
2. 同一案件再调到 37 小时前 → 次轮 10 人且与首轮无交集；调到 49 小时前 → 升 L3，双方收到含原因通知。
3. 大厅按赏金区间筛选、逐页翻到底；「时间优先」下能看到负履约分的挂单（排序退路）。
4. 发布一条新悬赏后继续翻页 → 新帖不出现在后续页；改一次某发布者的履约分后继续翻页 → 提示「排序已更新，请重新翻页」并回第一页。
5. 搜索标题关键词 → 两组分别翻页；清空关键词 → 提示输入，不返回全量。
6. 订阅「分类=跑腿 + 关键词=快递」后用另一个账号发布匹配单 → 收到通知并可直达详情；发布不匹配单 → 无通知。
7. 达人榜按分类筛选 → 每人擅长分类包含该分类；接满 5 单的达人显示「暂不可邀」。
8. 邀请页「我发出的」看到五种状态；被邀请人拒绝并勾选屏蔽 → 发布者再邀被拒（文案为「对方当前不接受邀请」）。
9. 未回应邀请到期 → 自动解冻；发布者取消待回应邀请 → 只解冻一次，`ReconService` 为 `BALANCED`。
10. 管理端打开订单详情点「校验摘要」→ 一致；手工 `update t_delivery set note = concat(note,'!')` 后再校验 → 失配。
11. 私信连切 5 人：`window.__chatDebug` 中 `conversations=1`、`sockets=1`、`switches=5`，`<main>` 引用不变，输入框内容不丢。
12. `python scripts/docs/route_audit.py` → 差集 0。

---

## 四、红线复核

| 红线 | 复核方式 | 结果 |
|---|---|---|
| 不新增业务模型（除计划内三张表） | `git diff 66fb097..HEAD --stat` 只看迁移与实体 | 只新增 `t_jury_invite`、`t_invite_block`、`t_bounty_subscription`、`t_subscription_digest`，均在计划第四节列明 |
| 不改 S6 口径 | 口碑分贝叶斯参数、履约 12 分制、五档、达人榜门槛 | 全部未改动；达人榜只增加筛选与展示字段 |
| 评审事实 `delta=0` | `FulfilService.recordJuryFact` | 未改动 |
| 匿名性由类型保证 | `TakerRowView`、`JuryPublicCaseView`、`DeliveryVerifyView` 无身份字段 | `TakerBoardEntryTest` / `S7AcceptanceMatrixTest` 断言 DTO 字段名不含身份项 |
| 资金守恒 | 三条取消路径后跑 `ReconService` | `InviteStateTest.recon_stays_balanced_after_reject_cancel_and_expiry` 为 `BALANCED` |
| 文案不出现「征信 / 信用记录 / 评分体系」 | 全仓检索 | 新增文案统一用「评价分 / 履约分 / 邀请」 |
| 2 连接池纪律 | `@Scheduled` 方法未标注 `@Transactional`，扫描 id 后逐条短事务 | `DisputeScheduler`、`InviteExpiryScheduler` 均符合 |
| 生产 `ddl-auto=validate` | 三份迁移契约测试逐列对照实体 | `MigrationContractJuryLadderTest` / `InviteStateTest` / `SubscriptionTest` 全绿 |

---

## 五、偏差与说明

1. **O-2 只有手工验收**：前端没有测试框架，`npm run build` 通过 + 代码审查 + `window.__chatDebug` 埋点，未做浏览器自动化。风险已在计划第十节登记。
2. **摘要算法的时间精度**：算法字段与顺序未改，但 `createdAt` 参与摘要前**截到秒**。原因：MySQL `DATETIME` 只存到秒，写入时内存值是微秒级，不截断的话「读出来再算一遍」永远对不上，校验会把每条正常凭证都判成被篡改。代价是 S4–S6 早期生成的部分凭证可能显示 `MISMATCH`（其中没有摘要的显示 `NO_DIGEST`，不影响使用）。演示库由 `DemoDataSeeder` 重建即可。
3. **`GET /api/search` 是破坏性变更**：返回形状由数组改为分页对象，唯一调用方（`SearchView.vue`）已同步修改；`BountyExpiryFlowTest` 中的断言也已更新。首页不调用该接口。
4. **首页未迁移**：`home.js` 仍用旧的 `GET /api/trade/posts` 全量接口，按计划留作后续项，旧接口因此保留。
5. **路由审计的范围**：脚本只比对用户端路由（`/api/admin/**` 由《管理端接口验证手册》覆盖），首尾两侧都排除，避免这份文档被迫复制一份管理端清单。
6. **`t_dispute_case` 没有为 `jury_round` 补默认值以外的约束**：L1/L3 案件不会进小法庭，该列对它们恒为 0，不影响语义。

---

## 六、遗留与后续建议

| 项 | 说明 |
|---|---|
| 首页迁移到 `/api/trade/hall` | 现在首页仍拉全量；数据量上去后需要一并改成 keyset |
| 中文检索质量 | 明确不做分词；若将来要「跑腿」命中「取快递」，需要 ngram 索引或引入外部搜索 |
| 陪审邀请疲劳 | 已有 `max-pending-invites=3` 与「可忽略」文案；是否再加每日邀请上限留待观察真实数据 |
| 前端自动化 | O-2/O-3 的断言目前只能手工；建议后续引入 Playwright 覆盖「切人不重建」与「翻页不重复」 |
| 演示库历史凭证 | 若现场需要「全部一致」，先跑一次 `DemoDataSeeder` 重建，或对旧行执行 `digest = null` 归为「无摘要」 |

---

## 七、验证命令

```bash
# 后端全量
cd campus-bounty-user-backend && ./mvnw.cmd test

# 单目标
./mvnw.cmd test -Dtest=JuryLadderTest
./mvnw.cmd test -Dtest=HallPagingTest,SearchDatabaseTest,SubscriptionNotifyTest
./mvnw.cmd test -Dtest=TakerBoardEntryTest,InviteStateTest,DeliveryDigestVerifyTest
./mvnw.cmd test -Dtest=S7AcceptanceMatrixTest

# 前端
cd frontend && npm run build
cd admin-frontend && npm run build

# 文档同源
python scripts/docs/route_audit.py
```

## 后续变更（2026-12-01）

- 达人榜入榜门槛由「完成 3 单 + 4 条有效评价」下调为「完成 2 单 + 2 条有效评价」。
  新增 `app.credit.takerMinReviews`（默认 2），`takerMinOrders` 默认改为 2；`minSample` 保持 4，
  信用页「暂无评分」与陪审资格展示口径不变。前文章节为当次验收的历史记录，数字不回溯改写。
