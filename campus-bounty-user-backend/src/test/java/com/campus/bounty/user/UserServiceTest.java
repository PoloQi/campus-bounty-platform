package com.campus.bounty.user;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.BizException;
import com.campus.bounty.user.dto.RegisterReq;
import com.campus.bounty.user.dto.UserSummaryResp;
import com.campus.bounty.wallet.Wallet;
import com.campus.bounty.wallet.WalletRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserServiceTest {
    @Autowired UserService userService;
    @Autowired AuthController authController;
    @Autowired UserRepository userRepository;
    @Autowired WalletRepository walletRepository;
    @Autowired PasswordEncoder passwordEncoder;

    @Test
    void register_creates_student_with_bcrypt_password_and_empty_wallet() {
        User user = userService.register("stu_test_1", "123456", "123456", "小明");

        assertNotNull(user.getId());
        assertEquals("STUDENT", user.getRole());
        assertEquals("ACTIVE", user.getStatus());
        assertNotEquals("123456", user.getPasswordHash());
        assertTrue(passwordEncoder.matches("123456", user.getPasswordHash()));

        Wallet wallet = walletRepository.findByUserId(user.getId()).orElseThrow();
        assertEquals(0, wallet.getBalance().compareTo(BigDecimal.ZERO));
        assertEquals(0, wallet.getFrozen().compareTo(BigDecimal.ZERO));
    }

    @Test
    void register_rejects_duplicate_username() {
        userService.register("stu_duplicate", "123456", "123456", "第一个");

        assertThrows(BizException.class,
                () -> userService.register("stu_duplicate", "123456", "123456", "第二个"));
    }

    @Test
    void register_rejects_mismatched_confirmation_without_creating_user() {
        assertThrows(BizException.class,
                () -> userService.register("stu_mismatch", "123456", "654321", "小明"));

        assertFalse(userRepository.existsByUsername("stu_mismatch"));
    }

    @Test
    void registration_controller_returns_new_user_id() {
        RegisterReq request = new RegisterReq();
        request.setUsername("stu_controller");
        request.setPassword("123456");
        request.setConfirmPassword("123456");
        request.setNickname("控制器用户");

        ApiResponse<Long> response = authController.register(request);

        assertEquals(0, response.getCode());
        assertTrue(userRepository.findById(response.getData()).isPresent());
    }

    @Test
    void search_by_nickname_matches_students_and_excludes_self() {
        User searcher = register("search_user_self", "检索发起人");
        User basketball = register("search_user_basketball", "篮球搭子");
        User badminton = register("search_user_badminton", "羽毛球搭子");

        List<UserSummaryResp> results = userService.searchByNickname(searcher.getId(), "搭子");

        assertTrue(results.stream().anyMatch(r -> r.id().equals(basketball.getId())));
        assertTrue(results.stream().anyMatch(r -> r.id().equals(badminton.getId())));
        assertTrue(results.stream().noneMatch(r -> r.id().equals(searcher.getId())));
    }

    @Test
    void search_by_nickname_ignores_banned_and_admin_accounts() {
        User searcher = register("search_scope_self", "检索者");
        User banned = register("search_scope_banned", "检索词BANNED");
        banned.setStatus("BANNED");
        userRepository.saveAndFlush(banned);
        User admin = register("search_scope_admin", "检索词ADMIN");
        admin.setRole("ADMIN");
        userRepository.saveAndFlush(admin);

        List<UserSummaryResp> results = userService.searchByNickname(searcher.getId(), "检索词");

        assertTrue(results.stream().noneMatch(r -> r.id().equals(banned.getId())));
        assertTrue(results.stream().noneMatch(r -> r.id().equals(admin.getId())));
    }

    @Test
    void search_blank_keyword_returns_empty_and_long_keyword_is_rejected() {
        User searcher = register("search_keyword_self", "关键词用户");

        assertTrue(userService.searchByNickname(searcher.getId(), "   ").isEmpty());
        assertThrows(BizException.class,
                () -> userService.searchByNickname(searcher.getId(), "长".repeat(31)));
    }

    @Test
    void search_treats_sql_wildcards_as_literal_characters() {
        User searcher = register("search_wildcard_self", "通配符检索发起人");
        User percent = register("search_wildcard_percent", "a%b同学");
        User plain = register("search_wildcard_plain", "axb同学");
        User underscore = register("search_wildcard_underscore", "c_d同学");
        User underscorePlain = register("search_wildcard_underscore_plain", "cxd同学");

        List<UserSummaryResp> percentResults = userService.searchByNickname(searcher.getId(), "a%b");
        assertTrue(percentResults.stream().anyMatch(r -> r.id().equals(percent.getId())));
        assertTrue(percentResults.stream().noneMatch(r -> r.id().equals(plain.getId())));

        List<UserSummaryResp> underscoreResults = userService.searchByNickname(searcher.getId(), "c_d");
        assertTrue(underscoreResults.stream().anyMatch(r -> r.id().equals(underscore.getId())));
        assertTrue(underscoreResults.stream().noneMatch(r -> r.id().equals(underscorePlain.getId())));
    }

    private User register(String username, String nickname) {
        return userService.register(username, "123456", "123456", nickname);
    }
}
