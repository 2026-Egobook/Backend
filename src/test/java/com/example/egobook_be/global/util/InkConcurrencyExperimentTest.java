package com.example.egobook_be.global.util;

import com.example.egobook_be.global.config.QueryDslConfig;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.enums.UserStatus;
import com.example.egobook_be.domain.user.repository.InkLogRepository;
import com.example.egobook_be.domain.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * [재현 실험] 실제 MySQL에서 같은 사용자에게 동시에 잉크 요청을 보내, 개선 전 방식과 개선 후 방식의 결과를 비교한다.
 *
 * 실험 1. 잔액 덮어쓰기(lost update)
 *   - 개선 전: 잠금 없이 "읽고 → 메모리에서 +1 → 저장" (기존 코드와 같은 방식)
 *   - 개선 후: InkLogUtil (행 잠금 후 최신 잔액 기준으로 +1, 원장 기록)
 *   - 측정: 기대 잔액 vs 실제 잔액, 원장 합계와의 일치 여부
 *
 * 실험 2. "오늘 첫 보상" 동시 요청 (check-then-act)
 *   - 개선 전: 잠금 없이 "오늘 받았나?" 확인 → 지급
 *   - 개선 후: 확인 전에 lockInkBalance로 잠금
 *   - 측정: 확인을 통과한 요청 수(= 유니크 제약이 없었다면 중복 지급 수), DB에 실제 남은 지급 기록 수
 *
 * 로컬 MySQL(application-local.yml)에 연결한다. 테스트용 사용자를 만들고 끝나면 지운다.
 * 실행: EGOBOOK_EXPERIMENT=true ./gradlew test --tests "*InkConcurrencyExperimentTest" -i | grep "실험 결과"
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("local")
@Import({InkLogUtil.class, QueryDslConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED) // 스레드마다 자기 트랜잭션을 커밋해야 하므로 테스트 전체 트랜잭션은 끈다
@EnabledIfEnvironmentVariable(named = "EGOBOOK_EXPERIMENT", matches = "true")
class InkConcurrencyExperimentTest {

    private static final int REQUESTS = 30;
    private static final int THREADS = 10;

    @Autowired private UserRepository userRepository;
    @Autowired private InkLogRepository inkLogRepository;
    @Autowired private InkLogUtil inkLogUtil;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private EntityManager entityManager;

    private TransactionTemplate tx;
    private TransactionTemplate readCommittedTx; // 개선 후 운영 코드(createDiary, createAnswer 등)와 같은 격리 수준
    private Long userId;

    @BeforeEach
    void createUser() {
        tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readCommittedTx = new TransactionTemplate(transactionManager);
        readCommittedTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        readCommittedTx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        userId = tx.execute(status -> userRepository.save(User.builder()
                .accountCode("INK" + UUID.randomUUID().toString().substring(0, 8))
                .nickname("잉크실험")
                .status(UserStatus.ACTIVE)
                .ink(0)
                .build()).getId());
    }

    @AfterEach
    void deleteUser() {
        tx.executeWithoutResult(status -> {
            entityManager.createQuery("delete from InkLog l where l.user.id = :id")
                    .setParameter("id", userId)
                    .executeUpdate();
            userRepository.deleteById(userId);
        });
    }

    /** REQUESTS개의 작업을 THREADS개 스레드에서 최대한 동시에 출발시킨다. */
    private List<Throwable> runConcurrently(Runnable task) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < REQUESTS; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                task.run();
                return null;
            }));
        }
        start.countDown();
        List<Throwable> errors = new ArrayList<>();
        for (Future<?> f : futures) {
            try {
                f.get(60, TimeUnit.SECONDS);
            } catch (Exception e) {
                errors.add(e.getCause() != null ? e.getCause() : e);
            }
        }
        pool.shutdown();
        return errors;
    }

    private int currentInk() {
        return tx.execute(status -> userRepository.findById(userId).orElseThrow().getInk());
    }

    private long ledgerSum() {
        return tx.execute(status -> {
            Number sum = (Number) entityManager
                    .createQuery("select coalesce(sum(l.amount), 0) from InkLog l where l.user.id = :id")
                    .setParameter("id", userId)
                    .getSingleResult();
            return sum.longValue();
        });
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("실험 1-개선 전: 잠금 없이 동시에 +1 하면 일부 지급이 사라진다")
    void lostUpdate_before() throws InterruptedException {
        runConcurrently(() -> tx.executeWithoutResult(status -> {
            User user = userRepository.findById(userId).orElseThrow();
            sleepQuietly(20); // 실제 서비스 로직 처리 시간
            user.addInk(1);   // 기존 방식: 메모리 값 +1 후 커밋 시 값 통째로 저장
        }));

        int ink = currentInk();
        System.out.printf("[실험 결과] 1-개선 전 | 요청 %d건, 기대 잔액 %d, 실제 잔액 %d → 사라진 지급 %d건%n",
                REQUESTS, REQUESTS, ink, REQUESTS - ink);
    }

    @Test
    @DisplayName("실험 1-개선 후: 행 잠금 후 지급하면 모든 지급이 반영되고 원장 합계와 잔액이 일치한다")
    void lostUpdate_after() throws InterruptedException {
        List<Throwable> errors = runConcurrently(() -> tx.executeWithoutResult(status -> {
            User user = userRepository.findById(userId).orElseThrow();
            sleepQuietly(20);
            inkLogRepository.save(inkLogUtil.addInkAndGetInkLog(user, 1, InkLogType.WATCH_AD));
        }));

        int ink = currentInk();
        long ledger = ledgerSum();
        System.out.printf("[실험 결과] 1-개선 후 | 요청 %d건, 기대 잔액 %d, 실제 잔액 %d, 원장 합계 %d, 오류 %d건%n",
                REQUESTS, REQUESTS, ink, ledger, errors.size());

        assertThat(errors).isEmpty();
        assertThat(ink).isEqualTo(REQUESTS);
        assertThat(ledger).isEqualTo(ink);
    }

    /** "오늘 이 보상을 받았나?" 확인 → 안 받았으면 지급. lockFirst=true면 확인 전에 잠근다. */
    private void firstRewardOfDay(boolean lockFirst, AtomicInteger passedCheck) {
        firstRewardOfDay(lockFirst ? readCommittedTx : tx, lockFirst, passedCheck);
    }

    private void firstRewardOfDay(TransactionTemplate template, boolean lockFirst, AtomicInteger passedCheck) {
        template.executeWithoutResult(status -> {
            User user = userRepository.findById(userId).orElseThrow();
            if (lockFirst) {
                inkLogUtil.lockInkBalance(user);
            }
            LocalDateTime start = LocalDate.now().atStartOfDay();
            LocalDateTime end = start.plusDays(1);
            boolean alreadyRewarded = inkLogRepository.existsByUserAndReasonAndCreatedAtBetween(
                    user, InkLogType.FIRST_QUESTION_ANSWER, start, end);
            if (alreadyRewarded) {
                return;
            }
            passedCheck.incrementAndGet();
            sleepQuietly(20);
            inkLogRepository.save(inkLogUtil.addInkAndGetInkLog(user, 1, InkLogType.FIRST_QUESTION_ANSWER));
        });
    }

    private long rewardRowsToday() {
        return tx.execute(status -> (Long) entityManager.createQuery(
                        "select count(l) from InkLog l where l.user.id = :id and l.reason = :reason")
                .setParameter("id", userId)
                .setParameter("reason", InkLogType.FIRST_QUESTION_ANSWER)
                .getSingleResult());
    }

    @Test
    @DisplayName("실험 2-개선 전: 잠금 없이 확인하면 여러 요청이 동시에 '아직 안 받음'으로 통과한다 (유니크 제약이 최후 방어)")
    void firstReward_before() throws InterruptedException {
        AtomicInteger passed = new AtomicInteger();
        List<Throwable> errors = runConcurrently(() -> firstRewardOfDay(false, passed));

        System.out.printf("[실험 결과] 2-개선 전 | 요청 %d건, 확인 통과 %d건(제약 없었다면 중복 지급), DB 지급 기록 %d건, DB에서 거부(유니크 제약 위반 등) %d건%n",
                REQUESTS, passed.get(), rewardRowsToday(), errors.size());

        assertThat(rewardRowsToday()).isEqualTo(1); // 제약 덕분에 기록은 1건
    }

    @Test
    @DisplayName("실험 2-개선 후: 확인 전에 잠그면 1건만 통과하고 거부되는 요청도 없다")
    void firstReward_after() throws InterruptedException {
        AtomicInteger passed = new AtomicInteger();
        List<Throwable> errors = runConcurrently(() -> firstRewardOfDay(true, passed));

        System.out.printf("[실험 결과] 2-개선 후 | 요청 %d건, 확인 통과 %d건, DB 지급 기록 %d건, 오류 %d건%n",
                REQUESTS, passed.get(), rewardRowsToday(), errors.size());

        assertThat(passed.get()).isEqualTo(1);
        assertThat(rewardRowsToday()).isEqualTo(1);
        assertThat(errors).isEmpty();
    }

    @Test
    @DisplayName("실험 2-중간 단계: 잠금은 걸었지만 MySQL 기본 격리수준(REPEATABLE READ)이면 여전히 여러 건이 통과한다")
    void firstReward_lockOnly_repeatableRead() throws InterruptedException {
        // 잠금 전에 User를 먼저 읽어 스냅샷이 생기므로, 잠금을 기다린 뒤에도 앞선 트랜잭션의 지급 기록이 안 보인다.
        AtomicInteger passed = new AtomicInteger();
        List<Throwable> errors = runConcurrently(() -> firstRewardOfDay(tx, true, passed));

        System.out.printf("[실험 결과] 2-잠금만(REPEATABLE READ) | 요청 %d건, 확인 통과 %d건, DB 지급 기록 %d건, DB에서 거부 %d건%n",
                REQUESTS, passed.get(), rewardRowsToday(), errors.size());
    }
}
