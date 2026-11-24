# 校园悬赏平台 · Sprint 4 迭代计划：从「能交易」到「可信交易」

> 文档状态：**S4 开发依据**（第 12–15 周，4 周）  
> 适用端：用户端（学生）、管理端（`/admin`）  
> 技术背景：Java 17 + Spring Boot 4.1.2 + Vue 3 + MySQL 8，沿用现有 DDL 与 `ApiResponse` 契约  
> 上游依据：[PRD](./校园悬赏平台-产品需求文档-PRD.md)、[产品与 Sprint Backlog](../校园悬赏平台-Product与Sprint-Backlog.md)、[全量测试与验收报告](./校园悬赏平台-全量测试与验收报告-2026-11-18.md)  
> 对标参考：闲鱼小法庭（大众评审）、Upwork（托管与仲裁）、Airbnb Resolution Center（举证窗口）、淘宝/支付宝担保交易、得物（保证金与先行赔付）、《电子商务法》第 27/31/58 条

---

## 一、迭代定位

### 1.1 为什么需要 S4

S1–S3 已经把**功能面**铺满：账户、钱包、双模式交易、社区、私信、通知、互评、管理端七页、申诉仲裁、审计。技术上六态状态机、悲观锁、资金守恒看板都在。

但按"一个真实的担保交易平台"标准审视，仍有三个能力缺口，且都不属于"再加一个功能"，而属于**底层机制缺失**：

| 缺口        | 具体表现                                              | 后果                             |
| --------- | ------------------------------------------------- | ------------------------------ |
| **资金不可核** | 充值直接加余额，无支付单据；`wallet_log` 只记可用账户，冻结账户变动无痕迹；无对账任务 | 无法回答"这笔钱从哪来"，账实不符无法自动发现        |
| **事实不可证** | `deliver()` 只改状态，无交付物；申诉只有 500 字理由                | 纠纷进入仲裁时，管理员手上没有可裁决的事实          |
| **裁决不可服** | 裁决即执行（一人既裁又付）、只有全给/全退、无举证答辩、无复核、确认后无追索窗口          | 判决结果无程序支撑，当事人不会服；学生管理员还有熟人偏袒风险 |

一句话概括：**S1–S3 解决"钱能不能转"，S4 解决"钱转得对不对、出了事谁说了算、凭什么说了算"。**

### 1.2 与既有 Sprint 的关系

本迭代是**增量式加固**，不改动 S1–S3 已验收的业务契约（六态、双模式、资金守恒口径），只做三类加法：

1. 新增领域实体（支付单、交付单、争议案件、裁决单、陪审任务）
2. 新增受控状态（`AFTER_SALE` / `REFUNDED`，仅从 `COMPLETED` 进入且 7 天窗口）
3. 新增流程层（五层纠纷漏斗、裁决执行分离）

**明确不做**：不推翻现有订单状态机、不重写钱包服务、不更换技术栈。所有改动保持向后兼容，`t_appeal` 通过迁移演进为 `t_dispute_case`，旧数据不丢。

### 1.3 三条设计主线

- **钱可核**：每一分钱都有单据、有双分录、有日终对账。
- **事可证**：每一次交付都有凭证，每一次争议都有双方陈述与证据链。
- **判可服**：合格用户自愿参评、身份脱敏、票数盲投、理由公示、裁决与执行分离、可复核、可追索。

### 1.4 范围外（本迭代不处理）

- **配置与密钥外置**：已知风险项，作为独立整改任务跟踪，不纳入本 Sprint 的验收范围。
- 真实支付渠道接入（本期仍为模拟网关，但保留网关边界）。
- 群聊、已读回执、帖子转悬赏（PB-28）、第三方仲裁机构对接。
- Docker / CodeArts 交付补充（由部署项单独跟踪）。

---

## 二、目标与非目标

**Sprint 目标（可验收）**

1. 任意时点，`SUM(wallet.frozen)` 与在途订单金额合计差额为 0，且**逐用户**可用余额 = 该用户 `AVAILABLE` 分录累计。
2. 任一交付行为都有凭证（图/文件/核销码），任一争议都有双方陈述与证据。
3. 争议处理形成 L0–L4 五层漏斗，90% 案件在 L2 及以前闭环，管理员不再"一人说了算"。
4. 裁决与资金执行物理分离，同一人无法既出裁决又执行付款。
5. 完成确认后 7 天内仍可发起售后追索。

**非目标**

不追求纠纷裁决的"绝对正确"（任何机制都做不到），追求的是**程序可追溯、结果可解释、偏差可发现**。

---

## 三、总体设计

### 3.1 五层纠纷漏斗

行业实践早已收敛为漏斗结构（闲鱼 92% 社区闭环、仅 8% 升级客服），逐层过滤，越往上人越少、权限越大、成本越高。

| 层级     | 名称     | 处理者            | 时限    | 适用条件                         | 资金动作                    |
| ------ | ------ | -------------- | ----- | ---------------------------- | ----------------------- |
| **L0** | 自助协商   | 买卖双方           | 24h   | 任意状态，双方均未升级                  | 可发起"部分退款提议"，对方一键接受即直接结算 |
| **L1** | 规则自动裁决 | 系统规则引擎         | 即时    | 有明确事实：超时未交付 / 无凭证交付 / 金额争议≤0 | 按规则放款或退款，无需人工           |
| **L2** | 校园小法庭  | 合格学生自愿参评，最多 5 席，盲投 | 24h   | 金额 ≤ 500 元，事实存在争议但有证据        | 任一方 3 票定案；截止未达 3 票升级 L3           |
| **L3** | 管理员复核  | 双管理员（一人裁、一人核）  | 48h   | L2 流判 / 一方申请复核 / 金额 > 500 元  | 裁决单需第二人复核后才可执行          |
| **L4** | 教师终审   | 指导教师 / 辅导员     | 5 工作日 | 复核后仍有异议 / 涉及账号处罚             | 终局，可强制部分退款              |

**漏斗约束**

- 升级只能逐级，不得跳级（L2 流判可直接进 L3）。
- 每层流转均写 `t_dispute_case.stage` 与 `t_admin_log`，形成案件时间线。
- 任一层达成和解，案件即 `RESOLVED`，后续层不再受理同一事实。

### 3.2 三道资金闸门

**闸门一：充值必须走支付单**

`POST /api/wallet/recharge` 直接加余额 → 改为"创建支付单 → 模拟网关回调 → 验签幂等入账"三拍。即使渠道是模拟的，网关边界必须存在，否则永远说不清"钱从哪来"。

**闸门二：流水必须双分录**

`wallet_log` 引入 `account`（`AVAILABLE` / `FROZEN`）与 `frozen_after`。每一笔冻结记两条腿，解冻记反向两条腿。这样"钱包余额"不再是靠代码维护的一个数字，而是**流水的推导结果**，可被独立校验。

**闸门三：日终必须对账**

每日 02:00 定时核对三个数：钱包冻结合计、在途订单金额合计、托管科目合计。差异非 0 即告警并落库，管理端展示红标。管理员可手动触发（答辩演示用）。

### 3.3 权力分离：裁决单（maker-checker）

现状：`AppealService.arbitrate()` 里裁决完直接调 `settle()` 动钱——**裁判员同时是出纳**。

改造为两段式：

```
裁决（产生裁决单） → 复核（第二人） → 执行（结算服务校验后划账）
```

- 裁决单只描述"谁得多少"，不碰钱。
- 执行服务独立校验：`release + refund == order.amount`、金额 ≤ 冻结额、复核人 ≠ 裁决人、订单状态允许。
- **L2 小法庭的裁决单由系统自动复核**（校验票数达标），管理员不可改金额，只能"驳回并重审"，且必须写理由并入审计。这条保证陪审团独立于行政权。

---

## 四、需求清单

| ID    | 用户故事                  | 模块   | 优先级 | 估算(h) | Sprint | 验收标准                                                                                                   |
| ----- | --------------------- | ---- | --- | ----- | ------ | ------------------------------------------------------------------------------------------------------ |
| PB-39 | 作为学生，我充值后应能看到对应的支付单据  | 钱包   | P0  | 6     | S4     | 充值走"创建支付单→模拟回调→入账"；同一回调重复投递只入账一次；单笔≤500、单日≤2000、单日≤10 笔；流水可反查支付单号                                      |
| PB-40 | 作为平台，我需要流水能独立校验余额     | 钱包   | P0  | 5     | S4     | `wallet_log` 增 `account`/`frozen_after`；冻结与解冻各记两条腿；任一用户 `balance = Σ AVAILABLE`、`frozen = Σ FROZEN`    |
| PB-41 | 作为管理员，我希望系统自动发现账实不符   | 治理   | P0  | 5     | S4     | 每日 02:00 对账；差异落 `t_recon_result` 并告警；管理端资金页展示差额与最近一次对账时间；支持手动触发                                        |
| PB-42 | 作为学生，我希望把余额提现         | 钱包   | P2  | 5     | S5     | 提现申请→管理员审核→扣减余额并记流水；待审核金额冻结                                                                            |
| PB-43 | 作为系统，交付后长时间无人确认应自动结算  | 悬赏交易 | P0  | 3     | S4     | `CONFIRMING` 满 `auto-confirm-hours`（默认 72h）自动结算；`DISPUTED`/`AFTER_SALE` 不触发；到期前 6h 提醒买家                |
| PB-44 | 作为接单者，我交付时必须提交凭证      | 悬赏交易 | P0  | 7     | S4     | 交付必填说明 + 至少 1 张图/1 个文件；线下类生成 6 位核销码（24h 有效），买家输码即结算；凭证带时间戳与摘要                                          |
| PB-45 | 作为接单者，买家中途取消应给我补偿     | 悬赏交易 | P1  | 4     | S4     | `PENDING` 取消全额退；`IN_PROGRESS` 取消需 seller 同意，或 buyer 支付违约金（成交价 10%，上限 50 元）后强制取消                        |
| PB-46 | 作为仲裁者，我希望按比例分配资金而非二选一 | 治理   | P0  | 4     | S4     | 裁决单支持 `release_amount` + `refund_amount`，两者之和等于订单金额；两条资金腿各记流水                                          |
| PB-47 | 作为买家，确认后发现问题仍能追索      | 悬赏交易 | P1  | 5     | S4     | `COMPLETED` 后 7 天内可发起售后，订单转 `AFTER_SALE`；裁决仅支持退款（从 seller 可用余额扣回，上限为其余额）；结束后回 `COMPLETED` 或 `REFUNDED` |
| PB-48 | 作为平台，裁决权与出款权必须分离      | 治理   | P0  | 6     | S4     | 裁决只生成裁决单；执行前校验复核人≠裁决人、金额合法、状态允许；L2 裁决单禁改金额，只可驳回重审并写审计                                                  |
| PB-49 | 作为争议双方，我需要举证与答辩的机会    | 治理   | P0  | 6     | S4     | 双方各可提交证据（图/文件/陈述），限 24h；对方陈述对我方可见；证据带上传人与时间戳，不可删除只可补充                                                  |
| PB-50 | 作为学生，我愿意自愿参与评审身边同学的纠纷   | 治理   | P0  | 9     | S4     | 独立小法庭页展示未结案件；投票即参评，不随机派单；最多 5 席、任一方 3 票定案；24h 未达 3 票升级 L3；投票前不可见票数与他人理由；理由必填且不限业务字数                                               |
| PB-51 | 作为平台，陪审员要有资格门槛与成长记录   | 治理   | P1  | 4     | S4     | 活跃学生 + 完成订单≥3 + 未暂停，当事人与历史交易对手回避；每次有效投票返 0.50 元、每日上限 2.00 元，达上限仍可投票；记录投票数与终局一致率，自愿未参与不记缺席                                           |
| PB-52 | 作为败诉方，我应有一次复核机会       | 治理   | P0  | 4     | S4     | 裁决生效后 48h 内可申请一次复核（换一批人）；统计管理员"被推翻率"并在看板展示，超阈值自动降权                                                     |
| PB-53 | 作为当事人，我可要求更换可能有关系的裁判者 | 治理   | P1  | 4     | S4     | 每方 1 次无理由更换承办人（不可撤回）；系统按"历史订单/私信往来/同学院"给出关联预警                                                          |
| PB-54 | 作为学生，我希望看到对方的信用水平     | 基础   | P1  | 6     | S5     | 1–5 星评分 + 贝叶斯平滑；派生完成率/准时率/纠纷率；信用≥4.5 享优先展示与更高发布额度                                                      |
| PB-55 | 作为平台，我需要学生身份认证        | 基础   | P1  | 6     | S5     | 校园邮箱（域名白名单）或学号审核；`t_user` 增 `college/major/grade/verify_status`；认证徽章展示                                 |
| PB-56 | 作为团队，用户端要收敛为一套可维护的前端  | 技术债  | P2  | 12    | S5     | 用户端页面由原生模板字符串迁移为 Vue 3 组件；统一组件库与设计令牌；移动端 375px 可用                                                      |
| PB-57 | 作为用户，通知应实时到达而非轮询      | 基础   | P2  | 5     | S5     | 通知改由 WebSocket 推送；红点与列表同源，消除 30–45s 不一致窗口                                                              |

**估算汇总**：S4 需求（PB-39～PB-53，P0+P1）合计 **72h**；S5 候补（PB-42/54/55/56/57）合计 **34h**。  
**口径说明**：PB 估算是需求粒度；第九章任务表另将前端改版、数据迁移、测试补齐与演示准备分摊到具体任务，合计 **95h**。相对 84h 容量超出 11h，裁剪预案见第九章末尾。此口径与既有 Backlog 一致（PB 估算 ≠ Sprint 任务工时）。

---

## 五、数据模型变更

### 5.1 新增表

```sql
-- 支付单：充值必须先有单据
CREATE TABLE IF NOT EXISTS t_payment_order (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_no VARCHAR(32) NOT NULL,
    user_id BIGINT NOT NULL,
    amount DECIMAL(10, 2) NOT NULL,
    channel VARCHAR(16) NOT NULL DEFAULT 'MOCK',
    status VARCHAR(16) NOT NULL DEFAULT 'CREATED',
    channel_txn_id VARCHAR(64) NULL,
    idempotency_key VARCHAR(36) NOT NULL,
    paid_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_payment_order_no UNIQUE (order_no),
    CONSTRAINT uk_payment_idem UNIQUE (user_id, idempotency_key),
    CONSTRAINT uk_payment_txn UNIQUE (channel, channel_txn_id),
    INDEX idx_payment_user (user_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 交付单：每次交付都有凭证
CREATE TABLE IF NOT EXISTS t_delivery (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    seller_id BIGINT NOT NULL,
    mode VARCHAR(16) NOT NULL DEFAULT 'ONLINE',   -- ONLINE / OFFLINE
    note VARCHAR(500) NOT NULL,
    images VARCHAR(1000) NULL,
    files VARCHAR(1000) NULL,
    digest CHAR(64) NULL,                          -- 凭证内容 SHA-256
    verify_code CHAR(6) NULL,
    verify_expire_at DATETIME NULL,
    verified_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_delivery_order (order_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 争议案件：由 t_appeal 迁移演进而来，承载申诉/售后/小法庭
CREATE TABLE IF NOT EXISTS t_dispute_case (
    id BIGINT NOT NULL AUTO_INCREMENT,
    order_id BIGINT NOT NULL,
    case_type VARCHAR(16) NOT NULL,               -- APPEAL / AFTER_SALE
    stage VARCHAR(8) NOT NULL DEFAULT 'L1',       -- L0/L1/L2/L3/L4
    status VARCHAR(16) NOT NULL DEFAULT 'OPEN',   -- OPEN/RESOLVED/WITHDRAWN/ESCALATED
    from_status VARCHAR(16) NOT NULL,
    appellant_id BIGINT NOT NULL,
    appellant_role VARCHAR(8) NOT NULL,           -- BUYER / SELLER
    reason_code VARCHAR(24) NOT NULL,             -- NOT_DELIVERED/MISMATCH/QUALITY/OFF_PLATFORM/OTHER
    reason VARCHAR(500) NOT NULL,
    respond_deadline DATETIME NULL,
    vote_deadline DATETIME NULL,
    closed_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_case_order (order_id, status),
    INDEX idx_case_stage (stage, status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 证据与陈述：只增不删
CREATE TABLE IF NOT EXISTS t_case_evidence (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    uploader_id BIGINT NOT NULL,
    party VARCHAR(8) NOT NULL,                    -- BUYER / SELLER
    type VARCHAR(16) NOT NULL,                    -- STATEMENT / IMAGE / FILE
    content VARCHAR(500) NULL,
    url VARCHAR(300) NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_evidence_case (case_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 陪审任务：一人一案一条，投完不可改
CREATE TABLE IF NOT EXISTS t_jury_task (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    juror_id BIGINT NOT NULL,
    vote VARCHAR(8) NULL,                         -- BUYER / SELLER
    reason VARCHAR(300) NULL,
    assigned_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    voted_at DATETIME NULL,
    expire_at DATETIME NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_jury_case_juror UNIQUE (case_id, juror_id),
    INDEX idx_jury_juror (juror_id, voted_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 裁决单：只描述资金归属，不直接动钱
CREATE TABLE IF NOT EXISTS t_verdict (
    id BIGINT NOT NULL AUTO_INCREMENT,
    case_id BIGINT NOT NULL,
    order_id BIGINT NOT NULL,
    source VARCHAR(8) NOT NULL,                   -- RULE / JURY / ADMIN / TEACHER
    release_amount DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    refund_amount DECIMAL(10, 2) NOT NULL DEFAULT 0.00,
    reason_code VARCHAR(24) NOT NULL,
    comment VARCHAR(500) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',-- PENDING/APPROVED/REJECTED/EXECUTED
    created_by BIGINT NULL,
    reviewed_by BIGINT NULL,
    executed_at DATETIME NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    INDEX idx_verdict_case (case_id, id),
    INDEX idx_verdict_status (status, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 对账结果
CREATE TABLE IF NOT EXISTS t_recon_result (
    id BIGINT NOT NULL AUTO_INCREMENT,
    biz_date DATE NOT NULL,
    frozen_sum DECIMAL(30, 2) NOT NULL,
    inflight_sum DECIMAL(30, 2) NOT NULL,
    escrow_sum DECIMAL(30, 2) NOT NULL,
    diff DECIMAL(30, 2) NOT NULL,
    user_mismatch_count INT NOT NULL DEFAULT 0,
    status VARCHAR(16) NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    CONSTRAINT uk_recon_date UNIQUE (biz_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 陪审员表现
CREATE TABLE IF NOT EXISTS t_juror_stat (
    id BIGINT NOT NULL AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    voted_count INT NOT NULL DEFAULT 0,
    agree_count INT NOT NULL DEFAULT 0,
    missed_count INT NOT NULL DEFAULT 0,
    suspended_until DATETIME NULL,
    PRIMARY KEY (id),
    CONSTRAINT uk_juror_user UNIQUE (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```


### 5.2 变更表

```sql
-- 流水双分录
ALTER TABLE wallet_log
    ADD COLUMN account VARCHAR(16) NOT NULL DEFAULT 'AVAILABLE' AFTER type,
    ADD COLUMN frozen_after DECIMAL(30, 2) NULL AFTER balance_after,
    ADD COLUMN payment_order_id BIGINT NULL AFTER order_id;
CREATE INDEX idx_wallet_log_account ON wallet_log (user_id, account, id);

-- 订单增加确认时间与售后窗口
ALTER TABLE trade_order
    ADD COLUMN confirmed_at DATETIME NULL AFTER updated_at,
    ADD COLUMN after_sale_deadline DATETIME NULL AFTER confirmed_at;

-- 用户增加认证与信用（S5 使用，S4 先建字段保证迁移一次到位）
ALTER TABLE t_user
    ADD COLUMN college VARCHAR(40) NULL,
    ADD COLUMN major VARCHAR(40) NULL,
    ADD COLUMN grade VARCHAR(8) NULL,
    ADD COLUMN verify_status VARCHAR(16) NOT NULL DEFAULT 'NONE',
    ADD COLUMN credit_score DECIMAL(3, 2) NOT NULL DEFAULT 5.00;

-- 申诉表演进为争议案件后保留只读兼容视图
CREATE OR REPLACE VIEW v_appeal_legacy AS
SELECT id, order_id, appellant_id, reason, from_status, status,
       outcome, admin_id, admin_comment, created_at, handled_at
FROM t_dispute_case WHERE case_type = 'APPEAL';
```

### 5.3 迁移策略

1. **一次性迁移**：`migrations/2026-11-22-s4-trust.sql` 建表 + 加列 + 把 `t_appeal` 全量数据搬入 `t_dispute_case`（`case_type='APPEAL'`、`stage='L3'`、`reason_code='OTHER'`）。
2. **回填**：历史 `wallet_log` 的 `account` 统一置 `AVAILABLE`，`frozen_after` 留 `NULL`（不伪造历史），对账任务对 `NULL` 行只做跳过统计。
3. **兼容期**：`t_appeal` 保留两个 Sprint 后删除；期间只写视图不写原表。
4. **回滚**：新增表可直接 `DROP`；新增列均带默认值或允许 `NULL`，不阻断旧版本启动。

---

## 六、接口清单

| 方法   | 路径                                          | 权限          | 说明                                    |
| ---- | ------------------------------------------- | ----------- | ------------------------------------- |
| POST | `/api/wallet/recharge-orders`               | 登录          | 创建支付单，需 `Idempotency-Key`，返回单号与模拟支付地址 |
| POST | `/api/wallet/recharge-orders/{no}/callback` | 内部          | 模拟网关回调，验签 + 幂等入账                      |
| GET  | `/api/wallet/recharge-orders/{no}`          | 本人          | 查询支付单状态                               |
| POST | `/api/trade/orders/{id}/deliver`            | seller      | 提交交付凭证（JSON：`mode` + `note` 必填 + `images`/`files` 链接数组至少 1 项） |
| GET  | `/api/trade/orders/{id}/delivery`           | 参与方         | 查看交付凭证；核销码只对 seller 返回                 |
| POST | `/api/trade/orders/{id}/verify`             | buyer       | 线下核销码核销，成功即结算                         |
| POST | `/api/trade/orders/{id}/dispute`            | 双方          | 发起争议（`caseType` + `reasonCode` + 描述）  |
| GET  | `/api/trade/cases/{id}`                     | 参与方/陪审员/管理员 | 案件详情（按角色脱敏）                           |
| POST | `/api/trade/cases/{id}/evidence`            | 参与方         | 提交证据或陈述（限答辩期内）                        |
| POST | `/api/trade/cases/{id}/settle-proposal`     | 参与方         | L0 自助协商：提出部分退款方案                      |
| POST | `/api/trade/cases/{id}/accept-proposal`     | 对方          | 接受方案，直接结算并结案                          |
| POST | `/api/trade/cases/{id}/challenge`           | 参与方         | 否决承办人（每方 1 次）                         |
| GET  | `/api/jury/tasks`                           | 登录          | 旧随机任务兼容查询（不再产生新任务）                        |
| GET  | `/api/jury/eligibility`                     | 登录          | 当前用户参评资格与今日返现额度                              |
| GET  | `/api/jury/cases/open`                      | 登录          | 当前用户可自愿参评的脱敏案件池（不含票数）                   |
| GET  | `/api/jury/cases/mine`                      | 登录          | 我的评审、自己的选择及返现结果                              |
| GET  | `/api/jury/cases/{id}`                      | 合格且无需回避 | 开放期参评详情；不含订单/用户 ID 与他人票数和理由            |
| POST | `/api/jury/cases/{id}/vote`                 | 合格且无需回避 | 投票即参评；理由必填；同一事务创建记录、发放返现、计票        |
| POST | `/api/jury/tasks/{id}/vote`                 | 旧任务本人     | 旧随机任务兼容投票；理由必填、不可撤销                       |
| GET  | `/api/jury/public-cases`                    | 登录          | 当前有效且自动复核后 72 小时内的小法庭公示列表               |
| GET  | `/api/jury/public-cases/{id}`               | 登录          | 双方全部举证、裁决、票数及匿名完整评审理由                   |
| POST | `/api/admin/verdicts/{id}/review`           | ADMIN       | 复核裁决单（复核人 ≠ 裁决人）                      |
| POST | `/api/admin/verdicts/{id}/reject`           | ADMIN       | 驳回并重审，必填理由，写审计                        |
| POST | `/api/admin/recon/run`                      | ADMIN       | 手动触发对账                                |
| GET  | `/api/admin/recon/latest`                   | ADMIN       | 最近一次对账结果与差额                           |
| GET  | `/api/trade/cases/mine`                     | 登录          | 我参与的争议列表                                |
| GET  | `/api/trade/orders/{id}/cases`              | 参与方         | 该订单的全部争议案件                              |
| POST | `/api/trade/cases/{id}/withdraw`            | 申请人         | 撤回争议，订单回到争议前状态                          |
| GET  | `/api/admin/cases`                          | ADMIN       | 待处理案件（升级 / 待复核 / 待受理）                   |
| GET  | `/api/admin/cases/{id}`                     | ADMIN       | 案件详情（与陪审员同一份脱敏视图）                       |
| POST | `/api/admin/cases/{id}/open-jury`           | ADMIN       | 开放自愿评审；兼容旧 `assign-jury` 路径但不再抽人                    |
| POST | `/api/admin/cases/{id}/verdict`             | ADMIN       | 签发管理员裁决单（PENDING）                       |
| GET  | `/api/admin/cases/{id}/verdicts`            | ADMIN       | 该案件的历史裁决单                               |
| POST | `/api/admin/verdicts/{id}/execute`          | ADMIN       | 执行已复核的裁决单，资金在此步划转                       |

**统一约束**：所有写接口返回 `ApiResponse<T>`；涉及资金的接口必须支持幂等键；所有管理动作写 `t_admin_log`。

---

## 七、状态机变更

### 7.1 订单状态

保留现有六态，新增两个受控后置状态，并补三条自动/受限迁移：

```
PENDING ──接单──> IN_PROGRESS ──交付──> CONFIRMING ──确认/超时72h──> COMPLETED
   │                    │                    │                          │
   │                    │                    └──争议──> DISPUTED        └──7天内售后──> AFTER_SALE
   └──取消(全额退)──────┴──取消(需同意或付违约金)──> CANCELLED                │
                                                                  ┌──────────┴──────────┐
                                                              驳回                  退款
                                                                  │                     │
                                                             COMPLETED             REFUNDED
```

**约束**

- `AFTER_SALE` 只能由 `COMPLETED` 且 `now <= after_sale_deadline` 进入。
- `AFTER_SALE` 期间资金不冻结（钱已在 seller 账户），退款从 seller **可用余额**扣回，上限为其余额；不足时裁决单只允许部分退款。
- `REFUNDED` 为终态，不可再申诉。
- 自动确认任务遇到 `DISPUTED` / `AFTER_SALE` 必须跳过，不得绕过争议流程。

### 7.2 案件状态

`OPEN`（受理）→ `EVIDENCE`（举证答辩）→ `VOTING`（L2 投票）→ `VERDICT`（待复核）→ `RESOLVED` / `WITHDRAWN` / `ESCALATED`（升级）。

### 7.3 需同步修订的文档

| 文档        | 修订点                                   |
| --------- | ------------------------------------- |
| PRD §2.2  | 补充 `AFTER_SALE` / `REFUNDED` 与取消违约金规则 |
| PRD §2.3  | 资金守恒口径补"双分录"表述；售后退款不影响冻结合计            |
| PRD §3.12 | 申诉升级为五层漏斗，补举证/答辩/复核                   |
| PRD §4.4  | 仲裁改为"裁决单 + 复核执行"                      |
| 全量测试报告    | 新增 S4 用例矩阵与回归结论                       |

---

## 八、小法庭专章（本迭代核心）

> 对标：闲鱼小法庭 17 人、17 票 9 胜、24h、身份脱敏、投票前不可见票数、92% 社区闭环、8% 升级客服。校园场景按用户量与金额等比缩小。

### 8.1 规则参数

| 参数    | 取值                 | 说明                  |
| ----- | ------------------ | ------------------- |
| 参评方式  | 用户自愿选择案件，投票即参评      | 不随机派单、不锁座；没有待投任务便没有缺席义务 |
| 评审席位  | 每案最多 5 席           | 案件锁内校验，防止并发超席        |
| 胜诉条件  | 买方或卖方任一方先得 3 票     | 固定阈值，不随已投人数变化；第一票不会直接定案 |
| 时限    | 24h（可配置）           | 截止仍无任何一方达到 3 票即流判升级 L3 |
| 受理金额  | ≤ 500 元            | 超额直接 L3，重大金额不交给社区评审 |
| 投票可见性 | 投票前不可见计票与他人理由      | 防从众、防串联；仅本人可见自己的选择 |
| 身份披露  | 双方显示为“买家 A / 卖家 B” | 昵称、头像、学院、联系方式、用户及订单 ID 全部隐去 |
| 评审理由  | 必填，不设业务字数上限        | 落库为 TEXT；不可改票；裁决后随案公示 |
| 有效奖励  | 每次 0.50 元，每日最多 2.00 元 | 投票成功即入账；达到上限仍可投票，当次不返现；与胜负无关 |
| 结果公示  | 自动复核起 72h          | 公开双方全部举证、裁决、票数和全部已投理由；执行划账不重置，驳回即撤下 |
| 陪审员回避 | 排除当事人及其历史交易对手      | 参评前与投票时均校验；关系预警见 §8.5 |

### 8.2 陪审员资格与表现

**S4 参评条件**（全部满足）：活跃学生 + 已完成订单 ≥ 3 笔 + 未被暂停；案件维度再排除当事人及与当事人存在历史交易的用户。认证与真实信用分按后续迭代接入，不在本次临时伪造。

- 待评大厅只返回 `L2 + VOTING + 未截止 + 未出裁决 + 未满 5 席` 且当前用户无需回避的案件。
- 投票事务锁案件后重新校验状态、截止时间、资格、回避、一人一案和席位上限；`UNIQUE(case_id, juror_id)` 防止同人重复参评。
- **表现记录**：有效投票累加 `voted_count`，与终局一致累加 `agree_count`。自愿模式下未选择案件或案件提前结案不记缺席；旧随机任务的缺席字段仅为历史兼容保留。
- **返现与对账**：评审记录同时作为奖励幂等单，记录 `reward_status/reward_amount/reward_log_id`；成功返现写 `AVAILABLE + JURY_REWARD`，逐户分录、奖励一一对应和冻结总量均纳入对账。

### 8.3 匿名公示边界

- 公示采用独立 DTO 白名单，不开放通用案件响应；评审员仅以本案内的“评审员 1/2/3”展示，不能跨案追踪。
- 文字、图片和文件均按用户选择匿名公示，附件统一显示通用序号。系统隐去接口身份元数据，但**不能自动识别用户主动写入正文或图片内部的隐私**；举证与投票页必须提示公示范围并要求用户自检。
- 投票中公示接口不可用；裁决尚未自动复核、已驳回或创建时间超过 72 小时均不可通过公示接口读取。


### 8.4 盲投与防串通

1. **接口不可见计票**：`GET /api/jury/cases/open` 与参评详情不返回聚合票数或他人理由。
2. **投票不可撤销**：提交即落库，无修改接口；相同请求幂等返回，不同立场或理由按改票拒绝。
3. **独立性提示**：投票页显著提示独立判断，并要求填写自己的事实依据。
4. **异常检测为后续增强**：短时间集中投票可作为管理员预警，不直接改判；本次未实现自动异常判定。

### 8.5 关联判定与回避

关联度由三项加权，**只做预警与排除，不做自动判决**：

| 信号                  | 数据来源                    | 处置         |
| ------------------- | ----------------------- | ---------- |
| 同学院                 | `t_user.college`        | S6 认证数据可用后接入强制回避；本次不实装 |
| 历史交易                | `trade_order` 中双方存在任一订单 | 强制排除       |
| 私信往来 ≥ 10 条（近 90 天） | `t_message`             | 管理端关联预警，不自动改判 |
| 同一 IP / 设备          | 登录日志（若已有）               | 后续仅预警，不排除    |

**当事人否决权**：每方 1 次无理由更换承办人（限裁决开始前），不可撤回。系统拦得住可观测关系，当事人拦得住不可观测关系（老乡、社团、室友），两者互补才闭得死。

### 8.6 与行政权的关系

- 小法庭的裁决单**不可被管理员修改金额**，只能"驳回并重审"，且必须写理由、写审计。
- 管理员角色从"裁判者"退为"流程守护者"，与闲鱼让客服小二退居二线是同一设计。
- 复核由 L3 双人执行，统计"被推翻率"作为管理员考核指标。

---

## 九、Sprint 4 任务拆分

**容量**：3 人 × 4 周 × 7h = 84h；任务表合计 82h（PB-45/46/47 已移入 S5），余 2h 作为联调缓冲。

### 第 12 周：资金与证据基座

| 任务ID   | 任务描述                                      | 关联 PB | 负责人      | 估算(h)  |
| ------ | ----------------------------------------- | ----- | -------- | ------ |
| S4-01  | 支付单模型 + 模拟网关回调 + 限额 + 幂等                  | PB-39 | 后端1      | 6      |
| S4-02  | 流水双分录改造（`account`/`frozen_after`）+ 钱包服务适配 | PB-40 | 后端1      | 5      |
| S4-03  | 日终对账任务 + 差异告警 + 管理端对账接口                   | PB-41 | 后端2      | 5      |
| S4-04  | 交付凭证 + 核销码 + 交付前端表单                       | PB-44 | 后端2 / 全栈 | 7      |
| S4-05  | 超时自动确认（定时任务 + 到期前提醒）                      | PB-43 | 后端1      | 3      |
| **小计** |                                           |       |          | **26** |

### 第 13 周：裁决分离与小法庭

| 任务ID   | 任务描述                         | 关联 PB | 负责人 | 估算(h)  |
| ------ | ---------------------------- | ----- | --- | ------ |
| S4-06  | 裁决单模型 + 执行校验（maker-checker）  | PB-48 | 后端1 | 6      |
| S4-07  | 争议案件 + 举证答辩（限时、只增不删）         | PB-49 | 后端2 | 6      |
| S4-08  | 小法庭核心：自愿参评 / 盲投 / 固定 3 票 / 时限 / 流判 | PB-50 | 后端1 | 9      |
| S4-09  | 陪审员资格、回避、表现统计与有效评审返现              | PB-51 | 后端2 | 4      |
| S4-10  | 小法庭独立前端（待评大厅 + 我的评审 + 脱敏公示）         | PB-50 | 全栈  | 4      |
| **小计** |                              |       |     | **29** |

### 第 14 周：规则补齐与公平机制

| 任务ID   | 任务描述                              | 关联 PB    | 负责人 | 估算(h)  |
| ------ | --------------------------------- | -------- | --- | ------ |
| S4-11  | ~~部分结算（裁决单拆两条资金腿）~~ **→ 移入 S5**   | PB-46    | 后端1 | ~~4~~  |
| S4-12  | ~~售后追索窗口（`AFTER_SALE` / `REFUNDED`）~~ **→ 移入 S5** | PB-47    | 后端2 | ~~5~~  |
| S4-13  | ~~取消违约金 / 需对方同意~~ **→ 移入 S5**         | PB-45    | 后端2 | ~~4~~  |
| S4-14  | 复核流程 + 被推翻率看板                     | PB-52    | 后端1 | 4      |
| S4-15  | 否决权 + 关联预警                        | PB-53    | 后端2 | 4      |
| S4-16  | 管理端仲裁页重构（案件时间线 + 裁决单复核）           | PB-48/52 | 全栈  | 3      |
| **小计** |                                   |          |     | **11** |

### 第 15 周：联调、迁移与验收

| 任务ID   | 任务描述                  | 关联 PB | 负责人 | 估算(h)  |
| ------ | --------------------- | ----- | --- | ------ |
| S4-17  | 数据迁移脚本 + 新旧库回归        | 全部    | 后端2 | 5      |
| S4-18  | 用户端订单页 / 钱包页适配        | 全部    | 全栈  | 4      |
| S4-19  | 测试补齐（对账/并发/幂等/小法庭全流程） | PB-27 | 后端1 | 4      |
| S4-20  | 演示数据 + 答辩脚本 + 文档同步    | 全部    | 全栈  | 3      |
| **小计** |                       |       |     | **16** |

**总计 82h**（容量 84h，余 2h）。PB-45 / PB-46 / PB-47 三条与"判责比例"强耦合的需求已整体移入 S5，S4 只保留"全给 / 全退"的二元裁决通道，仍然构成可演示的完整闭环。拆分依据与 S5/S6 详细设计见 `校园悬赏平台-Sprint5-6-判责与信用体系规划.md`。

> **连带调整**：陪审员入池条件在 S4 阶段暂降级为「已完成订单 ≥ 3 笔 + 无处罚 + 未被暂停 + `verify_status = 'VERIFIED'`」，`credit_score` 字段保留但不参与筛选；S6 上线真实信用分后再切换为 `credit_score ≥ 4.0`。
>
> **执行状态（2026-11-23）**：S4-01 ~ S4-20 全部完成，其中 S4-11/12/13 已按上表移入 S5；验收结论、用例映射与遗留项见 `校园悬赏平台-Sprint4-验收记录.md`。
>
> **小法庭补强（2026-11-24）**：按“评审不是用户义务”回收随机派单，新增顶部独立页面、自愿投票、固定三票、必填长理由、每次 0.50 元/每日 2.00 元有效评审返现及自动复核后 72 小时匿名公示。信用成长、评审等级与表彰榜单归入 S6，不与本次钱包补贴混算。


---

## 十、验收标准与测试矩阵

### 10.1 核心验收场景

| 编号       | 场景      | 通过条件                                                                     |
| -------- | ------- | ------------------------------------------------------------------------ |
| AC-S4-01 | 充值幂等    | 同一回调投递 2 次，余额只加 1 次，只有 1 条 `RECHARGE` 流水，`channel_txn_id` 唯一约束生效         |
| AC-S4-02 | 双分录自洽   | 冻结后再解冻，`AVAILABLE` 与 `FROZEN` 分录累计均回到原值；`balance`、`frozen` 与分录推导值逐用户一致   |
| AC-S4-03 | 对账发现篡改  | 手工把某钱包 `balance` 改错 1 元，手动触发对账，`diff != 0` 且该用户被计入 `user_mismatch_count` |
| AC-S4-04 | 无凭证不可交付 | 不带凭证调用交付接口返回业务失败；带凭证成功并生成 `t_delivery`                                   |
| AC-S4-05 | 核销码闭环   | 买家输入正确码 → 订单 `COMPLETED` 且 seller 入账；错误码/过期码被拒                           |
| AC-S4-06 | 超时自动确认  | 把 `auto-confirm-hours` 调为 0，`CONFIRMING` 订单被自动结算；`DISPUTED` 订单不被处理       |
| AC-S4-07 | 小法庭计票   | 第一、二票不定案；任一方第 3 票自动生成裁决单；24h 截止仍无 3 票即升级 L3                         |
| AC-S4-08 | 盲投不可见   | 陪审员 A 投票后查询任务列表，接口不返回任何票数；A 无法二次投票                                       |
| AC-S4-09 | 裁决执行分离  | 同一管理员既创建又复核裁决单被拒；复核人不同才可执行                                               |
| AC-S4-10 | 部分结算守恒  | 裁决 70/30，买卖双方流水金额正确合成订单全额；平台冻结合计与在途订单差额仍为 0                              |
| AC-S4-11 | 售后窗口    | `COMPLETED` 后第 6 天可发起售后，第 8 天被拒；退款不超过 seller 余额                          |
| AC-S4-12 | 陪审员回避   | 当事人及历史交易对手看不到可评案件且投票被拒；并发参评最多 5 席，同一人同案只有一票                     |
| AC-S4-13 | 自愿评审与理由 | 开放案件后不生成随机任务；合格用户主动投票即参评；空白理由被拒，超过 300 字完整保存，不可改票          |
| AC-S4-14 | 评审返现    | 前 4 次有效评审各返 0.50 元并各有一条 `JURY_REWARD`；当日第 5 次投票仍成功但不返现；对账逐户与奖励关联均平衡 |
| AC-S4-15 | 三天匿名公示  | 第 3 票自动复核后立即公示双方全部举证、裁决、票数和完整理由；不含订单/用户 ID；执行不重置，72h 后或驳回后不可访问 |

### 10.2 测试分层

| 层    | 覆盖                                          | 工具             |
| ---- | ------------------------------------------- | -------------- |
| 单元测试 | 钱包双分录、裁决单校验、计票规则、关联判定                       | JUnit 5 + H2   |
| 并发测试 | 双人同时确认、双人同时投票、裁决与复核并发                       | 现有悲观锁用例扩展      |
| 接口测试 | 全量新增接口 + 权限矩阵（学生越权访问管理接口）                   | MockMvc        |
| 对账测试 | 正常流 / 篡改流 / 历史 `frozen_after` 为 `NULL` 的兼容流 | H2 + 手写 SQL 断言 |
| 端到端  | L0 协商 → L2 小法庭 → 复核 → 执行全链路                 | 手工走查 + 截图留证    |

---

## 十一、风险与应对

| 风险            | 影响        | 应对                                                  |
| ------------- | --------- | --------------------------------------------------- |
| 双分录改造影响既有结算路径 | 资金算错，最严重  | 先写"分录→余额"校验用例，改造后跑全量回归；保留旧 `settle` 分支一个 Sprint 做灰度 |
| 小法庭凑不齐陪审员     | 流程卡死      | 3 人降级 + 自动升级 L3；演示环境准备 8 个测试账号                      |
| 陪审员素质不足导致误判   | 结果不服      | 限定受理金额 ≤500 元；保留复核权；统计一致率并淘汰低质量陪审员                  |
| 学生管理员人手不足     | 双人复核无法执行  | 允许"管理员 + 高信用学生代表"组成复核对；指导教师兜底                       |
| 售后追索引入负余额     | 资金为负，破坏守恒 | 退款上限 = seller 可用余额；不足则只能部分退款并在裁决单标注                 |
| 4 周排期偏紧       | 验收不完整     | 预设裁剪项（PB-45/PB-47）；每周五做一次可运行演示，避免最后一周集中爆雷           |

---

## 十二、答辩演示脚本（约 6 分钟）

1. **0:00 资金可核**：创建充值单 → 展示支付单号 → 模拟回调 → 重复回调一次，展示余额只变一次；打开资金监管页展示"差额 0.00"与最近对账时间。
2. **1:30 事可证**：seller 交付时上传截图并选择"线下交付"，生成核销码；buyer 输码完成，展示 `t_delivery` 凭证与时间戳。
3. **2:30 判可服（核心）**：buyer 发起“质量不符”争议 → 双方各提交证据 → 打开顶部“评审小法庭” → 切换 3 个合格账号自愿选择同一案件，填写理由并投票，展示“看不到票数与他人理由”与身份脱敏 → 第 3 票落定自动生成裁决单并立即进入匿名公示，展示双方举证和完整评审理由。
4. **4:30 权力分离**：管理员打开裁决单，展示"不可改金额，只能驳回"；另一管理员复核后执行，展示两条资金流水与差额仍为 0。
5. **5:30 收尾**：打开"被推翻率"看板与案件时间线，说明程序闭环。

> 演示要点：全程强调“自愿、脱敏、盲投、可复核”四个词——这是与普通“管理员点一下”最本质的差别；另展示三笔 0.50 元 `JURY_REWARD` 流水及奖励对账结果。

---

## 十三、Sprint 5 候补

> 说明：S5 已重新定义为「判责体系」，S6 为「评价与信用体系」，候补项按新划分归位。详见 `校园悬赏平台-Sprint5-6-判责与信用体系规划.md`。

| ID    | 内容                     | 优先级 | 归入 | 说明                        |
| ----- | ---------------------- | --- | --- | ------------------------- |
| PB-45 | 取消分级与违约金              | P0  | S5  | 违约金比例依赖判责刻度表               |
| PB-46 | 部分结算                   | P0  | S5  | 同上                       |
| PB-47 | 售后追索窗口                 | P0  | S5  | 已完成订单的判责入口                |
| PB-54 | 信用分体系（贝叶斯评分 + 完成率/准时率） | P1  | S6  | 支撑陪审员资格与大厅排序，是"信任"叙事的最后一环 |
| PB-55 | 学生身份认证（校园邮箱/学号）        | P1  | S6  | 关系回避与信用体系的数据前提            |
| PB-42 | 提现申请与审核                | P2  | —   | 补全资金出入闭环                  |
| PB-57 | 通知实时化（WebSocket 推送）    | P2  | —   | 消除红点与列表不一致                |
| PB-56 | 用户端前端组件化               | P2  | —   | 偿还双技术栈技术债，移动端适配           |
| —     | 配置与密钥外置                | 独立项 | —   | 不在本计划范围，单独立项跟踪            |

---

## 附：本迭代与行业实践的对应关系

| 行业机制                   | 出处                       | 本迭代落点                 |
| ---------------------- | ------------------------ | --------------------- |
| 大众评审、自愿参评、盲投、身份脱敏      | 闲鱼小法庭（参与方式按校园非义务场景调整） | PB-50 / PB-51 / PB-53 |
| 托管 + 沉默自动放款 + 仲裁有成本    | Upwork                   | PB-43 / PB-47         |
| 举证窗口与时限（72h 报备、14 天索赔） | Airbnb Resolution Center | PB-49 / PB-47         |
| 争议期冻结、部分支付             | 淘宝担保交易、支付宝服务协议           | PB-46 / 现有 `DISPUTED` |
| 保证金与先行赔付               | 得物                       | S5 风险准备金（候补）          |
| 身份核验、交易信息留存 ≥3 年       | 《电子商务法》第 27/31 条         | PB-44（凭证留存）/ PB-55    |
