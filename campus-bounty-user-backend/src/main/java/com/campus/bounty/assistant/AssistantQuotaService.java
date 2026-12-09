package com.campus.bounty.assistant;

import com.campus.bounty.common.BizException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 每日配额 + 同用户并发闸门，全部在内存里。
 *
 * <p>取舍写在明处：单实例部署够用，多实例会按实例各算一份配额。
 * 要跨实例共享得上 Redis 或网关限流——那是另一个复杂度，MVP 不做。
 *
 * <p>两个细节：
 * <ul>
 *   <li>配额<b>只在回答成功后</b>消耗。上游超时、空答案、配置错误都不扣次数，
 *       否则用户点两次「重试」就把今天的额度烧完了。</li>
 *   <li>并发闸门用「上一条还在回答」而不是排队：排队会让用户以为页面卡死，
 *       直接告诉他「上一条还在回答」更诚实。</li>
 * </ul>
 */
@Service
public class AssistantQuotaService {
    private final Map<Long, Counter> counters = new ConcurrentHashMap<>();
    private final Set<Long> inFlight = ConcurrentHashMap.newKeySet();
    private final AssistantProperties properties;
    private final Clock clock;

    @Autowired
    public AssistantQuotaService(AssistantProperties properties) {
        this(properties, Clock.systemDefaultZone());
    }

    /** 测试可注入固定时钟，跨日行为才测得出 */
    public AssistantQuotaService(AssistantProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
    }

    public int dailyLimit() {
        return Math.max(0, properties.getDailyQuota());
    }

    public int remainingToday(Long userId) {
        int limit = dailyLimit();
        Counter counter = counters.get(userId);
        if (counter == null || !counter.day.equals(today())) {
            return limit;
        }
        return Math.max(0, limit - counter.used.get());
    }

    /** 进入回答前调用。配额用完抛 42900，上一条未结束抛 42901 */
    public void acquire(Long userId) {
        if (remainingToday(userId) <= 0) {
            throw new BizException(42900, "今天的提问次数已用完，明天再来吧。");
        }
        if (!inFlight.add(userId)) {
            throw new BizException(42901, "上一条还在回答，请稍等几秒再发。");
        }
    }

    /** 必须在 finally 里调用，否则一次异常会让这个用户今天再也问不了问题 */
    public void release(Long userId) {
        inFlight.remove(userId);
    }

    public void consume(Long userId) {
        LocalDate today = today();
        Counter counter = counters.compute(userId, (key, existing) ->
                existing == null || !existing.day.equals(today) ? new Counter(today) : existing);
        counter.used.incrementAndGet();
    }

    /** 测试与本地重置用 */
    public void reset(Long userId) {
        counters.remove(userId);
        inFlight.remove(userId);
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private static final class Counter {
        private final LocalDate day;
        private final AtomicInteger used = new AtomicInteger();

        private Counter(LocalDate day) {
            this.day = day;
        }
    }
}
