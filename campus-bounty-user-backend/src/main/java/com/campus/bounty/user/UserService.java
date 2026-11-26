package com.campus.bounty.user;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.user.dto.UpdateProfileReq;
import com.campus.bounty.user.dto.UserProfileResp;
import com.campus.bounty.user.dto.UserSummaryResp;
import com.campus.bounty.wallet.Wallet;
import com.campus.bounty.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;

@Service
@RequiredArgsConstructor
public class UserService {
    private static final int BCRYPT_MAX_PASSWORD_BYTES = 72;

    private final UserRepository userRepository;
    private final WalletRepository walletRepository;
    private final UserCreditRepository userCreditRepository;
    private final FulfilService fulfilService;
    private final PasswordEncoder passwordEncoder;

    @Transactional
    public User register(String username, String password, String confirmPassword, String nickname) {
        if (!password.equals(confirmPassword)) {
            throw new BizException("两次输入的密码不一致");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_PASSWORD_BYTES) {
            throw new BizException("密码不能超过 72 个 UTF-8 字节");
        }
        if (userRepository.existsByUsername(username)) {
            throw new BizException("用户名已存在");
        }

        User user = new User();
        user.setUsername(username);
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setNickname(nickname == null || nickname.isBlank() ? username : nickname);
        userRepository.save(user);

        Wallet wallet = new Wallet();
        wallet.setUserId(user.getId());
        walletRepository.save(wallet);

        // 信用快照与钱包同时建：t_user_credit 行数 == 用户数是看板与批量重算的前提，
        // 只靠懒补会让「谁从来没被算过」变成看不见的洞
        UserCredit credit = fulfilService.newSnapshot(user.getId());
        userCreditRepository.save(credit);
        return user;
    }

    public UserProfileResp profile(Long userId) {
        return UserProfileResp.from(userRepository.findById(userId)
                .orElseThrow(() -> new BizException("用户不存在")));
    }

    public UserSummaryResp summary(Long userId) {
        return UserSummaryResp.from(userRepository.findById(userId)
                .orElseThrow(() -> new BizException("用户不存在")));
    }

    @Transactional
    public User updateProfile(Long userId, UpdateProfileReq request) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> new BizException("用户不存在"));
        if (request.getNickname() != null) {
            user.setNickname(request.getNickname().isBlank() ? null : request.getNickname());
        }
        if (request.getAvatar() != null) {
            user.setAvatar(request.getAvatar().isBlank() ? null : request.getAvatar());
        }
        if (request.getBio() != null) {
            user.setBio(request.getBio().isBlank() ? null : request.getBio());
        }
        if (request.getContact() != null) {
            user.setContact(request.getContact().isBlank() ? null : request.getContact());
        }
        return userRepository.save(user);
    }

    public User login(String username, String password) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BizException("用户名或密码错误"));
        if (!passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new BizException("用户名或密码错误");
        }
        if ("BANNED".equals(user.getStatus())) {
            throw new BizException("账号已被封禁");
        }
        return user;
    }
}
