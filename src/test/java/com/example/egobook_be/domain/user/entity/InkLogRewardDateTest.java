package com.example.egobook_be.domain.user.entity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class InkLogRewardDateTest {

    @Test
    @DisplayName("하루 1회 보상은 저장 시 지급일(reward_date)이 채워져 DB 유니크 제약 대상이 된다")
    void oncePerDayReward_hasRewardDate() {
        InkLog log = InkLog.builder()
                .amount(1)
                .reason(InkLogType.FIRST_QUESTION_ANSWER)
                .createdAt(LocalDateTime.of(2026, 5, 17, 15, 51, 36))
                .build();

        log.assignRewardDate();

        assertThat(log.getRewardDate()).isEqualTo(LocalDate.of(2026, 5, 17));
    }

    @Test
    @DisplayName("광고 시청·구매처럼 하루 여러 번 생길 수 있는 거래는 지급일이 비어 있어 제약 대상이 아니다")
    void repeatableTransaction_hasNoRewardDate() {
        InkLog ad = InkLog.builder().amount(1).reason(InkLogType.WATCH_AD).build();
        InkLog purchase = InkLog.builder().amount(-50).reason(InkLogType.ITEM_PURCHASE).build();

        ad.assignRewardDate();
        purchase.assignRewardDate();

        assertThat(ad.getRewardDate()).isNull();
        assertThat(purchase.getRewardDate()).isNull();
    }
}
