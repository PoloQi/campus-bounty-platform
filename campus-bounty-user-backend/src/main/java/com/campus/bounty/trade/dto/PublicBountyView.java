package com.campus.bounty.trade.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 游客首页公开展示的悬赏摘要。
 *
 * <p>只暴露能公开的字段：标题、赏金、截止时间。发布者、描述、地址等
 * 需要登录后才能看到，避免游客页成为爬取个人信息的入口。
 */
public record PublicBountyView(String title, BigDecimal price, LocalDateTime deadline) {
}
