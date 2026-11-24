# 校园悬赏平台 · Sprint 4 验收记录（信任与治理）

> 迭代周期：第 12–15 周｜分支：`feature/s4-trust-governance`｜验收日期：2026-11-23
> 计划文档：`校园悬赏平台-Sprint4-信任与治理迭代计划.md`

## 一、一句话结论

S4 把「钱、证据、判责」三件事从"看起来有"做成"能核对"：**资金有单据、交付有凭证、争议有程序**。
后端 214 个用例中 213 个通过，唯一失败的是 `ConfigurationSecurityTest`（明文密钥外置，本项目已明确划为独立项，不在本迭代范围）；管理端与用户端均通过生产构建。

## 二、交付清单

| 任务ID   | 内容                          | 状态  | 落点（关键文件）                                                                   |
| ------ | --------------------------- | --- | --------------------------------------------------------------------------- |
| S4-01  | 支付单 + 模拟网关回调 + 限额 + 幂等      | 完成  | `wallet/PaymentOrder.java`、`PaymentService.java`、`WalletController.java`     |
| S4-02  | 流水双分录改造 + 钱包适配             | 完成  | `wallet/WalletAccount.java`、`WalletLog.java`、`WalletService#settleSplit`     |
| S4-03  | 日终对账 + 差异告警 + 管理端接口         | 完成  | `wallet/ReconService.java`、`ReconScheduler.java`、`ReconController.java`      |
| S4-04  | 交付凭证 + 核销码 + 前端表单           | 完成  | `trade/Delivery.java`、`DeliveryService.java`、`marketplace.js#deliverDialog`  |
| S4-05  | 超时自动确认 + 到期提醒              | 完成  | `trade/AutoConfirmScheduler.java`、`TradeOrderService#autoConfirm`            |
| S4-06  | 裁决单 maker-checker          | 完成  | `dispute/Verdict.java`、`VerdictService.java`                                 |
| S4-07  | 争议案件 + 限时举证（只增不删）           | 完成  | `dispute/DisputeCase.java`、`CaseEvidence.java`、`DisputeCaseService.java`     |
| S4-08  | 小法庭抽取 / 盲投 / 计票 / 流判        | 完成  | `dispute/JuryService.java`、`DisputeScheduler.java`                           |
| S4-09  | 陪审员入池与表现统计                  | 完成  | `dispute/JurorStat.java`、`JurorStatRepository#drawJurors`                    |
| S4-10  | 小法庭前端（陪审任务页 + 脱敏案件页）       | 完成  | `frontend/dispute.js`、`App.vue`（`#/case`、`#/jury`）                          |
| S4-11  | ~~部分结算~~ → 移入 S5            | 移交  | 见 S5 计划 PB-46                                                               |
| S4-12  | ~~售后追索窗口~~ → 移入 S5          | 移交  | 见 S5 计划 PB-47                                                               |
| S4-13  | ~~取消违约金~~ → 移入 S5           | 移交  | 见 S5 计划 PB-45                                                               |
| S4-14  | 复核流程 + 被推翻率看板               | 完成  | `VerdictService#review/reject/stats`、`disputes/DisputeDetailView.vue`        |
| S4-15  | 否决权 + 关联预警                  | 完成  | `DisputeCaseService#challenge/relations`、`dto/RelationWarning.java`          |
| S4-16  | 管理端仲裁页重构                    | 完成  | `views/disputes/*`；旧申诉页改为只读历史入口并加并存说明                                          |
| S4-17  | 数据迁移 + 新旧库回归                | 完成  | `2026-11-22-s4-trust-governance.sql`、`2026-11-23-s4-integrity-check.sql`     |
| S4-18  | 用户端订单页 / 钱包页适配              | 完成  | `marketplace.js#orderDetail`、`student.js#renderWallet`、`core.js` 精度白名单      |
| S4-19  | 测试补齐（对账 / 并发 / 幂等 / 全流程）   | 完成  | `ConcurrencyGuardTest`、`PaymentServiceTest`、`JuryCourtTest`、`GovernanceTest` |
| S4-20  | 演示数据 + 答辩脚本 + 文档同步          | 完成  | `demo/DemoDataSeeder.java`、`DemoDataSeederTest`、本文档                        |

## 三、验收场景对照

| 编号       | 场景     | 验证方式                                                          | 结果  |
| -------- | ------ | ------------------------------------------------------------- | --- |
| AC-S4-01 | 充值幂等   | `PaymentServiceTest.repeated_callback_credits_balance_only_once` + `ConcurrencyGuardTest.concurrent_callbacks...` | 通过  |
| AC-S4-02 | 双分录自洽  | `WalletDomainTest`（按账户汇总断言）、`ReconServiceTest`                | 通过  |
| AC-S4-03 | 对账发现篡改 | `ReconServiceTest`：手改余额后 `user_mismatch_count ≥ 1`              | 通过  |
| AC-S4-04 | 无凭证不可交付 | `DeliverOrderTest`：缺凭证被拒、带凭证生成 `t_delivery`                   | 通过  |
| AC-S4-05 | 核销码闭环  | `DeliverOrderTest`：正确码完成、错误码/过期码拒绝、失败计数                     | 通过  |
| AC-S4-06 | 超时自动确认 | `AutoConfirmTest`：`CONFIRMING` 被自动结算、`DISPUTED` 不动              | 通过  |
| AC-S4-07 | 小法庭计票  | `JuryCourtTest.jury_votes_buyer_and_generates_full_refund_verdict` | 通过  |
| AC-S4-08 | 盲投不可见  | `JuryCourtTest.vote_counts_are_hidden_while_voting`（DTO 不含票数）    | 通过  |
| AC-S4-09 | 裁决执行分离 | `DisputeFlowTest.same_admin_cannot_review_own_verdict`         | 通过  |
| AC-S4-10 | 金额守恒   | `DisputeFlowTest.split_verdict_conserves_funds`、`verdict_amount_must_equal_order_amount` | 通过  |
| AC-S4-11 | 售后窗口   | S4 显式拒绝：`DisputeFlowTest.after_sale_is_not_open_yet` 断言"尚未开放" | 移交 S5 |
| AC-S4-12 | 陪审员回避  | `JuryCourtTest.counterparty_of_party_is_excluded_from_pool`     | 通过  |

> AC-S4-11 的"售后第 6 天可申诉、第 8 天被拒"整体随 PB-47 移入 S5，S4 用一条负向用例把边界钉死，避免误以为已经支持。

## 四、测试结果

```
Tests run: 214, Failures: 1, Errors: 0, Skipped: 0
唯一失败：com.campus.bounty.config.ConfigurationSecurityTest
```

| 层    | 用例类                                                                                       | 数量 | 说明                        |
| ---- | ----------------------------------------------------------------------------------------- | -- | ------------------------- |
| 单元   | `WalletDomainTest`(7) `WalletRechargeTest`(4) `PaymentServiceTest`(7) `ReconServiceTest`(4) | 22 | 双分录、支付单、对账                |
| 领域流程 | `DeliverOrderTest`(13) `AutoConfirmTest`(6)                                                | 19 | 凭证、核销码、超时放款               |
| 争议治理 | `DisputeFlowTest`(10) `JuryCourtTest`(8) `GovernanceTest`(5)                               | 23 | 案件、小法庭、复核、否决权、关联预警        |
| 并发   | `ConcurrencyGuardTest`(3)                                                                 | 3  | 并发回调 / 并发确认 / 并发投票         |
| 演示数据 | `DemoDataSeederTest`(1)                                                                   | 1  | 播种后对账必须 BALANCED、且幂等      |
| 既有回归 | 其余 27 个类                                                                                  | 146 | 全部通过                      |

前端：
- `admin-frontend` → `npm run build` ✓（`DisputeListView` / `DisputeDetailView` 正常产出）
- `frontend` → `npm run build` ✓（`dispute.js` 独立分块 7.02 kB）

### 并发用例的隔离方式（踩过的坑）

`ConcurrencyGuardTest` / `DemoDataSeederTest` 不能用 `@Transactional`（事务未提交，另一个线程读不到数据，锁等于没测）。数据因此真实落库，最初用 `@DirtiesContext` 重建上下文清理，结果**把别人的库表删了**：

- H2 的 `DB_CLOSE_DELAY=-1` 让内存库跨上下文存活；
- `ddl-auto: create-drop` 在**任意一个**上下文关闭时会 drop 整库的表；
- 于是"清理自己"变成了"拆掉别人的地基"，后续 107 个用例报 `Table "t_user" not found`。

改为**这两个类各占一个独立内存库**（`campus_bounty_race` / `campus_bounty_demo`），关闭时只 drop 自己那一个，互不影响。

## 五、脚本清单

按顺序执行，全部可重复执行（幂等）：

| 顺序 | 脚本                                                       | 作用                                     | 是否已执行 |
| -- | -------------------------------------------------------- | -------------------------------------- | ----- |
| 1  | `db/migrations/2026-11-22-s4-trust-governance.sql`        | 8 张新表 + 4 张表改列 + 申诉数据搬运                 | 已执行   |
| 2  | `db/migrations/2026-11-22-s4-recon-baseline.sql`          | 迁移前遗留在途冻结的期初分录（否则对账永远 PARTIAL）          | 已执行   |
| 3  | `db/migrations/2026-11-22-s5-liability.sql`               | 判责规则表（S5 预置，S4 不读）                      | 已执行   |
| 4  | `2026-11-23-s4-integrity-check.sql`                       | **只读**完整性校验，9 组 18 条检查 + 一张汇总表          | 随时可跑  |
| 5  | `2026-11-23-s4-demo-cleanup.sql`                          | 清理 `demo_*` 演示数据（答辩后执行）                 | 按需    |

完整性校验脚本的输出里，`overall = ALL PASS` 即表示：逐户余额与分录一致、冻结合计 = 在途订单 = FROZEN 分录、裁决单金额守恒、旧申诉全部搬运、无负余额。答辩时可直接投屏最后那张汇总表。

## 六、演示数据与答辩脚本

### 6.1 播种

```bash
# 默认关闭，只有显式加参数才执行；重复启动自动跳过
java -jar campus-bounty-backend.jar --app.demo.enabled=true
```

| 账号            | 密码    | 用途                                  |
| ------------- | ----- | ----------------------------------- |
| `demo_buyer`  | 123456 | 余额 ¥420 可用 / ¥80 冻结，发布 2 条悬赏        |
| `demo_seller` | 123456 | 已接 1 单（进行中），演示提交交付凭证                |
| `demo_juror1..6` | 123456 | 各有 3 笔已完成订单，满足陪审员入池条件              |
| `demo_escort` | 123456 | 陪跑账号，专门给陪审员造已完成订单，演示主线不出现           |

播种后资金状态：**冻结 ¥80 = 在途订单 ¥80**（60 待接单 + 20 进行中），`DemoDataSeederTest` 会同时断言日终对账为 `BALANCED`。

### 6.2 六分钟演示脚本（修订版）

| 时间    | 步骤         | 操作要点                                                                                       | 想说明的事         |
| ----- | ---------- | ------------------------------------------------------------------------------------------ | ------------- |
| 0:00  | 钱是能核对的     | `demo_buyer` 登录 → 钱包 → 输入 100 → **创建支付单**（余额不变）→ 模拟支付成功 → **再投递一次回调**（余额仍只加一次）→ 管理端「资金监管」看差额 0.00 | 充值有单据、回调幂等    |
| 1:30  | 事是能证明的     | `demo_seller` 登录 → 进行中订单 → 提交交付凭证（截图 + 说明）→ 选择线下交付 → 看到 6 位核销码                        | 交付留痕、当面验收     |
| 2:00  | 验收与到账      | `demo_buyer` 登录 → 同一订单 → 输入核销码 → 订单完成 → 看钱包两条流水（冻结 −20 / 卖家 +20）                                  | 钱随凭证走，不随人走    |
| 2:30  | 争议成立       | `demo_buyer` 对订单发起争议（质量不符）→ 双方各提交一次证据 → 案件进入 L2 小法庭                                                       | 分级漏斗，先程序后权威   |
| 3:00  | 随机·脱敏·盲投   | 依次用 `demo_juror1/2/3` 登录 → 「陪审任务」→ 案件页只有"买家 A / 卖家 B"，无昵称无 ID；投完票页面上看不到任何票数                                | 与"管理员点一下"的本质差别 |
| 4:00  | 计票与裁决单     | 第 3 票落定 → 案件转 `VERDICT` → 管理端「争议案件」看到系统自动生成的裁决单，金额不可改                                                        | 程序出结论，人不能改数   |
| 4:40  | 权力分离       | 管理员 A 复核通过 → 管理员 B 执行 → 两条资金腿（退款 / 放款）→ 回资金监管仍差额 0.00                                                       | maker-checker |
| 5:30  | 收尾         | 打开「资金监管」+ 案件时间线 + 被推翻率看板 → 一句话收束：**随机、脱敏、盲投、可复核**                                              | 制度而非人情        |

> 演示前务必跑一次 `2026-11-23-s4-integrity-check.sql`，`overall = ALL PASS` 再上台。
> 演示后跑 `2026-11-23-s4-demo-cleanup.sql` 清场，再看一次校验脚本确认仍 ALL PASS。

## 七、已知限制与移交

| 项                                       | 现状                                        | 去向                    |
| --------------------------------------- | ----------------------------------------- | --------------------- |
| 判责比例（70/30 等）                           | 只有"全退 / 全付"二元通道                           | S5 PB-46              |
| 售后追索窗口                                  | `AFTER_SALE` 状态与窗口未开放，用例断言"尚未开放"          | S5 PB-47              |
| 取消违约金                                   | 未实现                                       | S5 PB-45              |
| 陪审员入池门槛                                 | 暂用"已完成订单 ≥ 3 笔"，`credit_score` 不参与筛选       | S6 切 `credit_score ≥ 4.0` |
| 学生身份认证（`verify_status`）                 | 字段已建，全部为 `NONE`，暂不参与任何判定                   | S6 PB-55              |
| 被推翻率看板                                  | 后端 `VerdictService#stats` 已就绪，管理端只做了详情页数据块 | 可继续做成独立图表页            |
| 提现                                      | 仍只有充值方向                                   | 未排期（PB-42）           |
| `application.yml` 明文密钥                  | 未处理，本地文件不入库（`.gitignore` 之外单独控制提交）         | 独立项，不在 S4          |
| 旧申诉页                                    | 保留只读入口，与新争议流程互斥                           | 兼容期两个 Sprint 后可下线     |

## 八、关键变更文件索引

**后端（新增/重写）**
```
wallet/   PaymentOrder, PaymentChannel, PaymentStatus, PaymentOrderRepository, PaymentProperties(WalletProperties),
          PaymentService, dto/RechargeOrderView, WalletAccount, WalletLog(重写), WalletService(+settleSplit),
          ReconResult, ReconResultRepository, ReconService, ReconController, ReconScheduler
trade/    Delivery, DeliveryMode, DeliveryRepository, DeliveryService, DeliveryAttemptRecorder,
          TradeProperties, dto/DeliverReq, dto/DeliveryView, AutoConfirmScheduler
dispute/  CaseStage, CaseStatus, CaseType, ReasonCode, PartyRole, EvidenceType, VerdictSource, VerdictStatus,
          DisputeCase, CaseEvidence, JuryTask, Verdict, JurorStat, 5 个 Repository,
          DisputeCaseService, JuryService, VerdictService, DisputeScheduler,
          DisputeController, JuryController, AdminCaseController, dto/*
demo/     DemoDataSeeder
```

**用户端**
```
frontend/student.js     钱包页改两段式充值 + 支付单列表 + 流水账户列
frontend/marketplace.js 订单详情接入交付/核销/争议；状态文案改"争议处理中"
frontend/dispute.js     争议案件页 + 陪审任务页
frontend/core.js        金额精度白名单加入 frozenAfter
```

**管理端**
```
admin-frontend/src/views/disputes/DisputeListView.vue, DisputeDetailView.vue
admin-frontend/src/{api,types,constants}/dispute.ts
admin-frontend/src/views/appeals/AppealListView.vue  改为历史入口 + 并存说明
```

**脚本**
```
db/migrations/2026-11-22-s4-trust-governance.sql / -rollback.sql / -recon-baseline.sql
db/migrations/2026-11-22-s5-liability.sql / -rollback.sql
db/migrations/2026-11-23-s4-integrity-check.sql
db/migrations/2026-11-23-s4-demo-cleanup.sql
```

---

## 九、2026-11-24 小法庭自愿评审补强

> 背景：评审不是学生的义务。回收"系统随机抽人 + 定向派发任务"，改为符合资格者自愿参评。
> 本节只记录补强，不覆盖第一节至第八节的历史验收结论。

### 9.1 规则变更

| 项 | 旧口径 | 新口径 |
|---|---|---|
| 参评方式 | 系统随机抽 3～5 人，生成待投任务 | 顶部"评审小法庭"公开案件池，投票即参评，最多 5 席 |
| 定案 | `size / 2 + 1` 动态阈值 | 任一方固定 3 票；截止未达 3 票升级 L3 |
| 到期 | 按已投相对多数流判、未投记缺席 | 未达 3 票统一转管理员；自愿未参与不记缺席 |
| 理由 | 可空、截断 300 字 | 必填、`TEXT` 完整保存、不可改票 |
| 激励 | 无 | 有效投票返 0.50 元，每日上限 2.00 元，达上限仍可投票 |
| 结果 | 结案后当事人/陪审员可见 | 自动复核后 72 小时匿名公示双方全部举证、裁决、票数与完整理由 |

### 9.2 接口

新增 `GET /api/jury/eligibility`、`GET /api/jury/cases/open`、`GET /api/jury/cases/mine`、`GET /api/jury/cases/{id}`、`POST /api/jury/cases/{id}/vote`、`GET /api/jury/public-cases`、`GET /api/jury/public-cases/{id}`；管理端改为 `POST /api/admin/cases/{id}/open-jury`（保留 `assign-jury` 路径兼容）。旧的 `/api/jury/tasks` 查询与投票仅作历史数据兼容。

### 9.3 新增用例

`JuryCourtTest` 重写为 12 个用例，覆盖：开放评审不生成随机任务、前两票不定案、第三票生成唯一裁决、同请求幂等与改票拒绝、空白理由拒绝与超长理由完整保存、投票期不泄露票数与他人理由、历史交易对手看不到案件、举证期不可提前查看证据、超额案件不能开小法庭、截止未达 3 票升级 L3、返现与每日上限、公示 72 小时边界。

`ConcurrencyGuardTest` 增至 5 个用例，新增：2:2 后两人并发抢第五席最多成功一人且只生成一张裁决单；同一用户跨 5 个案件并发投票，返现恰好封顶 2.00 元且仍有 1 次投票生效。

`ReconServiceTest` 增至 5 个用例，新增：无评审记录支撑的 `JURY_REWARD` 流水会被对账判为 DIFF。

### 9.4 实测结论（2026-11-24）

| 项 | 命令 | 结果 |
|---|---|---|
| 后端全量 | `campus-bounty-user-backend/mvnw.cmd test` | 221 个用例，220 通过；唯一失败仍是既有 `ConfigurationSecurityTest`（配置外置，独立整改项，不在本次范围） |
| 前端构建 | `npm --prefix frontend run build` | 通过 |
| 小法庭相关 | 7 个测试类 | 45/45 通过 |

### 9.5 端到端走查（2026-11-24，本地 H2 + 演示数据）

用 `--app.demo.enabled=true` 启动本地实例（不写远端库），以 `demo_juror1/2/3` 走真实 HTTP：

| 步骤 | 实际结果 |
|---|---|
| 资格查询 | `eligible=true`，单次 ¥0.50、每日上限 ¥2.00，返回当日已返与剩余额度 |
| 待评大厅 | 只返回 `L2 + VOTING + 未截止 + 未满 5 席` 且无需回避的案件；不含票数与身份 |
| 参评详情 | 返回双方脱敏举证（买家 A / 卖家 B），`canVote=true`，不含他人理由 |
| 空白理由 | 400 `请填写评审理由` |
| 第一、二票 | 各自 `GRANTED` +¥0.50；案件仍为 VOTING，公示列表数量不变 |
| 第三票 | 立即生成裁决单，案件转 VERDICT，公示列表出现该案 |
| 改票 | 400 `你已经投过票，投票不可修改` |
| 公示详情 | 含双方全部举证、`退款 ¥5.00 / 放款 ¥0.00`、`买方 3 : 0 卖方`、三条“评审员 1/2/3”完整理由；无订单号、用户 ID、昵称 |
| 奖励流水 | 每次评审一条 `AVAILABLE + JURY_REWARD 0.50`，余额快照递增 |

浏览器侧（无头 Chrome，1280×900 与 390×844）确认：顶部导航出现“评审小法庭”并正确高亮，待评/我的评审/结果公示三页签均有数据，页面无 JS 异常。走查中发现并修复一处样式缺陷：公示与待评列表复用了订单行栅格却漏加 `market-card` 基类，导致状态徽标与箭头错位；已补类并限定三列栅格，复测正常。

### 9.6 遗留与前置条件

- **必须先在目标库执行** `db/migrations/2026-11-23-s4-jury-voluntary.sql`，否则 `ddl-auto: validate` 会拒绝启动（缺 `reward_amount` 等列）。回滚见同名 `-rollback.sql`；清理见 `2026-11-23-s4-demo-cleanup.sql`。
- 该迁移脚本**尚未在真实 MySQL 上执行过**（H2 由 JPA 建表，不覆盖 MySQL DDL），首次执行后请跑一次 `2026-11-23-s4-integrity-check.sql` 确认 `overall = ALL PASS`。
- 未实现、已在文档标注为后续项：同学院强制回避、集中投票异常自动识别、S6 评审信用分与匿名表彰榜。
- 公示只能隐去接口身份字段，无法自动识别用户写入正文或图片内部的隐私；页面已提示，需人工自检。
