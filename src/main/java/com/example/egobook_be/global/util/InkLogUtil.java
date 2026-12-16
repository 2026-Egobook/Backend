package com.example.egobook_be.global.util;

import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@RequiredArgsConstructor
public class InkLogUtil {

    private final UserRepository userRepository;
    private final EntityManager entityManager;

    /**
     * 사용자 행을 잠그고(SELECT ... FOR UPDATE), 엔티티의 잉크 값을 DB의 최신 잔액으로 맞춘다.
     *
     * 왜 필요한가:
     * - 잉크 잔액은 "읽고 → 메모리에서 더하고 → 값을 통째로 저장"하는 방식이라, 같은 사용자의 잉크를 바꾸는 요청 두 개가
     *   동시에 들어오면 한쪽 변경이 사라질 수 있다(lost update).
     * - "오늘 보상을 받았는지" 확인한 뒤 지급하는 흐름은, 확인과 지급 사이에 같은 사용자의 다른 요청이 끼어들 수 있다.
     *
     * 이 메서드를 확인/지급 전에 호출하면 같은 사용자에 대한 잉크 처리가 트랜잭션 단위로 한 줄로 서고,
     * 잠금 이후의 확인은 앞선 트랜잭션이 커밋한 결과를 본다.
     * 같은 트랜잭션에서 여러 번 호출해도 된다(이미 잡은 잠금을 다시 잡을 뿐 대기하지 않는다).
     *
     * 반드시 트랜잭션 안에서 호출해야 한다. (트랜잭션 밖이면 잠금이 바로 풀린다)
     */
    public void lockInkBalance(User user) {
        Integer current = userRepository.findInkForUpdate(user.getId());
        user.syncInk(current);
        entityManager.flush();
    }

    // 해당 사용자의 잉크값을 증가시키고 전달받은 리스트에 InkLog를 남기는 함수
    public void addInkLogToList(List<InkLog> inkLogs, User user, Integer amount, InkLogType inkLogType) {
        lockInkBalance(user);
        user.addInk(amount);
        inkLogs.add(InkLog.builder()
                .user(user)
                .amount(amount)
                .reason(inkLogType)
                .build()
        );
    }

    /** 해당 사용자의 잉크를 증가시키고, InkLog를 만들어서 반환하는 함수 */
    public InkLog addInkAndGetInkLog(User user, Integer amount, InkLogType inkLogType) {
        lockInkBalance(user);
        user.addInk(amount);
        return InkLog.builder()
                .user(user)
                .amount(amount)
                .reason(inkLogType)
                .build();
    }
}
