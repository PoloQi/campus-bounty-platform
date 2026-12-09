package com.campus.bounty.provider;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.provider.dto.ProviderAdminView;
import com.campus.bounty.provider.dto.ProviderApplyReq;
import com.campus.bounty.provider.dto.ProviderSummary;
import com.campus.bounty.provider.dto.ProviderUpdateReq;
import com.campus.bounty.provider.dto.ProviderView;
import com.campus.bounty.provider.dto.ServiceBrief;
import com.campus.bounty.provider.dto.SlotView;
import com.campus.bounty.provider.dto.StoreView;
import com.campus.bounty.trade.PostStatus;
import com.campus.bounty.trade.PostType;
import com.campus.bounty.trade.ServiceBillingMode;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 校内服务者的资格、店铺与审核。
 *
 * <p>核心判断：<b>服务者仍然是学生</b>。这里不做商家入驻（没有资质材料、没有对公分账、
 * 没有类目审核），只做两件事——用既有信用体系自动筛一道，再让管理员看一遍。
 * 因此本类不碰钱包、不碰订单，唯一的副作用是「能不能挂牌」这一件事。
 *
 * <p>审核动作全部写 {@code t_admin_log}：驳回与暂停是会影响他人生计的决定，
 * 必须能回答「谁、什么时候、基于什么」。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ServiceProviderService {
    static final int ADMIN_PAGE_SIZE = 20;
    /** 店铺名与简介的落库上限，和迁移脚本的列宽一致 */
    static final int SHOP_NAME_MAX = 40;
    static final int SHOP_INTRO_MAX = 200;
    /** 只接受上传接口产出的相对路径：字母数字开头，之后是字母数字与 ._- */
    private static final java.util.regex.Pattern COVER_PATTERN =
            java.util.regex.Pattern.compile("^/uploads/[A-Za-z0-9][A-Za-z0-9._-]*$");

    private final ServiceProviderRepository providerRepository;
    private final ServiceSlotService slotService;
    private final TradePostRepository postRepository;
    private final UserRepository userRepository;
    private final UserCreditRepository creditRepository;
    private final CreditProperties creditProperties;
    private final NotificationService notificationService;
    private final AdminAuditService auditService;

    // ---------------------------------------------------------------- 初筛

    /**
     * 四项初筛条件。前三项是硬门槛，第四项「有效评价数或完成单量」二者满足其一即可。
     *
     * <p>每次都重新算而不缓存：申请是一次低频动作，缓存省下的那点开销
     * 换不来「用户看到的缺口和实际判定不一致」的风险。
     */
    List<ProviderView.Gap> screeningGaps(User user, UserCredit credit) {
        List<ProviderView.Gap> gaps = new ArrayList<>();
        boolean studentActive = user != null && "ACTIVE".equals(user.getStatus())
                && "STUDENT".equals(user.getRole());
        gaps.add(new ProviderView.Gap("account",
                "在校学生且账号状态正常",
                user == null ? "账号不存在" : studentActive ? "正常" : "不可用",
                "正常", studentActive));

        BigDecimal points = credit == null || credit.getFulfilPoints() == null
                ? creditProperties.getResetBaseline() : credit.getFulfilPoints();
        BigDecimal minPoints = creditProperties.getProviderMinFulfilPoints();
        gaps.add(new ProviderView.Gap("fulfil",
                "履约分",
                points.toPlainString() + " 分",
                minPoints.toPlainString() + " 分",
                points.compareTo(minPoints) >= 0));

        BigDecimal score = credit == null || credit.getCreditScore() == null
                ? creditProperties.getPriorMean() : credit.getCreditScore();
        BigDecimal minScore = creditProperties.getProviderMinCreditScore();
        gaps.add(new ProviderView.Gap("repute",
                "口碑分",
                score.toPlainString() + " 分",
                minScore.toPlainString() + " 分",
                score.compareTo(minScore) >= 0));

        int reviews = credit == null ? 0 : credit.getReviewCount();
        int orders = credit == null ? 0 : credit.getOrdersCompleted();
        boolean experienced = reviews >= creditProperties.getProviderMinReviews()
                || orders >= creditProperties.getProviderMinOrders();
        gaps.add(new ProviderView.Gap("experience",
                "有效评价或完成单量",
                reviews + " 条评价 / " + orders + " 单",
                creditProperties.getProviderMinReviews() + " 条评价或 "
                        + creditProperties.getProviderMinOrders() + " 单",
                experienced));
        return gaps;
    }

    // ---------------------------------------------------------------- 用户端

    /** 我的服务者状态。status 为 null 表示从未申请——前端据此决定「引导申请」还是「看进度」 */
    @Transactional(readOnly = true)
    public ProviderView me(Long userId) {
        User user = userRepository.findById(userId).orElseThrow(() -> new BizException("用户不存在"));
        UserCredit credit = creditRepository.findByUserId(userId).orElse(null);
        ServiceProvider provider = providerRepository.findByUserId(userId).orElse(null);
        return view(provider, user, credit);
    }

    /**
     * 提交申请。
     *
     * <p>顺序刻意是「先查状态、再算初筛、最后落库」：已通过或审核中的人重复点击，
     * 应该得到「你已经在审核中」，而不是一份新的缺口清单。
     */
    @Transactional
    public ProviderView apply(Long userId, ProviderApplyReq request) {
        User user = userRepository.findById(userId).orElseThrow(() -> new BizException("用户不存在"));
        ServiceProvider existing = providerRepository.findByUserId(userId).orElse(null);
        if (existing != null) {
            if (existing.getStatus() == ServiceProviderStatus.APPROVED) {
                throw new BizException("你已经是认证服务者，无需重复申请");
            }
            if (existing.getStatus() == ServiceProviderStatus.PENDING) {
                throw new BizException("申请正在审核中，请等待管理员处理");
            }
            if (existing.getStatus() == ServiceProviderStatus.SUSPENDED) {
                throw new BizException("服务者资格已被暂停，需管理员恢复后才能继续接单");
            }
        }
        UserCredit credit = creditRepository.findByUserId(userId).orElse(null);
        List<ProviderView.Gap> unmet = screeningGaps(user, credit).stream()
                .filter(gap -> !gap.met()).toList();
        if (!unmet.isEmpty()) {
            // 把缺口逐条说清：只说「不符合条件」，用户会反复提交同样的申请
            throw new BizException("还不满足开店条件：" + unmet.stream()
                    .map(gap -> gap.label() + "（当前 " + gap.current() + "，要求 " + gap.required() + "）")
                    .collect(Collectors.joining("；")));
        }

        ServiceProvider provider = existing == null ? new ServiceProvider() : existing;
        provider.setUserId(userId);
        provider.setStatus(ServiceProviderStatus.PENDING);
        provider.setShopName(trim(request.getShopName(), SHOP_NAME_MAX));
        provider.setShopIntro(trimToNull(request.getShopIntro(), SHOP_INTRO_MAX));
        provider.setApplyReason(trimToNull(request.getApplyReason(), 300));
        provider.setSnapshotCreditScore(credit == null ? creditProperties.getPriorMean() : nz(credit.getCreditScore()));
        provider.setSnapshotFulfilPoints(credit == null ? creditProperties.getResetBaseline() : nz(credit.getFulfilPoints()));
        provider.setSnapshotOrdersCompleted(credit == null ? 0 : credit.getOrdersCompleted());
        provider.setSnapshotReviewCount(credit == null ? 0 : credit.getReviewCount());
        provider.setAppliedAt(LocalDateTime.now());
        // 重新申请时清掉上一轮的审核痕迹：留着旧意见会让「这次为什么被拒」变成两段历史叠在一起
        provider.setReviewedAt(null);
        provider.setReviewerId(null);
        provider.setReviewComment(null);
        providerRepository.save(provider);
        return view(provider, user, credit);
    }

    /** 修改店铺资料。只有 APPROVED 能改：审核中改店名，会让审核员看的材料与最终挂牌的不一致 */
    @Transactional
    public ProviderView updateShop(Long userId, ProviderUpdateReq request) {
        ServiceProvider provider = providerRepository.findByUserId(userId)
                .orElseThrow(() -> new BizException("你还没有服务者店铺"));
        if (provider.getStatus() != ServiceProviderStatus.APPROVED) {
            throw new BizException("只有认证通过的服务者可以修改店铺资料");
        }
        provider.setShopName(trim(request.getShopName(), SHOP_NAME_MAX));
        provider.setShopIntro(trimToNull(request.getShopIntro(), SHOP_INTRO_MAX));
        provider.setCoverUrl(normalizeCover(request.getCoverUrl(), provider.getCoverUrl()));
        providerRepository.save(provider);
        User user = userRepository.findById(userId).orElse(null);
        return view(provider, user, creditRepository.findByUserId(userId).orElse(null));
    }

    /** 店铺主页。非 APPROVED 一律视同不存在：暂停期间店铺不该还能被逛、被下单 */
    @Transactional(readOnly = true)
    public StoreView store(Long userId) {
        ServiceProvider provider = providerRepository.findByUserId(userId)
                .filter(ServiceProvider::canPublish)
                .orElseThrow(() -> new BizException("该店铺不存在或未开放"));
        User user = userRepository.findById(userId).orElseThrow(() -> new BizException("用户不存在"));
        UserCredit credit = creditRepository.findByUserId(userId).orElse(null);

        List<TradePost> posts = postRepository.findByPublisherIdOrderByIdDesc(userId).stream()
                .filter(post -> post.getType() == PostType.SERVICE && post.getStatus() == PostStatus.OPEN)
                .toList();
        List<Long> postIds = posts.stream().map(TradePost::getId).toList();
        Map<Long, SlotView> nextSlots = slotService.nextSlotByPost(postIds);
        Map<Long, Integer> counts = slotService.bookableCountByPost(postIds);
        List<ServiceBrief> services = posts.stream()
                .map(post -> new ServiceBrief(post.getId(), post.getTitle(), post.getDescription(),
                        post.getCategory(), post.getPrice(), post.getImages(),
                        counts.getOrDefault(post.getId(), 0), nextSlots.get(post.getId()),
                        post.getCreatedAt(), ServiceBillingMode.of(post)))
                .toList();

        return new StoreView(summary(provider, user, credit), displayName(user), user.getAvatar(),
                user.getBio(), provider.getCoverUrl(), provider.getAppliedAt(), services.size(),
                credit == null ? 0 : credit.getOrdersCompleted(),
                credit == null ? 0 : credit.getReviewCount(), services);
    }

    // ---------------------------------------------------------------- 管理端

    @Transactional(readOnly = true)
    public ProviderAdminView.Page page(ServiceProviderStatus status, String keyword, int page) {
        int safePage = Math.max(0, page);
        String pattern = keyword == null || keyword.isBlank() ? null : keyword.trim();
        List<ServiceProvider> rows = providerRepository.search(status, pattern,
                PageRequest.of(safePage, ADMIN_PAGE_SIZE + 1));
        boolean hasNext = rows.size() > ADMIN_PAGE_SIZE;
        List<ServiceProvider> visible = hasNext ? rows.subList(0, ADMIN_PAGE_SIZE) : rows;
        List<ProviderAdminView> items = visible.stream().map(this::adminView).toList();
        return new ProviderAdminView.Page(items, safePage, hasNext,
                providerRepository.countByStatus(ServiceProviderStatus.PENDING));
    }

    @Transactional(readOnly = true)
    public ProviderAdminView detail(Long id) {
        return adminView(providerRepository.findById(id)
                .orElseThrow(() -> new BizException("服务者记录不存在")));
    }

    @Transactional
    public ProviderAdminView approve(Long adminId, Long id, String comment) {
        ServiceProvider provider = locked(id);
        if (provider.getStatus() == ServiceProviderStatus.APPROVED) {
            throw new BizException("该服务者已经是认证状态");
        }
        if (provider.getStatus() == ServiceProviderStatus.SUSPENDED) {
            throw new BizException("该服务者处于暂停状态，请使用「恢复资格」");
        }
        provider.setStatus(ServiceProviderStatus.APPROVED);
        stampReview(provider, adminId, comment, "审核通过");
        providerRepository.save(provider);
        auditService.record(adminId, "APPROVE_PROVIDER", "SERVICE_PROVIDER", id,
                provider.getShopName());
        notificationService.push(provider.getUserId(), NotificationTypes.PROVIDER_APPROVED,
                "你的服务者申请已通过，可以发布服务并设置档期了", id);
        return adminView(provider);
    }

    @Transactional
    public ProviderAdminView reject(Long adminId, Long id, String comment) {
        ServiceProvider provider = locked(id);
        if (provider.getStatus() != ServiceProviderStatus.PENDING) {
            throw new BizException("只有待审核的申请可以驳回");
        }
        String reason = comment == null ? "" : comment.strip();
        if (reason.isEmpty()) {
            // 驳回必须带理由：不写理由的驳回，用户只能一遍遍猜自己做错了什么
            throw new BizException("驳回必须填写审核意见，说明需要整改什么");
        }
        provider.setStatus(ServiceProviderStatus.REJECTED);
        stampReview(provider, adminId, reason, "审核驳回");
        providerRepository.save(provider);
        auditService.record(adminId, "REJECT_PROVIDER", "SERVICE_PROVIDER", id, reason);
        notificationService.push(provider.getUserId(), NotificationTypes.PROVIDER_REJECTED,
                "服务者申请未通过：" + reason, id);
        return adminView(provider);
    }

    /**
     * 暂停资格。
     *
     * <p>暂停会连在架服务一起下架——否则「资格被暂停但服务还能被买」，
     * 买家下单后才发现对方没有资格，纠纷就变成平台的。
     * 已成交订单不受影响：那些钱已经在托管或已结算，追溯会让账目变成两套规则。
     */
    @Transactional
    public ProviderAdminView suspend(Long adminId, Long id, String comment) {
        ServiceProvider provider = locked(id);
        if (provider.getStatus() != ServiceProviderStatus.APPROVED) {
            throw new BizException("只有认证通过的服务者可以暂停");
        }
        provider.setStatus(ServiceProviderStatus.SUSPENDED);
        stampReview(provider, adminId, comment, "暂停资格");
        providerRepository.save(provider);
        int closed = closeOpenServicePosts(provider.getUserId());
        slotService.closeOpenSlotsForProvider(provider.getUserId());
        auditService.record(adminId, "SUSPEND_PROVIDER", "SERVICE_PROVIDER", id,
                "暂停资格并下架 " + closed + " 个在架服务");
        notificationService.push(provider.getUserId(), NotificationTypes.PROVIDER_SUSPENDED,
                "你的服务者资格已被暂停" + (blank(provider.getReviewComment()) ? ""
                        : "：" + provider.getReviewComment()) + "。在架服务已下架，已成交订单不受影响。", id);
        return adminView(provider);
    }

    /** 恢复：只恢复资格，不自动重新上架服务——什么时候恢复营业该由服务者自己决定 */
    @Transactional
    public ProviderAdminView reinstate(Long adminId, Long id, String comment) {
        ServiceProvider provider = locked(id);
        if (provider.getStatus() != ServiceProviderStatus.SUSPENDED) {
            throw new BizException("只有被暂停的服务者可以恢复");
        }
        provider.setStatus(ServiceProviderStatus.APPROVED);
        stampReview(provider, adminId, comment, "恢复资格");
        providerRepository.save(provider);
        auditService.record(adminId, "REINSTATE_PROVIDER", "SERVICE_PROVIDER", id,
                provider.getShopName());
        notificationService.push(provider.getUserId(), NotificationTypes.PROVIDER_REINSTATED,
                "你的服务者资格已恢复，重新上架服务后即可继续接单", id);
        return adminView(provider);
    }

    // ---------------------------------------------------------------- 供交易域调用

    /** 发布服务前的闸门。文案要说清「你处于哪一步」，而不是只说「不允许」 */
    public void requireApproved(Long userId) {
        ServiceProvider provider = providerRepository.findByUserId(userId).orElse(null);
        if (provider == null) {
            throw new BizException("发布技能服务需要先申请成为校内服务者");
        }
        if (provider.getStatus() == ServiceProviderStatus.PENDING) {
            throw new BizException("服务者申请正在审核中，通过后即可发布服务");
        }
        if (provider.getStatus() == ServiceProviderStatus.REJECTED) {
            throw new BizException("服务者申请未通过"
                    + (blank(provider.getReviewComment()) ? "" : "：" + provider.getReviewComment())
                    + "。整改后可重新申请。");
        }
        if (provider.getStatus() == ServiceProviderStatus.SUSPENDED) {
            throw new BizException("服务者资格已被暂停，暂不能发布服务");
        }
    }

    public Optional<ServiceProvider> approvedOf(Long userId) {
        return providerRepository.findByUserId(userId).filter(ServiceProvider::canPublish);
    }

    /**
     * 批量取服务者摘要。
     *
     * <p>列表页要把「认证徽标 + 信用」画在每张卡片上，逐个查就是 N 次往返；
     * 一次拿完，缺记录的人就是「未认证」，而不是一个错误。
     */
    @Transactional(readOnly = true)
    public Map<Long, ProviderSummary> summariesOf(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = userIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, ServiceProvider> providers = providerRepository.findByUserIdIn(ids).stream()
                .collect(Collectors.toMap(ServiceProvider::getUserId, provider -> provider, (a, b) -> a));
        Map<Long, User> users = userRepository.findAllById(ids).stream()
                .collect(Collectors.toMap(User::getId, user -> user));
        Map<Long, UserCredit> credits = creditRepository.findByUserIdIn(ids).stream()
                .collect(Collectors.toMap(UserCredit::getUserId, credit -> credit, (a, b) -> a));
        Map<Long, ProviderSummary> result = new HashMap<>();
        for (Long id : ids) {
            ServiceProvider provider = providers.get(id);
            if (provider == null || !provider.canPublish()) {
                continue;
            }
            result.put(id, summary(provider, users.get(id), credits.get(id)));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public ProviderSummary summaryOf(Long userId) {
        ServiceProvider provider = approvedOf(userId).orElse(null);
        if (provider == null) {
            return null;
        }
        return summary(provider, userRepository.findById(userId).orElse(null),
                creditRepository.findByUserId(userId).orElse(null));
    }

    // ---------------------------------------------------------------- 内部

    private ProviderView view(ServiceProvider provider, User user, UserCredit credit) {
        List<ProviderView.Gap> gaps = screeningGaps(user, credit);
        boolean eligible = gaps.stream().allMatch(ProviderView.Gap::met);
        int openServices = 0;
        int bookableSlots = 0;
        if (provider != null) {
            List<Long> postIds = openServicePostIds(provider.getUserId());
            openServices = postIds.size();
            if (!postIds.isEmpty()) {
                bookableSlots = slotService.bookableCountByPost(postIds).values().stream()
                        .mapToInt(Integer::intValue).sum();
            }
        }
        return new ProviderView(
                provider == null ? null : provider.getId(),
                provider == null ? (user == null ? null : user.getId()) : provider.getUserId(),
                provider == null ? null : provider.getStatus().name(),
                provider == null ? null : provider.getShopName(),
                provider == null ? null : provider.getShopIntro(),
                provider == null ? null : provider.getCoverUrl(),
                provider == null ? null : provider.getApplyReason(),
                provider == null ? null : provider.getAppliedAt(),
                provider == null ? null : provider.getReviewedAt(),
                provider == null ? null : provider.getReviewComment(),
                credit == null ? creditProperties.getPriorMean() : nz(credit.getCreditScore()),
                credit == null ? creditProperties.getResetBaseline() : nz(credit.getFulfilPoints()),
                credit == null ? 0 : credit.getReviewCount(),
                credit == null ? 0 : credit.getOrdersCompleted(),
                eligible, gaps,
                provider != null && provider.canPublish(),
                openServices, bookableSlots);
    }

    private ProviderSummary summary(ServiceProvider provider, User user, UserCredit credit) {
        BigDecimal score = credit == null ? creditProperties.getPriorMean() : nz(credit.getCreditScore());
        int reviews = credit == null ? 0 : credit.getReviewCount();
        return new ProviderSummary(provider.getUserId(), provider.getShopName(), provider.getShopIntro(),
                provider.getStatus().name(), score, reviews >= creditProperties.getMinSample(),
                credit == null ? creditProperties.getResetBaseline() : nz(credit.getFulfilPoints()),
                reviews, credit == null ? 0 : credit.getOrdersCompleted(),
                credit == null ? null : credit.getOntimeRate());
    }

    private ProviderAdminView adminView(ServiceProvider provider) {
        User user = userRepository.findById(provider.getUserId()).orElse(null);
        UserCredit credit = creditRepository.findByUserId(provider.getUserId()).orElse(null);
        return new ProviderAdminView(
                provider.getId(), provider.getUserId(),
                user == null ? null : user.getUsername(),
                user == null ? null : user.getNickname(),
                user == null ? null : user.getAvatar(),
                provider.getStatus().name(),
                provider.getShopName(), provider.getShopIntro(), provider.getApplyReason(),
                nz(provider.getSnapshotCreditScore()), nz(provider.getSnapshotFulfilPoints()),
                provider.getSnapshotOrdersCompleted(), provider.getSnapshotReviewCount(),
                credit == null ? creditProperties.getPriorMean() : nz(credit.getCreditScore()),
                credit == null ? creditProperties.getResetBaseline() : nz(credit.getFulfilPoints()),
                credit == null ? 0 : credit.getOrdersCompleted(),
                credit == null ? 0 : credit.getReviewCount(),
                openServicePostIds(provider.getUserId()).size(),
                provider.getAppliedAt(), provider.getReviewedAt(),
                provider.getReviewerId(), provider.getReviewComment());
    }

    private ServiceProvider locked(Long id) {
        return providerRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new BizException("服务者记录不存在"));
    }

    private void stampReview(ServiceProvider provider, Long adminId, String comment, String fallback) {
        provider.setReviewedAt(LocalDateTime.now());
        provider.setReviewerId(adminId);
        provider.setReviewComment(blank(comment) ? fallback : comment.strip());
    }

    /** 该用户名下在架的服务帖 id */
    private List<Long> openServicePostIds(Long userId) {
        return postRepository.findByPublisherIdOrderByIdDesc(userId).stream()
                .filter(post -> post.getType() == PostType.SERVICE && post.getStatus() == PostStatus.OPEN)
                .map(TradePost::getId)
                .toList();
    }

    /** 暂停资格时下架在架服务，返回下架数量（写进审计与通知，便于事后核对） */
    private int closeOpenServicePosts(Long userId) {
        List<TradePost> posts = postRepository.findByPublisherIdOrderByIdDesc(userId).stream()
                .filter(post -> post.getType() == PostType.SERVICE && post.getStatus() == PostStatus.OPEN)
                .toList();
        for (TradePost post : posts) {
            post.setStatus(PostStatus.CLOSED);
            postRepository.save(post);
        }
        return posts.size();
    }

    private String displayName(User user) {
        if (user == null) {
            return "同学";
        }
        return blank(user.getNickname()) ? "同学 #" + user.getId() : user.getNickname();
    }

    private String trim(String value, int max) {
        String text = value == null ? "" : value.trim();
        if (text.isEmpty()) {
            throw new BizException("店铺名不能为空");
        }
        return text.length() > max ? text.substring(0, max) : text;
    }

    private String trimToNull(String value, int max) {
        if (blank(value)) {
            return null;
        }
        String text = value.trim();
        return text.length() > max ? text.substring(0, max) : text;
    }

    /**
     * 封面地址归一化。
     *
     * <p>三种输入语义不同：{@code null} 表示「这次没改」（老客户端不传该字段）、
     * 空串表示「恢复默认封面」、其余必须指向上传接口产出的平台内路径。
     * 只认 {@code /uploads/} 前缀并禁止 {@code ..} 与空格：封面是公开页面的大图，
     * 允许外部 URL 等于把店铺页做成任意图片的代理，允许 {@code ..} 则等于把上传目录当成文件系统入口。
     */
    private String normalizeCover(String requested, String current) {
        if (requested == null) {
            return current;
        }
        String text = requested.trim();
        if (text.isEmpty()) {
            return null;
        }
        if (!COVER_PATTERN.matcher(text).matches()) {
            throw new BizException("封面地址无效，请使用平台上传的图片");
        }
        return text;
    }

    private boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
