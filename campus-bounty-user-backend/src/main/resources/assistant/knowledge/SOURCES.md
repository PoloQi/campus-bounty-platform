# 知识库事实来源对照（不注入 Prompt）

维护说明：本文件不参与 `AssistantKnowledgeBase` 加载（只加载 `^\d{2}-.*\.md$`），仅用于维护者核对「知识库里的数字来自哪段代码」。改规则时两处一起改。

| 事实 | 当前值 | 代码位置 |
|---|---|---|
| 用户名长度 / 密码长度 | 4–20 / 6–32（UTF-8 ≤72 字节） | `user/dto/RegisterReq.java` |
| 注册昵称上限 | 20 | `user/dto/RegisterReq.java` |
| 资料字段上限 | 昵称 30 / 简介 200 / 联系 60 / 地址 100 | `user/dto/ProfileReq.java` |
| 单笔充值 / 单日累计 | 500.00 / 2000.00 | `wallet/WalletProperties.java` |
| 支付单有效期 | 30 分钟 | `wallet/WalletProperties.paymentExpireMinutes` |
| 悬赏标题 / 描述 / 地址 | 80 / 1000 / 100 | `trade/dto/PublishReq.java` |
| 自动确认 / 提醒提前量 | 72 小时 / 6 小时 | `trade/TradeProperties.java` |
| 取消违约金 | 订单金额 10%，无 50 元上限 | `trade/TradeOrderService.CANCEL_PENALTY_RATE` |
| 售后窗口 | 7 天 | `trade/TradeOrderService.AFTER_SALE_DAYS` |
| 追偿申诉窗口 / 次数 | 7 天 / 每笔一次 | `trade/TradeOrderService.RECLAIM_DAYS`、`countByOrderIdAndCaseType` |
| 退款协商答复时限 | 24 小时 | `trade/RefundClaimService.RESPOND_HOURS` |
| 举证时限 / 轮次 | 24 小时 / 2 轮 | `dispute/DisputeCaseService.EVIDENCE_HOURS`、`MAX_EVIDENCE_ROUND` |
| 小法庭受理金额 | ≤ 500 元 | `dispute/DisputeCaseService.JURY_AMOUNT_LIMIT` |
| 投票窗口 / 单边定案票 | 48 小时 / 3 票 | `dispute/JuryProperties.voteWindowHours` |
| 递补节奏 / 人数 | T0+24 小时 5 人、T0+36 小时 10 人 | `dispute/JuryProperties` |
| 裁决公示 | 3 天 | `dispute/JuryService.PUBLIC_DAYS` |
| 评审奖励 / 日上限 | 0.5 元 / 2 元 | `application.yml` → `app.jury.reward-*` |
| 评审资格 | 口碑 ≥4.0、履约 ≥ GOOD(6.0)、暂停 30 天；完成单数门槛见 `app.jury.min-completed-orders`（本项目配 0） | `dispute/JuryEligibilityService`、`JuryProperties` |
| 判责扣分 | MINOR −3 / MODERATE −4 / MAJOR −6 / SEVERE −9 / TOTAL −12 | `dispute/PenaltyService`（见 06 知识库） |
| 判责默认比例 | 见 `RuleCatalogBootstrap.SEEDS`（15 条业务规则 + 2 条兜底） | `dispute/RuleCatalogBootstrap.java` |
| 达人榜门槛 | 完成 ≥2 单、评价 ≥2 条、履约 ≥0 | `credit/CreditProperties.takerMin*` |
| 达人榜规模 | 20 | `credit/CreditProperties.takerBoardSize` |
| 口碑分先验 / 样本门槛 / 窗口 | 4.00 / 4 条 / 90 天 | `credit/CreditProperties` |
| 履约分范围 / 重置基线 / 降级基线 | 12 ~ −12 / 12 / 9（连续两月 < 3） | `credit/CreditProperties`、`credit/FulfilTier` |
| 履约档位权益 | EXCELLENT 5/800、GOOD 3/100、LIMITED 2/50、SEVERE 1/30、BLOCKED 1/20(≤20元) | `credit/FulfilTier` |
| 服务者门槛 | 履约 ≥6.0、口碑 ≥4.00、评价 ≥3 或完成 ≥5 | `credit/CreditProperties.providerMin*` |
| 店铺名 / 简介上限 | 40 / 200 | `provider/ServiceProviderService` |
| 定向邀请日配额 | 5 条（含被拒/过期/撤回） | `trade/TradeProperties.inviteDailyQuota` |
| 订阅上限 / 每日推送 | 10 条 / 5 条后合并摘要 | `subscription/SubscriptionService` |
| 上传单文件上限 | 5 MiB（完整 multipart 6 MiB） | `application.yml` → `spring.servlet.multipart` |
| 私信防骚扰 | 无关联且对方从未回复时只能发 1 条 | `message/ChatService` |

## 已知的旧值（不要写回知识库）

- 举证 48 小时 → 现在是 24 小时（首轮交齐还会立即开审，不等满 24 小时）。
- 评审资格「完成 ≥3 单」 → 本项目配成 0 单，任何正常学生账号都可自愿参评。
- 达人 4 单 / 3 条评价 → 现在是 2 / 2。
- 最高档发布上限 200 元 → 现在是 800 元。
- 取消违约金 50 元封顶 → 现在无上限，固定 10%。
- 充值单日 10 笔 → 代码未实现笔数限制，只有金额限制。
- 订单六态 → 现在是十态。
- L1 自动裁决、L4 教师终审、线下核销码、提现 → 均未实现。
