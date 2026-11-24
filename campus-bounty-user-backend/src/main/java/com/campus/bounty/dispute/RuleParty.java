package com.campus.bounty.dispute;

/**
 * 规则表里的违约方角色。不复用 PartyRole，避免通配值 ANY 漏进证据与投票等业务字段。
 */
public enum RuleParty {
    ANY,
    BUYER,
    SELLER
}
