package com.example.egobook_be.global.monitoring;

import com.example.egobook_be.domain.user.repository.InkLogRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 잉크 원장 자동 대사.
 *
 * 1분마다 "잔액 ≠ 원장 합계"인 사용자 수를 계산해 메트릭으로 내보낸다.
 * - egobook_ink_ledger_mismatch_users : 불일치 사용자 수 (정상이면 0, 아직 대사 전이면 -1)
 * - egobook_ink_ledger_last_check_timestamp : 마지막 대사 시각 (epoch 초). 값이 멈추면 대사 작업 자체가 멈춘 것
 *
 * 모든 잉크 변경은 원장을 거치므로(상점 구매 포함), 0이 아니면 원장을 거치지 않은 변경(DB 직접 수정 등)이나
 * 동시성 버그가 생긴 것이다. Grafana 알림이 이 값을 보고 운영자에게 알린다.
 */
@Slf4j
@Component
public class InkLedgerReconciliationJob {

    private final InkLogRepository inkLogRepository;
    private final AtomicLong mismatchUsers = new AtomicLong(-1);
    private final AtomicLong lastCheckedEpochSeconds = new AtomicLong(0);

    public InkLedgerReconciliationJob(InkLogRepository inkLogRepository, MeterRegistry meterRegistry) {
        this.inkLogRepository = inkLogRepository;
        Gauge.builder("egobook.ink.ledger.mismatch.users", mismatchUsers, AtomicLong::get)
                .description("잉크 잔액과 원장 합계가 다른 사용자 수 (정상: 0)")
                .register(meterRegistry);
        Gauge.builder("egobook.ink.ledger.last.check.timestamp", lastCheckedEpochSeconds, AtomicLong::get)
                .description("마지막 원장 대사 시각 (epoch seconds)")
                .register(meterRegistry);
    }

    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    @SchedulerLock(name = "inkLedgerReconciliation", lockAtMostFor = "PT50S")
    public void reconcile() {
        long count = inkLogRepository.countLedgerMismatchUsers();
        mismatchUsers.set(count);
        lastCheckedEpochSeconds.set(Instant.now().getEpochSecond());
        if (count > 0) {
            log.warn("[원장 대사] 잔액과 원장 합계가 다른 사용자 {}명", count);
        }
    }

    long currentMismatchUsers() {
        return mismatchUsers.get();
    }
}
