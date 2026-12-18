package com.example.egobook_be.global.monitoring;

import com.example.egobook_be.domain.user.repository.InkLogRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

class InkLedgerReconciliationJobTest {

    @Test
    @DisplayName("대사 결과가 불일치 사용자 수 게이지로 노출된다 (대사 전 -1 → 대사 후 실제 값)")
    void reconcile_exposesMismatchGauge() {
        InkLogRepository repository = mock(InkLogRepository.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        InkLedgerReconciliationJob job = new InkLedgerReconciliationJob(repository, registry);

        assertThat(registry.get("egobook.ink.ledger.mismatch.users").gauge().value()).isEqualTo(-1.0);

        given(repository.countLedgerMismatchUsers()).willReturn(2L);
        job.reconcile();

        assertThat(registry.get("egobook.ink.ledger.mismatch.users").gauge().value()).isEqualTo(2.0);
        assertThat(registry.get("egobook.ink.ledger.last.check.timestamp").gauge().value()).isGreaterThan(0.0);
    }
}
