package com.campus.bounty.credit;

/** 按接单人分组的一个计数：近 30 天完成量、在途单量都用它承载 */
public record SellerCountRow(Long sellerId, long total) {
}
