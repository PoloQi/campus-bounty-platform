package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.trade.dto.DeliveryVerifyView;
import com.campus.bounty.trade.dto.DeliveryView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DeliveryService {
    /** 附件最多 9 项，列宽 1000 字符；不设上限会让拼接结果超出列宽 */
    private static final int MAX_ATTACHMENTS = 9;
    private static final int MAX_COLUMN_LENGTH = 1000;
    /** 只接收站内上传文件，外部链接会把凭证变成不可控的跳板 */
    private static final Pattern UPLOAD_PATH = Pattern.compile("^/uploads/[A-Za-z0-9._-]+$");
    /** svg 只用于兼容历史演示数据；新上传的白名单在 FileStorageService */
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "gif", "webp", "svg");

    private final DeliveryRepository deliveryRepository;

    /**
     * 生成交付凭证。凭证是纠纷时唯一的"事实来源"，所以说明必填、附件至少一项，
     * 缺任何一项都直接拒绝，而不是先交付再补。
     */
    @Transactional
    public Delivery create(TradeOrder order, String note, List<String> attachments) {
        if (note == null || note.isBlank()) {
            throw new BizException("交付说明不能为空");
        }
        List<String> cleaned = clean(attachments);
        if (cleaned.isEmpty()) {
            throw new BizException("交付必须至少提供 1 个附件");
        }
        List<String> images = new ArrayList<>();
        List<String> files = new ArrayList<>();
        for (String url : cleaned) {
            (isImage(url) ? images : files).add(url);
        }

        Delivery delivery = new Delivery();
        delivery.setOrderId(order.getId());
        delivery.setSellerId(order.getSellerId());
        delivery.setNote(note.trim());
        delivery.setImages(join(images));
        delivery.setFiles(join(files));
        delivery.setCreatedAt(LocalDateTime.now());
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
     * 重算摘要并与存储值比对。
     *
     * <p>{@code digest == null} 的历史凭证返回 {@code NO_DIGEST}：那批数据从来没有被保护过，
     * 现在「比对失败」是必然的，把它当成篡改会制造假警报。
     */
    public DeliveryVerifyView verify(Long orderId) {
        Delivery delivery = deliveryRepository.findTopByOrderIdOrderByIdDesc(orderId)
                .orElseThrow(() -> new BizException("该订单还没有交付凭证"));
        LocalDateTime checkedAt = LocalDateTime.now();
        if (delivery.getDigest() == null || delivery.getDigest().isBlank()) {
            return new DeliveryVerifyView(orderId, delivery.getId(), DeliveryVerifyView.NO_DIGEST,
                    false, null, null, checkedAt);
        }
        String recomputed = digest(delivery);
        boolean matches = recomputed.equalsIgnoreCase(delivery.getDigest());
        return new DeliveryVerifyView(orderId, delivery.getId(),
                matches ? DeliveryVerifyView.CONSISTENT : DeliveryVerifyView.MISMATCH,
                matches, DeliveryView.shorten(recomputed), DeliveryView.shorten(delivery.getDigest()),
                checkedAt);
    }

    private List<String> clean(List<String> attachments) {
        if (attachments == null) {
            return List.of();
        }
        List<String> cleaned = attachments.stream()
                .filter(item -> item != null && !item.isBlank())
                .map(String::trim)
                .collect(Collectors.toList());
        if (cleaned.size() > MAX_ATTACHMENTS) {
            throw new BizException("附件最多 " + MAX_ATTACHMENTS + " 项");
        }
        for (String url : cleaned) {
            if (!UPLOAD_PATH.matcher(url).matches()) {
                throw new BizException("附件必须来自站内上传");
            }
        }
        return cleaned;
    }

    private String join(List<String> items) {
        if (items.isEmpty()) {
            return null;
        }
        String joined = String.join(",", items);
        if (joined.length() > MAX_COLUMN_LENGTH) {
            throw new BizException("附件地址过长，请精简后再提交");
        }
        return joined;
    }

    private boolean isImage(String url) {
        int dot = url.lastIndexOf('.');
        if (dot < 0 || dot == url.length() - 1) {
            return false;
        }
        return IMAGE_EXTENSIONS.contains(url.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /**
     * 摘要把字段内容和时间一起算进去，事后改任何一个字段都无法与原摘要对上。
     *
     * <p>时间<b>截到秒</b>再参与计算：MySQL 的 {@code DATETIME} 只存到秒，
     * 而写入时内存里的时间是微秒级。不截断的话，「重新读出来再算一遍」永远对不上，
     * 校验会把每一条正常凭证都判成被篡改——那不是保护，是误报机器。
     * 截断只是把不可重现的部分去掉，字段与顺序都没变。
     */
    private String digest(Delivery delivery) {
        LocalDateTime createdAt = delivery.getCreatedAt() == null
                ? null : delivery.getCreatedAt().withNano(0);
        String raw = delivery.getOrderId() + "|" + delivery.getSellerId()
                + "|" + delivery.getNote() + "|" + delivery.getImages() + "|" + delivery.getFiles()
                + "|" + createdAt;
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha256.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 unavailable", error);
        }
    }
}
