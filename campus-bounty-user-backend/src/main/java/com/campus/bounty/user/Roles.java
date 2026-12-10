package com.campus.bounty.user;

/**
 * 系统角色。角色仍以字符串存在 t_user.role，
 * 这里只收敛判断，不改变存储模型。
 */
public final class Roles {
    public static final String STUDENT = "STUDENT";
    public static final String ADMIN = "ADMIN";
    public static final String REVIEWER = "REVIEWER";

    private Roles() {
    }

    public static boolean isAdmin(String role) {
        return ADMIN.equals(role);
    }

    public static boolean isReviewer(String role) {
        return REVIEWER.equals(role);
    }

    /** 管理端账号：超管与评审管理员。 */
    public static boolean isStaff(String role) {
        return isAdmin(role) || isReviewer(role);
    }
}