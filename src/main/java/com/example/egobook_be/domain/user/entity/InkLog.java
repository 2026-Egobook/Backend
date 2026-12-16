package com.example.egobook_be.domain.user.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "ink_log",
        uniqueConstraints = {
                // 하루 1회 보상은 같은 사용자·사유·날짜로 두 번 기록될 수 없다 (reward_date가 NULL인 일반 거래는 제약 대상 아님)
                @UniqueConstraint(name = "uk_ink_log_once_per_day", columnNames = {"user_id", "reason", "reward_date"})
        })
@Getter
@Builder
@AllArgsConstructor
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InkLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = false)
    private Integer amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private InkLogType reason;

    @Column(name = "created_at", nullable = false)
    @Builder.Default
    private LocalDateTime createdAt = LocalDateTime.now();

    /** 하루 1회 보상의 지급 기준일. 그 외 거래는 NULL */
    @Column(name = "reward_date")
    private LocalDate rewardDate;

    public InkLog(User user, Integer amount, InkLogType reason) {
        this.user = user;
        this.amount = amount;
        this.reason = reason;
        this.createdAt = LocalDateTime.now();
    }

    @PrePersist
    void assignRewardDate() {
        if (reason != null && reason.isOncePerDay() && rewardDate == null) {
            rewardDate = (createdAt != null ? createdAt : LocalDateTime.now()).toLocalDate();
        }
    }
}
