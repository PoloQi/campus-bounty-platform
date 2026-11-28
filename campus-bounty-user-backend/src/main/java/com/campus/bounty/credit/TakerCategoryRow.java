package com.campus.bounty.credit;

/**
 * 接单人按分类的成交单量，用于推导「擅长分类」。
 */
public record TakerCategoryRow(Long sellerId, String category, Long orders) {
}