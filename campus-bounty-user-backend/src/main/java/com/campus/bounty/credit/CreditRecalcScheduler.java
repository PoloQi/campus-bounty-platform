package com.campus.bounty.credit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 口碑分夜间重算，默认每天 02:40。
 *
 * <p>排在 01:05 履约分重置和 01:10 日终对账之后：三件事都跑在同一个调度线程池里，
 * 错开时间才能让日志对得上、对账先落定再动别的表。
 *
 * <p><b>方法上绝不能加 {@code @Transactional}</b>：那会把整轮扫描包进一个长事务，
 * 独占共享库 2 个连接里的 1 个，前台请求直接 connection-timeout。
 * 分页取 id，每页交给 {@link CreditRecalcService} 开自己的短事务。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class CreditRecalcScheduler {
    /** 一页 50 人：再大就会把上千条评价一次性拉进内存，再小则往返次数压不住 */
    private static final int PAGE_SIZE = 50;

    private final UserCreditRepository userCreditRepository;
    private final CreditRecalcService recalcService;

    @Scheduled(cron = "${app.credit.recalc-cron:0 40 2 * * *}")
    void nightlyRecalc() {
        int scanned = 0;
        int changed = 0;
        try {
            int page = 0;
            while (true) {
                List<Long> targets = userCreditRepository.findReviewedUserIds(PageRequest.of(page++, PAGE_SIZE));
                if (targets.isEmpty()) {
                    break;
                }
                changed += recalcService.recalcPage(targets);
                scanned += targets.size();
            }
            log.info("口碑分夜间重算完成 users={} updated={}", scanned, changed);
        } catch (RuntimeException error) {
            // 已完成的页不回滚：夜间任务可重入，下一轮会继续把剩下的人算完
            log.error("口碑分夜间重算中断 scanned={}", scanned, error);
        }
    }
}
