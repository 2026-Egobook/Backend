package com.example.egobook_be.domain.user.entity;

/**
 * 잉크 원장(ink_log) 기록 사유.
 * oncePerDay = true 인 사유는 사용자당 하루 한 번만 지급되는 보상이다.
 * InkLog 저장 시 reward_date가 채워지고, (user_id, reason, reward_date) 유니크 제약으로 DB가 중복 지급을 막는다.
 */
public enum InkLogType {
    FIRST_EMOTION_DIARY(true),
    FIRST_LETTER_WRITE(true),
    FIRST_LETTER_REPLY(true),
    FIRST_QUESTION_ANSWER(true),
    FIRST_PSYCHOLOGY_VIEW(true),
    LEVEL_UP(false),
    ATTENDANCE_REWARD(true),
    DAILY_MISSION_REWARD(false),
    WEEKLY_MISSION_REWARD(false),
    WATCH_AD(false),
    WEEKLY_UNLOCK(false),
    LETTER_COLOR_PURCHASE(false),
    // 능력치 보상 확인을 위한 기록
    FIRST_CONCERN_DIARY(true),
    FIRST_POSITIVE_DIARY(true),
    COUPON(false),
    // 상점 아이템 구매 차감 (기존에는 원장에 기록되지 않아 잔액과 원장을 대조할 수 없었음)
    ITEM_PURCHASE(false),
    // 원장 조정 전표: 원장 도입 이전의 차이(테스트용 수동 지급, 기록되지 않던 과거 구매 등)를 사유와 함께 원장에 반영
    LEDGER_ADJUSTMENT(false);

    private final boolean oncePerDay;

    InkLogType(boolean oncePerDay) {
        this.oncePerDay = oncePerDay;
    }

    public boolean isOncePerDay() {
        return oncePerDay;
    }
}
