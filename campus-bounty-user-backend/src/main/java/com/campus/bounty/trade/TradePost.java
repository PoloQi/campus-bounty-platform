package com.campus.bounty.trade;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "trade_post", uniqueConstraints = @UniqueConstraint(
        name = "uk_trade_post_publish_request", columnNames = {"publisher_id", "publish_request_id"}))
@Getter
@Setter
public class TradePost {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "publisher_id", nullable = false)
    private Long publisherId;

    @JsonIgnore
    @Column(name = "publish_request_id", length = 36)
    private String publishRequestId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PostType type = PostType.BOUNTY;

    @Column(nullable = false, length = 80)
    private String title;

    @Column(nullable = false, length = 1000)
    private String description;

    @Column(length = 500)
    private String images;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal price;

    /** 仅 SERVICE 使用；HOURLY_SLOT 时 price 是每小时单价，BOUNTY 为 null */
    @Enumerated(EnumType.STRING)
    @Column(name = "billing_mode", length = 16)
    private ServiceBillingMode billingMode;

    @Column(nullable = false, length = 30)
    private String category;

    @Column(length = 100)
    private String address;

    /** 定向邀请的接单人；null 表示公开悬赏，大厅与搜索不展示定向帖 */
    @Column(name = "invited_seller_id")
    private Long invitedSellerId;

    /**
     * 邀请状态。{@code null} 表示公开帖——它从来没被邀请过，不是任何一种邀请状态。
     *
     * <p>与 {@code trade_order.status} 在同一事务内同步；两者不一致时，
     * 资金以订单为准、展示以本列为例，所以不允许任何一条路径只改一边。
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "invite_status", length = 16)
    private InviteStatus inviteStatus;

    /** 被邀请人首次打开邀请的时刻；null 表示还没看过 */
    @Column(name = "invite_read_at")
    private LocalDateTime inviteReadAt;

    /** 邀请有效期，默认等于接单截止；延长截止时同步后移 */
    @Column(name = "invite_expire_at")
    private LocalDateTime inviteExpireAt;

    private LocalDateTime deadline;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PostStatus status = PostStatus.OPEN;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}
