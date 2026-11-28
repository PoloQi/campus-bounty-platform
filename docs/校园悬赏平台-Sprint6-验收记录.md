# 校园悬赏平台 · Sprint 6 验收记录（评价与信用体系）

> 版本：v1.0　日期：2026-11-27　范围：S6（PB-54 / PB-62～PB-67，另含 PB-57）
> 依据：`docs/校园悬赏平台-Sprint5-6-判责与信用体系规划.md` §六
> 执行计划：`docs/superpowers/plans/2026-11-26-sprint6-评价与信用体系.md`

---

## 一、结论

S6 的 12 个验收场景（§6.8）全部有自动化断言覆盖，外加 2 条执行期新增的附加场景。
后端全量测试通过，两个前端构建通过；迁移脚本已在真实 MySQL 上执行两次（第二次验幂等）。

三条设计性质是可证明的，不是口头承诺：

| 性质 | 怎么证明的 |
|---|---|
| **可比** | `ReputeCalculatorTest` 用 `@CsvSource` 钉死 n=0 / n=1 / n=50 三组数字；最小样本量单独断言 |
| **可恢复** | `FulfilResetTest` 断言月初重置、历史保留、重启幂等、连续两月过低才降级 |
| **可兑现** | `CreditEntitlementTest` 参数化五档 × 四类权益；`HallRankingTest` 断分档排序与负分隐藏 |

---

## 二、交付清单

| 提交 | 内容 |
|---|---|
| `530781d` | S6 迁移与实体契约基线（`t_review` +14 列、3 张新表、`trade_order.due_at`、`t_user.credit_score` 默认值） |
| `9fc660c` | 结构化评价提交（星级 / 子分 / 标签 / 配图） |
| `2bed95d` | 评价 7 天窗口、不可修改、一次追加、回复限次 |
| `f7da519` | 双轨信用快照与只增事件流水数据层 |
| `5dc84f0` | 口碑分贝叶斯收缩 + 时间衰减 + 可信度引擎 |
| `8d3e5c4` | 履约分引擎、S5 判责事实接入、月度重置、改判冲正 |
| `5ac6fc7` | 接单上限与发布额度 |
| `0871b6b` | 大厅分档排序 + 评审资格切换真实分数 |
| `303299b` | 评价申诉三档处置与处置后即时重算 |
| `454b26e` | 异常评价识别（3 个可实现信号） |
| `335e08b` | 用户端信用主页与评价墙 |
| `70fb9b8` | PB-57 通知 WebSocket 实时推送 |
| `cc817d0` | 评审成长等级与匿名表彰榜 |
| 本次 | 验收矩阵、演示数据五档、文档留痕 |

执行期另有两个**不属于 S6 但被 S6 暴露**的修复，单独成提交：

- `d502785` 之外的 `fix(dispute)`：**加锁读后强制回读实体**。`JuryService.vote` 先无锁读 `JurorStat`（资格判定），后续 `FOR UPDATE` 命中持久化上下文里的旧快照，8 个并发投票只落 2–3 票。`WalletService.lock()` 同口径加固（它是全部记账动词的唯一收口点）。
- `fix(config)`：**生产凭证外部化**。`compose.yaml` 一直在传 `DB_URL` 等变量，但既没有 profile 被激活、`DB_URL` 也不是 Spring 会自动绑定的名字，导致容器内的 MySQL 白起、后端一直连远程开发库。

---

## 三、验收场景对照

| 编号 | 场景 | 预期 | 结果 | 断言 |
|---|---|---|---|---|
| S6-1 | 新用户未完成订单 | 「暂无评分 · 已完成 0 单」 | 通过 | `s6_1_new_user_shows_no_score` |
| S6-2 | 新用户 1 条 5 星 | = 4.17，不出现 5.00 | 通过 | `s6_2_one_five_star_review_is_four_point_one_seven` |
| S6-3 | 同对人月内第 4 次评价 | 权重 0、分数不动、仍展示 | 通过 | `s6_3_fourth_review_of_same_pair_does_not_move_score` |
| S6-4 | 一条 1 星 | 3.50，不腰斩 | 通过 | `s6_4_one_star_review_does_not_halve_the_score` |
| S6-5 | 超时交付 | 经判责扣 3 分，接单上限 5 → 3 | 通过 | `s6_5_liability_deduction_lowers_tier` |
| S6-6 | 履约分降到 −1 | 上限 1 且仅 ≤20 元；大厅不展示挂单 | 通过 | `s6_6_negative_points_restrict_amount_and_visibility` |
| S6-7 | 次月 1 日 | 重置 12，历史保留 | 通过 | `s6_7_next_month_reset_keeps_history` |
| S6-8 | 差评申诉成立 | FOLDED，分数回升 | 通过 | `s6_8_upheld_appeal_lifts_score` |
| S6-9 | 同一评价二次申诉 | 拒绝 | 通过 | `s6_9_second_appeal_is_rejected` |
| S6-10 | 第 31 天申诉 | 拒绝 | 通过 | `s6_10_appeal_after_window_is_rejected` |
| S6-11 | 大厅排序加权 | 换账号可对比，可切回时间序 | 通过 | `s6_11_hall_ordering_switches_between_accounts` |
| S6-12 | 评审成长与表彰 | 留事件、双条件评级、低样本不排名、匿名 | 通过 | `s6_12_jury_growth_and_anonymous_board` |
| 附加 | 改判后信用分回收 | 原处罚 REVOKED + 反向事件，账本可重建 | 通过 | `overturn_reverses_fulfil_deduction_and_keeps_ledger_reconstructable` |
| 附加 | 通知实时到达 | 在线不刷新即亮；回滚不推送；离线读列表 | 通过 | `NotifyRealtimeTest` 6 条 |
| 附加 | 重算不覆盖履约分 | 定向 UPDATE 而非实体 save | 通过 | `recalc_never_clobbers_fulfil_points` |

---

## 四、与规划文档的偏差（执行后修订，已回写 §6.10 / §6.5 / §九）

| 文档写法 | 实现决定 | 原因 |
|---|---|---|
| §6.5 `score TINYINT NOT NULL DEFAULT 5` | `score TINYINT NULL`，无默认值 | 库里有 13 条 S4/S5 期间的一句话评价，填 5 星等于平台代打满分，口碑分集体虚高且无任何报错 |
| §6.5 `t_user.credit_score` 保留为物化冗余、定时对齐 | 不映射、不双写，仅把默认值改为 4.00 | 该列在 Java 侧零引用、没有读者；双写只会造出「不一致时信谁」 |
| §6.4 超时 −3/−6、爽约 −6 作为独立履约事件 | 不做无程序的独立扣分 | 同一事实已在 S5 经 `LATE_*` / `NO_SHOW_*` 规则判责扣过；且「时钟直接定罪」与 S5 的举证程序相矛盾。超时改为拿不到正向加分 + 体现在准时率 |
| §6.4 判责扣分三档 | 直接消费 `t_penalty.credit_delta` 的五档 | S5 已落库 `MINOR −3 / MODERATE −4 / MAJOR −6 / SEVERE −9 / TOTAL −12`，两处映射必然漂移 |
| §6.4 大厅 +15% / −20% / −50% 权重 | 改为四档前置 + 档内新单优先 + `sort=time` 退路 | 百分比乘在 `order by id desc` 上没有语义；要实现就得先另发明一套排序 |
| §6.4 爽约 −6 | 以 S5 已落库的 −4 为准 | 不改已发布的规则种子（改比例等于改判罚口径，需审计与重放） |
| §6.6 发布额度最高档 200 元 | 改为 **800 元**（执行期决策） | S5 规定订单 >500 元直接转管理员（L3）；若最高档只有 200，L3 金额路径将成为永远走不到的死代码 |
| §6.7 新增 `/api/trade/orders/{id}/review` 等路径 | 保留既有 `/api/reviews` 系列 | 前端已在用，不制造同义路由 |
| §6.7 信用主页标「公开」 | 登录后可见 | 平台仅校内使用；匿名抓分接口只会招来刷分 |
| §6.5 展示三项子分（D-7） | 采集子分，**对外只展示综合分** | 避开「综合 5 分但时效 2 分」的矛盾展示口径；子分不进公式 |
| §6.6 异常评价「同设备多账号」 | **不做**，已评估否决 | 全仓不采集 IP / UA / 设备号；校园网 NAT 下同出口 IP ≈ 同宿舍楼，误报会淹没真信号 |
| §6.6 突增识别 | 仅统计**无实质内容**的评价 | 「10 分钟内 ≥3 条」一刀切会把「一次确认多笔订单后连续好评」判成刷评，误报率高到让演示账号永远出不了分 |
| §6.4 评审事件与分数 | 评审事实 `delta = 0` | S4 已用 0.50 元现金奖励有效评审，再叠分数即双重计价；一旦名次带好处就会有人刷票 |
| §6.10 D-1~D-8 全部待定 | 逐条关闭并写依据（见 §6.10 状态列） | 见执行计划第二节 |

---

## 五、演示数据与操作步骤

播种器（`--app.demo.enabled=true`）新增：

- 五个档位账号：`demo_trusted`(12.0) / `demo_normal`(8.0) / `demo_watch`(5.0) / `demo_tight`(2.0) / `demo_blocked`(−1.0)，各挂一条同价悬赏，用于现场对比大厅排序与接单上限；
- 四条来自**不同买家**的五/四星评价（带标签与配图），使 `demo_seller` 越过最小样本量真正出分；
- 所有分数一律经 `FulfilService.apply` 写入，不用 SQL 直接改表——否则 `12 + Σ(delta)` 对不上当前分，「可回溯」这条卖点会被自己的演示数据拆掉。

演示链：完成订单 → 结构化评价（分数**立刻**从 4.00 变 4.17）→ 卖家申诉差评 → 管理端折叠 → 分数回升 → 判责扣履约分 → 接单上限下降 → 大厅换账号对比（再切「按时间优先」）→ 信用中心手动重置到月初 → 评审小法庭投票 → 匿名表彰榜出现席位号 → 跑日终对账确认仍 `BALANCED`。

---

## 六、合规与红线复核

- 信用分全程为平台内评价，接口与页面文案不出现「征信 / 信用记录」；`UserCreditView` 无学院 / 专业 / 年级 / 联系方式 / 认证状态字段（有反射断言）。
- `credit` 包不注入 `WalletService`：培训加分、履约分、表彰榜一律不产生金钱含义；日终对账在 S6 全部改动后仍为 `BALANCED`（有断言）。
- 事件流水仅本人可见；他人信用页不含事件明细。
- 匿名表彰榜的返回类型 `HonorRowView` 里没有任何身份字段，匿名由类型系统保证而非「记得脱敏」。
- PB-55（学生身份认证）按决策**移出范围**：平台仅校内宣传使用，`verify_status` 继续作为未使用列存在。

---

## 七、遗留与后续

| 项 | 说明 |
|---|---|
| `t_user.credit_score` | 已废弃但列仍在。若将来确认永不复用，可单独提一份删除迁移 |
| 大厅真分页 | 现状无分页。加分页时必须改 keyset（`tier` + `id`），用 offset 会在档位变化时出现重复与漏项 |
| 履约分上限=12 时正向事件不写流水 | 刻意为之（避免账本被空记录淹没），但意味着「一直按时交付」的人分数不会超过 12，只能靠少扣分维持 |
| 突增阈值 10 分钟 / 3 条 | 属经验值，无平台数据支撑。上线后若待审队列长期为空，说明阈值过松；若经常误伤，说明过紧 |
| 通知实时通道 | 与私信共用握手拦截器；若将来做群发广播，需要换成分片或轮询写表，不能沿用单机会话表 |

---

## 附录：2026-11-28 悬赏达人榜与定向邀请补强

> 背景：S6 的表彰榜只覆盖匿名评审员，接单人侧没有榜单，也无法指定某人接单。
> 本节记录在 S6 之后补入的两项能力，不改变 S6 已有口径。

### A.1 交付

| 项 | 位置 | 说明 |
|---|---|---|
| 迁移 | `db/migrations/2026-11-28-bounty-invite.sql` | `trade_post.invited_seller_id` + `idx_trade_post_invited`，幂等、可回滚 |
| 榜单 | `GET /api/credit/takers` | 累计总榜，口碑分 → 完成单数排序，Top 20 |
| 擅长分类 | `TradeOrderRepository.sellerCategoryStats` | 已完成订单按 `trade_post.category` 聚合 Top 2 |
| 定向邀请 | `POST /api/trade/invites` | 发布即冻结赏金，仅被邀请人可接 |
| 收到的邀请 | `GET /api/trade/invites/mine` | 被邀请人收件箱 |
| 前端 | `frontend/takers.js`、`#/takers`、`#/invites` | 榜单卡片、邀请弹窗、邀请列表 |

### A.2 口径

- 入榜门槛：有效评价 ≥ 4（`minSample`）、完成单数 ≥ 3、履约分 ≥ 0、账号 `ACTIVE` 且 `STUDENT`。
- 排序：口碑分降序 → 完成单数降序 → userId 升序。
- 隐私：DTO 只含 userId、昵称、头像与信用统计；不返回 username/学院/联系方式；昵称缺失显示「同学 #id」。
- 定向帖：大厅、全站搜索、首页公开标题均排除；详情只对发布者与被邀请人开放。
- 邀请通知：`BOUNTY_INVITE`，`refId = postId`，前端深链到帖子详情。
- 防刷：按产品决定不做配额；创建请求仍以 `Idempotency-Key` 幂等。

### A.3 验收场景

| 编号 | 场景 | 预期 | 断言 |
|---|---|---|---|
| S7-1 | 达人榜门槛 | 评价 <4 或完成 <3 不入榜 | `gate_requires_min_reviews_and_completed_orders` |
| S7-2 | 榜单排序 | 口碑分优先，同分看单量 | `board_sorts_by_credit_score_then_completed_orders` |
| S7-3 | 擅长分类 | 按成交单量取 Top2，并列按分类名 | `categories_are_aggregated_and_limited_to_two` |
| S7-4 | 榜单隐私 | DTO 无身份字段，昵称缺失不回退 username | `taker_rows_carry_no_private_identity_fields`、`missing_nickname_falls_back_to_neutral_label_not_username` |
| S7-5 | 定向接单 | 仅被邀请人可接，他人拒绝 | `only_the_invited_user_can_accept` |
| S7-6 | 定向隔离 | 大厅与公开标题不展示定向帖 | `invited_bounty_is_hidden_from_public_hall` |
| S7-7 | 冻结与幂等 | 发布即冻结；同一幂等键不重复冻结/通知 | `invite_creates_targeted_post_and_freezes_bounty`、`invite_request_is_idempotent` |
| S7-8 | 资格预检 | 被邀请人 BLOCKED 档拒绝高额邀请 | `invite_is_rejected_when_invitee_has_no_capacity` |
| S7-9 | 通知 | 被邀请人收到 BOUNTY_INVITE，refId=postId | `invite_pushes_notification_to_invitee` |
| S7-10 | 迁移契约 | 前向加列/索引、幂等、回滚只删本次资产 | `MigrationContractInviteTest` |

### A.4 验证

- `mvnw.cmd test`（全量）
- `cd frontend && npm run build`
- 生产 `ddl-auto=validate` 前必须先执行 `2026-11-28-bounty-invite.sql`
