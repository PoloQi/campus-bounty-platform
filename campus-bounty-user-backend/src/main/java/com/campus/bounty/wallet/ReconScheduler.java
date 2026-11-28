package com.campus.bounty.wallet;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * 日终对账任务，默认每天 01:10 跑前一天的账。
 *
 * <p>用 {@code app.recon.cron} 可覆盖；测试和演示时直接调管理端接口即可，不必等定时器。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class ReconScheduler {
    private final ReconService reconService;

    @Scheduled(cron = "${app.recon.cron:0 10 1 * * *}")
    void dailyRecon() {
        LocalDate bizDate = LocalDate.now().minusDays(1);
        try {
            reconService.run(bizDate);
        } catch (RuntimeException error) {
            // 对账失败本身要留痕，但不能让异常冒出去打断调度线程
            log.error("日终对账执行失败 date={}", bizDate, error);
        }
    }
}
