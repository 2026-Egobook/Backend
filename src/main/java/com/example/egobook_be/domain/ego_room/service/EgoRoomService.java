package com.example.egobook_be.domain.ego_room.service;

import com.example.egobook_be.domain.diary.entity.Diary;
import com.example.egobook_be.domain.diary.exception.DiaryErrorCode;
import com.example.egobook_be.domain.diary.repository.DiaryRepository;
import com.example.egobook_be.domain.ego_room.dto.*;
import com.example.egobook_be.domain.ego_room.entity.DailyPraise;
import com.example.egobook_be.domain.ego_room.entity.WeeklyCounsel;
import com.example.egobook_be.domain.ego_room.enums.CounselTone;
import com.example.egobook_be.domain.ego_room.enums.UnlockType;
import com.example.egobook_be.domain.ego_room.exception.EgoRoomErrorCode;
import com.example.egobook_be.domain.ego_room.repository.DailyPraiseRepository;
import com.example.egobook_be.domain.ego_room.repository.WeeklyCounselRepository;
import com.example.egobook_be.domain.notification.enums.NotificationType;
import com.example.egobook_be.domain.notification.service.NotificationService;
import com.example.egobook_be.domain.user.entity.*;
import com.example.egobook_be.domain.user.exception.UserErrorCode;
import com.example.egobook_be.domain.user.repository.InkLogRepository;
import com.example.egobook_be.domain.user.repository.UserRepository;
import com.example.egobook_be.global.exception.CustomException;
import com.example.egobook_be.global.exception.GlobalErrorCode;
import com.example.egobook_be.global.response.SliceResponse;
import com.example.egobook_be.global.util.InkLogUtil;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Slf4j
@RequiredArgsConstructor
public class EgoRoomService {

    private final DailyPraiseRepository dailyPraiseRepository;
    private final WeeklyCounselRepository weeklyCounselRepository;
    private final UserRepository userRepository;
    private final DailyPraiseAiService dailyPraiseAiService;
    private final WeeklyAnalysisAiService weeklyAnalysisAiService;
    private final DiaryRepository diaryRepository;
    private final InkLogRepository inkLogRepository;
    private final InkLogUtil inkLogUtil;
    private final NotificationService notificationService;

    @Transactional(readOnly = true)
    public Map<String, Boolean> getSettings(Long userId) {
        log.info("[EgoRoomService] getSettings Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("유저를 찾을 수 없습니다."));

        Map<String, Boolean> settings = new HashMap<>();
        settings.put("dailyPraiseEnabled", user.getDailyPraise());
        settings.put("weeklyAnalysisEnabled", user.getWeeklyAnalysisEnabled());

        log.info("[EgoRoomService] getSettings End - userId: {}", userId);
        return settings;
    }

    @Transactional
    public void updateDailyPraiseSetting(Long userId, Boolean enabled) {
        log.info("[EgoRoomService] updateDailyPraiseSetting Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("유저를 찾을 수 없습니다."));

        user.updateDailyPraiseEnabled(enabled);
        log.info("[EgoRoomService] updateDailyPraiseSetting End - userId: {}", userId);
    }

    @Transactional
    public void updateWeeklyAnalysisSetting(Long userId, Boolean enabled) {
        log.info("[EgoRoomService] updateWeeklyAnalysisSetting Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityNotFoundException("유저를 찾을 수 없습니다."));

        user.updateWeeklyAnalysisEnabled(enabled);
        log.info("[EgoRoomService] updateWeeklyAnalysisSetting End - userId: {}", userId);
    }

    @Transactional(readOnly = true)
    public SliceResponse<DailyPraiseSimpleItemDto> getDailyPraiseList(Long userId, int page, int size) {
        log.info("[EgoRoomService] getDailyPraiseList Start - userId: {}", userId);
        if (page<1){
            throw new CustomException(GlobalErrorCode.INVALID_SLICE_VALUE);
        }
        if (size<1 || size>100){
            throw new CustomException(GlobalErrorCode.INVALID_SIZE_VALUE);
        }

        Pageable pageable = PageRequest.of(
                page-1,
                size,
                Sort.by(Sort.Direction.DESC,"praiseDate")
        );

        Slice<DailyPraise> praiseSlice = dailyPraiseRepository.findAllByUserId(userId, pageable);

        log.info("[EgoRoomService] getDailyPraiseList End - userId: {}", userId);
        return SliceResponse.of(praiseSlice,praise->new DailyPraiseSimpleItemDto(
                praise.getId(),
                praise.getPraiseDate().toString(),
                praise.isRead()
        ));

    }

    @Transactional
    public DailyPraiseItemDto getDailyPraiseDetail(Long userId, LocalDate date) {
        log.info("[EgoRoomService] getDailyPraiseDetail Start - userId: {}", userId);
        DailyPraise praise = dailyPraiseRepository.findByUserIdAndPraiseDate(userId, date)
                .orElseThrow(() -> new CustomException(DiaryErrorCode.PRAISE_NOT_FOUND));
        User user = userRepository.findById(userId).orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
        List<RewardDto> rewards = new java.util.ArrayList<>();

        if (!praise.isRead()) {
            praise.markAsRead();

            Ability ability = user.getAbility();

            if (ability != null) {
                if (ability.getSelfEsteem() == null) {
                    ability.setSelfEsteem(new AbilityStat()); 
                }

                List<InkLog> inkLogs = new ArrayList<>();
                int earnedInk = ability.addSelfEsteem(1);
                // 자존감 레벨업했는지 여부 확인
                if(earnedInk == 1){
                    inkLogUtil.addInkLogToList(inkLogs, user, earnedInk, InkLogType.LEVEL_UP);
                    user.levelUp();
                }
                rewards.add(new RewardDto(
                        "SELF_ESTEEM",
                        1,
                        "칭찬서가 도착하여 자존감이 한 칸 상승했어요"
                ));
            }
        }

        log.info("[EgoRoomService] getDailyPraiseDetail End - userId: {}", userId);
        return new DailyPraiseItemDto(
                praise.getPraiseDate().toString(),
                praise.getContent(),
                praise.getCreatedAt().toString(),
                praise.isRead(),
                rewards
        );
    }

    @Transactional(readOnly = true)
    public SliceResponse<WeeklyCounselSimpleItemDto> getWeeklyCounselList(Long userId, int page, int size) {
        log.info("[EgoRoomService] getWeeklyCounselList Start - userId: {}", userId);
        if (page < 1) {
            throw new CustomException(GlobalErrorCode.INVALID_SLICE_VALUE);
        }
        if (size < 1 || size > 100) {
            throw new CustomException(GlobalErrorCode.INVALID_SIZE_VALUE);
        }

        Pageable pageable = PageRequest.of(
                page - 1,
                size,
                Sort.by(Sort.Direction.DESC, "startDate")
        );

        Slice<WeeklyCounsel> counselSlice = weeklyCounselRepository.findAllByUserId(userId, pageable);

        log.info("[EgoRoomService] getWeeklyCounselList End - userId: {}", userId);
        return SliceResponse.of(counselSlice, counsel -> new WeeklyCounselSimpleItemDto(
                counsel.getId(),
                counsel.getStartDate().toString(),
                counsel.getEndDate().toString(),
                counsel.isRead(),
                counsel.isLocked()
        ));
    }

    @Transactional
    public WeeklyCounselDetailResDto getWeeklyCounselDetail(Long userId, LocalDate startDate) {
        log.info("[EgoRoomService] getWeeklyCounselDetail Start - userId: {}", userId);
        WeeklyCounsel counsel = weeklyCounselRepository.findByUserIdAndStartDate(userId, startDate)
                .orElseThrow(() -> new CustomException(DiaryErrorCode.COUNSEL_NOT_FOUND));

        if (counsel.isLocked()) {
            return WeeklyCounselDetailResDto.builder()
                    .startDate(String.valueOf(counsel.getStartDate()))
                    .isLocked(true)
                    .build();
        }

        counsel.markAsRead();
        log.info("[EgoRoomService] getWeeklyCounselDetail End - userId: {}", userId);
        return WeeklyCounselDetailResDto.from(counsel, false);
    }

    @Transactional
    public CounselToneResDto updateNextWeekTone(Long userId, CounselTone toneStyle) {
        log.info("[EgoRoomService] updateNextWeekTone Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));

        user.updateCounselingTone(toneStyle);

        log.info("[EgoRoomService] updateNextWeekTone End - userId: {}", userId);
        return new CounselToneResDto(toneStyle);
    }



    // 일간 칭찬서 생성
    @Transactional
    public void createDailyPraise(Long userId, LocalDate date) {
        log.info("[EgoRoomService] createDailyPraise Start - userId: {}", userId);
        // 이미 존재하면 넘어감
        Optional<DailyPraise> existingPraise = dailyPraiseRepository.findByUserIdAndPraiseDate(userId, date);
        if (existingPraise.isPresent()) {
            log.info("이미 생성된 칭찬이 있어 스킵합니다. (유저: {}, 날짜: {})", userId, date);
            return;
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("유저를 찾을 수 없습니다. ID: " + userId));
        List<Diary> diaries = diaryRepository.findByUserIdAndDate(userId, date);

        //다이어리가 없으면 넘어감
        if (diaries.isEmpty()) return;

        // 일기 내용들을 하나로 묶기
        String combinedContent = diaries.stream()
                .map(Diary::getContent)
                .collect(Collectors.joining("\n"));


        String praiseContent = dailyPraiseAiService.getPraise(combinedContent);

        DailyPraise dailyPraise = DailyPraise.builder()
                .user(user)
                .praiseDate(date)
                .content(praiseContent)
                .build();

        dailyPraiseRepository.save(dailyPraise);

        // 일간 칭찬서 알림 생성
        try {
            notificationService.createNotification(
                    userId,
                    NotificationType.PRAISE,
                    dailyPraise.getId(),
                    dailyPraise.getPraiseDate().format(DateTimeFormatter.ofPattern("M.d"))
            );
        } catch (Exception e) {
            log.error("일간 칭찬서 도착 알림 생성 실패. UserId: {}, dailyPraiseId: {}",
                    userId, dailyPraise.getId(), e);
        }
        log.info("[EgoRoomService] createDailyPraise End - userId: {}", userId);
    }

    // ── 일간 칭찬서 재발송 (관리자 수동 재발송용) ─────────────────────────────
    // createDailyPraise와 동일한 로직, 중복 체크 없이 강제 재생성
    @Transactional
    public void resendDailyPraise(Long userId, LocalDate date) {
        log.info("[EgoRoomService] resendDailyPraise Start - userId: {}", userId);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("유저를 찾을 수 없습니다. ID: " + userId));
        List<Diary> diaries = diaryRepository.findByUserIdAndDate(userId, date);

        if (diaries.isEmpty()) return;

        String combinedContent = diaries.stream()
                .map(Diary::getContent)
                .collect(Collectors.joining("\n"));

        String praiseContent = dailyPraiseAiService.getPraise(combinedContent);

        DailyPraise dailyPraise = DailyPraise.builder()
                .user(user)
                .praiseDate(date)
                .content(praiseContent)
                .build();

        dailyPraiseRepository.save(dailyPraise);

        try {
            notificationService.createNotification(
                    userId,
                    NotificationType.PRAISE,
                    dailyPraise.getId(),
                    dailyPraise.getPraiseDate().format(DateTimeFormatter.ofPattern("M.d"))
            );
        } catch (Exception e) {
            log.error("일간 칭찬서 재발송 알림 생성 실패. UserId: {}, dailyPraiseId: {}",
                    userId, dailyPraise.getId(), e);
        }
        log.info("[EgoRoomService] resendDailyPraise End - userId: {}", userId);
    }

    // ── 주간 분석서 생성 (스케줄러용) ────────────────────────────────────────
    @Transactional
    public void createWeeklyAnalysis(Long userId, LocalDate startDate) {
        log.info("[EgoRoomService] createWeeklyAnalysis Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("유저를 찾을 수 없습니다."));

        if (weeklyCounselRepository.existsByUserIdAndStartDate(userId, startDate)) {
            return;
        }

        String lastSummary = weeklyCounselRepository
                .findTopByUserAndStartDateLessThanOrderByStartDateDesc(user, startDate)
                .map(WeeklyCounsel::getSummary)
                .orElse("첫 주 분석입니다. 이전 데이터가 없습니다.");

        String userTone = (user.getCounselingTone() != null) ? user.getCounselingTone().name() : "SOFT";

        LocalDate endDate = startDate.plusDays(6);

        List<Diary> diaries = diaryRepository.findByUserIdAndDateBetweenOrderByDateAsc(userId, startDate, endDate);
        if (diaries.isEmpty()) return;

        String formattedDiaries = diaries.stream()
                .collect(Collectors.groupingBy(
                        diary -> diary.getCreatedAt().toLocalDate(), // 날짜별로 그룹핑
                        TreeMap::new, // 날짜 순서대로 정렬
                        Collectors.mapping(diary -> {
                            String scoreInfo = (diary.getEmotionLevel() != null)
                                    ? String.format("[%d점/5점]", diary.getEmotionLevel())
                                    : "[점수 미기록]";

                            // 2. [점수] 내용 형식으로 반환
                            return String.format("%s %s", scoreInfo, diary.getContent());
                        }, Collectors.joining("\n- "))

                ))
                .entrySet().stream()
                .map(entry -> String.format("[%s]\n- %s", entry.getKey(), entry.getValue()))
                .collect(Collectors.joining("\n\n")); // 날짜별로 두 칸 띄우기


        WeeklyCounselResDto aiResponse = weeklyAnalysisAiService.getAnalysis(user.getNickname(), formattedDiaries, lastSummary, userTone);

        WeeklyCounsel counsel = WeeklyCounsel.builder()
                .user(user)
                .startDate(startDate)
                .endDate(endDate)
                .summary(aiResponse.summary())
                .praisePoints(aiResponse.praisePoints())
                .improvementPoints(aiResponse.improvementPoints())
                .managementAdvice(aiResponse.managementAdvice())
                .supportMessage(aiResponse.supportMessage())
                .build();

        weeklyCounselRepository.save(counsel);

        try {
            notificationService.createNotification(
                    userId,
                    NotificationType.REPORT,
                    counsel.getId()
            );
        } catch (Exception e) {
            log.error("주간 리포트 도착 알림 생성 실패. UserId: {}, CounselId: {}",
                    userId, counsel.getId(), e);
        }
        log.info("[EgoRoomService] createWeeklyAnalysis End - userId: {}", userId);
    }

    // ── 주간 분석서 재발송 (관리자 수동 재발송용) ─────────────────────────────
    // createWeeklyAnalysis와 동일한 로직, 중복 체크 없이 강제 재생성
    @Transactional
    public boolean resendWeeklyAnalysis(Long userId, LocalDate startDate) {
        log.info("[EgoRoomService] resendWeeklyAnalysis Start - userId: {}", userId);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("유저를 찾을 수 없습니다."));

        String lastSummary = weeklyCounselRepository
                .findTopByUserAndStartDateLessThanOrderByStartDateDesc(user, startDate)
                .map(WeeklyCounsel::getSummary)
                .orElse("첫 주 분석입니다. 이전 데이터가 없습니다.");

        String userTone = (user.getCounselingTone() != null) ? user.getCounselingTone().name() : "SOFT";

        LocalDate endDate = startDate.plusDays(6);

        List<Diary> diaries = diaryRepository.findByUserIdAndDateBetweenOrderByDateAsc(userId, startDate, endDate);
        if (diaries.isEmpty()) return false;

        String formattedDiaries = diaries.stream()
                .collect(Collectors.groupingBy(
                        diary -> diary.getCreatedAt().toLocalDate(),
                        TreeMap::new,
                        Collectors.mapping(diary -> {
                            String scoreInfo = (diary.getEmotionLevel() != null)
                                    ? String.format("[%d점/5점]", diary.getEmotionLevel())
                                    : "[점수 미기록]";
                            return String.format("%s %s", scoreInfo, diary.getContent());
                        }, Collectors.joining("\n- "))
                ))
                .entrySet().stream()
                .map(entry -> String.format("[%s]\n- %s", entry.getKey(), entry.getValue()))
                .collect(Collectors.joining("\n\n"));

        WeeklyCounselResDto aiResponse = weeklyAnalysisAiService.getAnalysis(
                user.getNickname(), formattedDiaries, lastSummary, userTone);

        WeeklyCounsel counsel = WeeklyCounsel.builder()
                .user(user)
                .startDate(startDate)
                .endDate(endDate)
                .summary(aiResponse.summary())
                .praisePoints(aiResponse.praisePoints())
                .improvementPoints(aiResponse.improvementPoints())
                .managementAdvice(aiResponse.managementAdvice())
                .supportMessage(aiResponse.supportMessage())
                .build();

        weeklyCounselRepository.save(counsel);

        try {
            notificationService.createNotification(
                    userId,
                    NotificationType.REPORT,
                    counsel.getId()
            );
        } catch (Exception e) {
            log.error("주간 리포트 재발송 알림 생성 실패. UserId: {}, CounselId: {}",
                    userId, counsel.getId(), e);
        }
        log.info("[EgoRoomService] resendWeeklyAnalysis End - userId: {}", userId);
        return true;
    }

    @Transactional
    public void unlockWeeklyCounsel(Long userId, LocalDate startDate, UnlockType type) {
        log.info("[EgoRoomService] unlockWeeklyCounsel Start - userId: {}", userId);
        WeeklyCounsel counsel = weeklyCounselRepository.findByUserIdAndStartDate(userId, startDate)
                .orElseThrow(() -> new CustomException(EgoRoomErrorCode.COUNSEL_NOT_FOUND));

        // 잉크 사용 시 처리
        if (type == UnlockType.INK) {
            User user = counsel.getUser();
            inkLogUtil.lockInkBalance(user); // 최신 잔액 기준으로 차감 (동시 변경 시 덮어쓰기 방지)
            user.useInk(10);
            // 잉크 로그 작성
            inkLogRepository.save(new InkLog(user, -10, InkLogType.WEEKLY_UNLOCK));
        }

        counsel.unlock(); // counsel.isLocked = false;
        log.info("[EgoRoomService] unlockWeeklyCounsel End - userId: {}", userId);
    }

    @Transactional(readOnly = true)
    public String getUserCounselTone(Long userId) {
        log.info("[EgoRoomService] getUserCounselTone Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
        CounselTone tone = user.getCounselingTone();
        log.info("[EgoRoomService] getUserCounselTone End - userId: {}", userId);
        return (tone != null) ? tone.name() : CounselTone.SOFT.name();
    }

}

