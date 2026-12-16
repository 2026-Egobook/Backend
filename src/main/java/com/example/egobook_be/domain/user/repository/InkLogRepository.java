package com.example.egobook_be.domain.user.repository;

import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface InkLogRepository extends JpaRepository<InkLog, Long> {
    int countByUser(User user);
    
    boolean existsByUserAndReasonAndCreatedAtAfter(User user, InkLogType reason, LocalDateTime startOfDay);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("DELETE FROM InkLog i WHERE i.user IN :users")
    void bulkDeleteByUserIn(@Param("users") List<User> users);

    @Query(value = """
    SELECT DATE_FORMAT(created_at, :format) AS period,
           COALESCE(SUM(amount), 0) AS amount
    FROM ink_log i
    WHERE created_at >= :start
      AND created_at < :end
      AND reason NOT IN ('WEEKLY_UNLOCK', 'LETTER_COLOR_PURCHASE', 'ITEM_PURCHASE')
    GROUP BY period
    ORDER BY period
    """, nativeQuery = true)
    List<InkStatAmount> sumIssued(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("format") String format
    );

    @Query(value = """
    SELECT DATE_FORMAT(created_at, :format) AS period,
           COALESCE(SUM(amount), 0) AS amount
    FROM ink_log
    WHERE created_at >= :start
      AND created_at < :end
      AND reason IN ('WEEKLY_UNLOCK', 'LETTER_COLOR_PURCHASE')
    GROUP BY period
    ORDER BY period
    """, nativeQuery = true)
    List<InkStatAmount> sumConsumed(
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end,
            @Param("format") String format
    );

    boolean existsByUserAndReasonAndCreatedAtBetween(User user, InkLogType reason, LocalDateTime createdAtAfter, LocalDateTime createdAtBefore);

    interface InkStatAmount {
        String getPeriod();
        Long getAmount();
    }
}