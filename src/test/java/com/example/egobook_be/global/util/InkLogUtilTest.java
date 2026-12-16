package com.example.egobook_be.global.util;

import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@ExtendWith(MockitoExtension.class)
class InkLogUtilTest {

    @Mock private UserRepository userRepository;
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
}
