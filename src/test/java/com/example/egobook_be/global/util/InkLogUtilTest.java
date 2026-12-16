package com.example.egobook_be.global.util;

import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.inOrder;

@ExtendWith(MockitoExtension.class)
class InkLogUtilTest {

    @Mock private UserRepository userRepository;
    @Mock private EntityManager entityManager;
    @InjectMocks private InkLogUtil inkLogUtil;

    @Test
    @DisplayName("지급 전 DB의 최신 잔액(잠금 조회)을 기준으로 더한다 - 메모리의 오래된 값에 더해 다른 변경을 덮어쓰지 않는다")
    void addInk_usesLockedLatestBalance() {
        // given: 이 트랜잭션이 User를 읽은 뒤(잔액 3) 다른 요청이 잉크를 바꿔 DB 잔액은 10이 된 상황
        User staleUser = User.builder().id(1L).ink(3).build();
        given(userRepository.findInkForUpdate(1L)).willReturn(10);
        List<InkLog> logs = new ArrayList<>();

        // when
        inkLogUtil.addInkLogToList(logs, staleUser, 1, InkLogType.FIRST_EMOTION_DIARY);

        // then: 3+1=4(다른 변경 유실)가 아니라 10+1=11
        assertThat(staleUser.getInk()).isEqualTo(11);
        assertThat(logs).hasSize(1);
        assertThat(logs.get(0).getAmount()).isEqualTo(1);
    }

    @Test
    @DisplayName("잠금 조회한 잔액으로 동기화한 직후 flush해서 변경 감지 기준을 최신 잔액으로 맞춘 뒤 증감한다")
    void lockInkBalance_flushesAfterSync() {
        // given: 처음 20을 읽었는데, 다른 요청이 10을 차감해 DB 잔액은 10인 상황
        User user = User.builder().id(1L).ink(20).build();
        given(userRepository.findInkForUpdate(1L)).willReturn(10);

        // when: 쿠폰 보상 +10 → 결과 20이 처음 읽은 값과 같아도 UPDATE가 생략되면 안 된다
        inkLogUtil.addInkAndGetInkLog(user, 10, InkLogType.COUPON);

        // then: 잠금 조회 → flush(기준 동기화) 순서로 실행되고, 최종 잔액은 10 + 10 = 20
        InOrder order = inOrder(userRepository, entityManager);
        order.verify(userRepository).findInkForUpdate(1L);
        order.verify(entityManager).flush();
        assertThat(user.getInk()).isEqualTo(20);
    }
}
