package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DeliveryService {
    /** 凭证最多 9 项，列宽 1000 字符；不设上限会让 note/images 拼接超出列宽 */
    private static final int MAX_ATTACHMENTS = 9;

    private final DeliveryRepository deliveryRepository;
    private final DeliveryAttemptRecorder attemptRecorder;
    private final TradeProperties properties;
    private final SecureRandom random = new SecureRandom();

    /**
     * 生成交付凭证。凭证是纠纷时唯一的"事实来源"，所以说明必填、附件至少一项，
     * 缺任何一项都直接拒绝，而不是先交付再补。
     */
    @Transactional
    public Delivery create(TradeOrder order, DeliveryMode mode, String note, List<String> images, List<String> files) {
        if (note == null || note.isBlank()) {
            throw new BizException("交付说明不能为空");
        }
        String imageText = join(images);
        String fileText = join(files);
        if (imageText.isEmpty() && fileText.isEmpty()) {
            throw new BizException("交付必须至少提供 1 张图片或 1 个文件作为凭证");
        }
        DeliveryMode actualMode = mode == null ? DeliveryMode.ONLINE : mode;

        Delivery delivery = new Delivery();
        delivery.setOrderId(order.getId());
        delivery.setSellerId(order.getSellerId());
        delivery.setMode(actualMode);
        delivery.setNote(note.trim());
        delivery.setImages(imageText.isEmpty() ? null : imageText);
        delivery.setFiles(fileText.isEmpty() ? null : fileText);
        delivery.setCreatedAt(LocalDateTime.now());
        if (actualMode == DeliveryMode.OFFLINE) {
            delivery.setVerifyCode(nextCode());
            delivery.setVerifyExpireAt(delivery.getCreatedAt().plusHours(properties.getVerifyCodeTtlHours()));
        }
        delivery.setDigest(digest(delivery));
        return deliveryRepository.save(delivery);
    }

    public Delivery latest(Long orderId) {
        return deliveryRepository.findTopByOrderIdOrderByIdDesc(orderId)
                .orElseThrow(() -> new BizException("该订单还没有交付凭证"));
    }

    public Delivery latestOrNull(Long orderId) {
        return deliveryRepository.findTopByOrderIdOrderByIdDesc(orderId).orElse(null);
    }

    /**
     * 校验核销码并标记已核销。失败次数用独立事务记，保证抛异常回滚后计数仍在。
     */
    @Transactional
    public Delivery verify(Long orderId, String code) {
        Delivery delivery = latest(orderId);
        if (!delivery.isOffline()) {
            throw new BizException("线上交付无需核销码，请直接确认完成");
        }
        if (delivery.isVerified()) {
            throw new BizException("该交付已核销，无需重复操作");
        }
        if (delivery.getVerifyExpireAt() == null || !delivery.getVerifyExpireAt().isAfter(LocalDateTime.now())) {
            throw new BizException("核销码已过期，请联系对方重新交付");
        }
        if (delivery.getVerifyFailCount() >= properties.getMaxVerifyAttempts()) {
            throw new BizException("核销码输错次数过多，请提交申诉由管理员处理");
        }

        String input = code == null ? "" : code.trim();
        if (!delivery.getVerifyCode().equals(input)) {
            int failures = attemptRecorder.recordFailure(delivery.getId());
            int left = properties.getMaxVerifyAttempts() - failures;
            throw new BizException(left > 0
                    ? "核销码不正确，还可尝试 " + left + " 次"
                    : "核销码输错次数过多，请提交申诉由管理员处理");
        }

        delivery.setVerifiedAt(LocalDateTime.now());
        return deliveryRepository.save(delivery);
    }

    private String nextCode() {
        return String.format("%06d", random.nextInt(1_000_000));
    }

    private String join(List<String> items) {
        if (items == null) {
            return "";
        }
        List<String> cleaned = items.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(String::trim)
                .collect(Collectors.toList());
        if (cleaned.size() > MAX_ATTACHMENTS) {
            throw new BizException("附件最多 " + MAX_ATTACHMENTS + " 项");
        }
        String joined = String.join(",", cleaned);
        if (joined.length() > 1000) {
            throw new BizException("附件地址过长，请精简后再提交");
        }
        return joined;
    }

    /** 摘要把字段内容和时间一起算进去，事后改任何一个字段都无法与原摘要对上 */
    private String digest(Delivery delivery) {
        String raw = delivery.getOrderId() + "|" + delivery.getSellerId() + "|" + delivery.getMode()
                + "|" + delivery.getNote() + "|" + delivery.getImages() + "|" + delivery.getFiles()
                + "|" + delivery.getCreatedAt();
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }
}
