package com.example.egobook_be.domain.diary.service;

import com.example.egobook_be.domain.diary.dto.*;
import com.example.egobook_be.domain.diary.entity.Diary;
import com.example.egobook_be.domain.diary.enums.DiaryType;
import com.example.egobook_be.domain.diary.enums.ExportFormat;
import com.example.egobook_be.domain.diary.enums.RewardType;
import com.example.egobook_be.domain.diary.exception.DiaryErrorCode;
import com.example.egobook_be.domain.diary.mapper.DiaryMapper;
import com.example.egobook_be.domain.diary.repository.DiaryRepository;
import com.example.egobook_be.domain.home.entity.Mission;
import com.example.egobook_be.domain.user.entity.Ability;
import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.repository.InkLogRepository;
import com.example.egobook_be.global.exception.CustomException;
import com.example.egobook_be.global.exception.GlobalErrorCode;
import com.example.egobook_be.global.response.SliceResponse;
import com.example.egobook_be.global.util.InkLogUtil;
import com.example.egobook_be.infra.s3.S3Service;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class DiaryService {

    private final DiaryRepository diaryRepository;
    private final InkLogRepository inkLogRepository;
    private final DiaryExportService diaryExportService;
    private final DiaryQueryService diaryQueryService;
    private final S3Service s3Service;
    private final InkLogUtil inkLogUtil;

    /** 감정 일기 생성 */
    // READ_COMMITTED: 잉크 잠금(lockInkBalance)을 얻은 뒤의 "오늘 보상 받았나?" 조회가, 앞서 같은 사용자의 보상을 커밋한
    // 트랜잭션 결과를 볼 수 있게 한다. MySQL 기본(REPEATABLE READ)은 트랜잭션의 첫 조회 시점 스냅샷을 계속 보므로,
    // 잠금 전에 User를 읽은 이 메서드에서는 잠금을 기다린 뒤에도 이미 지급된 기록이 보이지 않아 중복 지급될 수 있다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DiaryCreateResDto createDiary(Long userId, DiaryCreateReqDto dto) {
        log.info("[DiaryService] createDiary Start - userId: {}", userId);
        User user = diaryQueryService.getUserById(userId);
        Ability ability = diaryQueryService.getAbilityByUser(user);
        Mission userMission = diaryQueryService.getMissionByUser(user);

        // DiaryCreateReqDto 검증
        verifyDiaryReqDto(dto.type(), dto.emotionLevel(), dto.content());

        if (dto.date().isAfter(LocalDate.now())) {
            throw new CustomException(DiaryErrorCode.INVALID_DIARY_DATE);
        }

        // 일기 작성 가능 여부
        if (diaryRepository.countByUserAndDate(user, dto.date()) >= 48) {
            throw new CustomException(DiaryErrorCode.DIARY_DAILY_LIMIT_EXCEEDED);
        }

        // "오늘 첫 보상" 확인 전에 사용자 잉크를 잠근다. 동시에 들어온 같은 사용자의 요청은 이 트랜잭션이 끝난 뒤
        // 확인을 진행하므로, 둘 다 "아직 안 받음"으로 판단해 중복 지급하는 일이 없다.
        inkLogUtil.lockInkBalance(user);

        LocalDateTime startOfToday = LocalDate.now().atStartOfDay();
        LocalDateTime endOfToday = LocalDate.now().atTime(LocalTime.MAX);

        // 오늘 첫 일기 작성 여부
        boolean isFirstDiaryToday = !inkLogRepository.existsByUserAndReasonAndCreatedAtBetween(
                user, InkLogType.FIRST_EMOTION_DIARY, startOfToday, endOfToday
        );

        // 오늘 첫 고민(CONCERN) 일기 작성 여부
        boolean isFirstConcernToday =
                dto.type().contains(DiaryType.CONCERN) &&
                        !inkLogRepository.existsByUserAndReasonAndCreatedAtBetween(
                                user, InkLogType.FIRST_CONCERN_DIARY, startOfToday, endOfToday
                        );

        // 오늘 첫 칭찬(PRAISE) 또는 감사(GRATITUDE) 작성 여부
        boolean isFirstPositiveToday =
                (dto.type().contains(DiaryType.PRAISE) || dto.type().contains(DiaryType.GRATITUDE)) &&
                        !inkLogRepository.existsByUserAndReasonAndCreatedAtBetween(
                                user, InkLogType.FIRST_POSITIVE_DIARY, startOfToday, endOfToday
                        );

        LocalDateTime writtenAt = LocalDateTime.now();

        Diary diary = diaryRepository.save(Diary.builder()
                .user(user)
                .date(dto.date())
                .type(dto.type())
                .content(dto.content())
                .emotionLevel(dto.emotionLevel())
                .writtenAt(writtenAt)
                .build());

        log.info("[DiaryService] createDiary End - userId: {}", userId);
        // Reward 객체들 생성 후 DiaryCreateResDto 반환
        return DiaryMapper.toDiaryCreateDto(diary, getRewards(user, ability, userMission, isFirstDiaryToday, isFirstConcernToday, isFirstPositiveToday, dto.type()));
    }

    /** 조건에 따라 잉크, 능력치 부여 & 미션 갱신을 수행한 뒤 Reward 객체들을 생성하는 함수 */
    private List<DiaryCreateResDto.RewardResDto> getRewards(User user, Ability ability, Mission userMission, boolean isFirstDiaryToday, boolean isFirstConcernToday, boolean isFirstPositiveToday, Set<DiaryType> diaryTypes) {
        List<DiaryCreateResDto.RewardResDto> rewards = new ArrayList<>();
        List<InkLog> inkLogs = new ArrayList<>();
        /*
         * 1. 오늘 처음 감정 일기를 작성한 경우
         * - 잉크 +1
         * - 잉크 로그 추가
         * - 일일 미션 상태 업데이트
         */
        if (isFirstDiaryToday) {
            inkLogUtil.addInkLogToList(inkLogs, user, 1, InkLogType.FIRST_EMOTION_DIARY); // 사용자에게 잉크 추가 & 잉크 로그 추가해주는 함수
            rewards.add(new DiaryCreateResDto.RewardResDto(
                    RewardType.INK, 1, "잉크를 1 획득했어요"
            ));
            /*
             * 1-1. 만약 이번이 처음 일일 미션을 수행한 경우일 때
             * - 잉크 +1
             * - 잉크 로그 추가
             * - reward 객체 추가
             */
            if(userMission.updateDailyDiaryMissionStatus(true)){
                inkLogUtil.addInkLogToList(inkLogs, user, 1, InkLogType.DAILY_MISSION_REWARD);
                rewards.add(new DiaryCreateResDto.RewardResDto(
                        RewardType.INK, 1, "일일 미션 성공으로 잉크를 1 획득했어요"
                ));
                /*
                 * 1-2. 만약 오늘이 일일 미션을 7일째 완료한 날인 경우
                 * - 잉크 +2
                 * - 잉크 로그 추가
                 * - reward 객체 추가
                 */
                if(userMission.isWeeklyMissionCompleted()){
                    inkLogUtil.addInkLogToList(inkLogs, user, 2, InkLogType.WEEKLY_MISSION_REWARD);
                    rewards.add(new DiaryCreateResDto.RewardResDto(
                            RewardType.INK, 2, "주간 미션 성공으로 잉크를 추가로 2 획득했어요"
                    ));
                }
            }
        }

        /*
         * 2. 오늘 처음 고민 일기를 작성한 경우
         * - 감정조절 +1 Score
         * - 감정조절 레벨이 올랐으면 잉크 +1
         */
        if (isFirstConcernToday) {
            inkLogUtil.addInkLogToList(inkLogs, user, 0, InkLogType.FIRST_CONCERN_DIARY);
            int earnedInk = ability.addEmotionRegulation(1); // 감정 조절 Score를 증가시켰을 때, 사용자가 레벨업한 경우 earnedInk의 값은 1이다
            rewards.add(new DiaryCreateResDto.RewardResDto(
                    RewardType.EMOTION_REGULATION, 1, "고민 일기를 작성하여 감정조절 스코어가 상승했어요"
            ));
            // 2-1. 감정 조절 레벨이 올랐는지 확인
            if(earnedInk == 1){
                inkLogUtil.addInkLogToList(inkLogs, user, earnedInk, InkLogType.LEVEL_UP);
                user.levelUp();
                rewards.add(new DiaryCreateResDto.RewardResDto(
                        RewardType.INK, earnedInk, "[감정 조절 레벨업] 잉크를 추가로 1 획득했어요"+"(현재 감정 조절 레벨: " + ability.getEmotionRegulation() + ")"
                ));
            }
        }

        /*
         * 3. 오늘 처음 감사/칭찬 일기를 작성한 경우
         * - 긍정사고 +1칸
         * - 긍정 사고의 레벨이 올랐으면 잉크 +1
         */
        if (isFirstPositiveToday) {
            inkLogUtil.addInkLogToList(inkLogs, user, 0, InkLogType.FIRST_POSITIVE_DIARY);
            int amount = 1;
            int earnedInk = ability.addPositiveThinking(amount);
            if (diaryTypes.contains(DiaryType.PRAISE)) {
                rewards.add(new DiaryCreateResDto.RewardResDto(
                        RewardType.POSITIVE_THINKING, amount, "오늘 첫 칭찬 일기를 작성하여 긍정적 사고 스코어가 상승했어요"
                ));
                amount = 0;
            }
            if (diaryTypes.contains(DiaryType.GRATITUDE)) {
                rewards.add(new DiaryCreateResDto.RewardResDto(
                        RewardType.POSITIVE_THINKING, amount, "오늘 첫 감사 일기를 작성하여 긍정적 사고 스코어가 상승했어요"
                ));
            }
            // 3-1. 긍정 사고의 레벨이 올랐는지 확인
            if(earnedInk == 1){
                inkLogUtil.addInkLogToList(inkLogs, user, earnedInk, InkLogType.LEVEL_UP);
                user.levelUp();
                rewards.add(new DiaryCreateResDto.RewardResDto(
                        RewardType.INK, earnedInk, "[긍정 사고 레벨업] 잉크를 추가로 1 획득했어요"+"(현재 긍정 사고 레벨: " + ability.getPositiveThinking() + ")"
                ));
            }
        }

        // 지금까지의 과정에서 생성된 InkLog들 일괄 저장
        inkLogRepository.saveAll(inkLogs);
        return rewards;
    }

    /** 감정 일기 상세 조회 */
    public DiaryResDto getDiary(Long userId, Long diaryId) {

        Diary diary = diaryQueryService.getDiaryWithAuth(userId, diaryId);

        return DiaryMapper.toDiaryDto(diary);
    }

    /** 감정 일기 수정 */
    @Transactional
    public DiaryResDto updateDiary(Long userId, Long diaryId, DiaryUpdateReqDto dto) {
        log.info("[DiaryService] updateDiary Start - userId: {}", userId);

        Diary diary = diaryQueryService.getDiaryWithAuth(userId, diaryId);

        verifyDiaryReqDto(dto.type(), dto.emotionLevel(), dto.content());

        diary.update(dto.content(), dto.type(), dto.emotionLevel());
        diaryRepository.save(diary);

        log.info("[DiaryService] updateDiary End - userId: {}", userId);
        return DiaryMapper.toDiaryDto(diary);
    }

    /** 감정 일기 삭제 */
    @Transactional
    public DiaryDeleteResDto deleteDiary(Long userId, Long diaryId) {
        log.info("[DiaryService] deleteDiary Start - userId: {}", userId);

        Diary diary = diaryQueryService.getDiaryWithAuth(userId, diaryId);

        diaryRepository.delete(diary);

        log.info("[DiaryService] deleteDiary End - userId: {}", userId);
        return DiaryMapper.toDiaryDeleteDto(true);
    }

    /** 날짜별 감정 일기 목록 조회 (type 필터링) */
    @Transactional(readOnly = true)
    public DiaryListResDto getDiaries(Long userId, LocalDate date, DiaryType type, int page, int size) {
        log.info("[DiaryService] getDiaries Start - userId: {}", userId);

        User user = diaryQueryService.getUserById(userId);

        if (page < 1) {
            throw new CustomException(GlobalErrorCode.INVALID_SLICE_VALUE);
        }

        if (size < 1 || size > 100) {
            throw new CustomException(GlobalErrorCode.INVALID_SIZE_VALUE);
        }

        Pageable pageable = PageRequest.of(
                page - 1,
                size,
                Sort.by(Sort.Direction.DESC, "writtenAt")
        );

        Slice<Diary> slice = diaryRepository.findAllByUserAndTypeAndDate(
                user,
                type,
                date,
                pageable
        );

        SliceResponse<DiaryResDto> diaries = SliceResponse.of(slice, DiaryMapper::toDiaryDto);

        // 선택 날짜 일기 개수
        int dailyCount = diaryRepository.countByUserAndDate(user, date);

        log.info("[DiaryService] getDiaries End - userId: {}", userId);
        return DiaryMapper.toDiaryListDto(diaries, dailyCount);
    }

    /** 감정 일기 달력 */
    @Transactional(readOnly = true)
    public DiaryCalendarResDto getDiaryCalendar(Long userId, YearMonth month) {
        log.info("[DiaryService] getDiaryCalendar Start - userId: {}", userId);
        User user = diaryQueryService.getUserById(userId);

        LocalDate startOfMonth = month.atDay(1);
        LocalDate endOfMonth = month.atEndOfMonth();

        List<DiaryRepository.DailyEmotionCount> dailyEmotions =
                diaryRepository.findDailyEmotions(user, startOfMonth, endOfMonth);

        log.info("[DiaryService] getDiaryCalendar End - userId: {}", userId);
        return DiaryMapper.toDiaryCalendarDto(month, dailyEmotions);
    }

    /** 감정 일기 내보내기 */
    public DiaryExportResDto exportDiaries(Long userId, DiaryExportReqDto dto) {

        User user = diaryQueryService.getUserById(userId);
        List<Diary> diaries = diaryQueryService.getDiariesByDate(user, dto.startDate(), dto.endDate());

        if (diaries.isEmpty()) {
            throw new CustomException(DiaryErrorCode.NO_DIARY_TO_EXPORT);
        }

        // 파일 생성
        byte[] fileContent;
        String fileName;
        String contentType;

        if (dto.format() == ExportFormat.PDF) {
            fileContent = diaryExportService.generatePdf(diaries);
            fileName = String.format("에고북_%s.pdf", LocalDate.now());
            contentType = "application/pdf";
        } else {
            fileContent = diaryExportService.generateText(diaries);
            fileName = String.format("에고북_%s.txt", LocalDate.now());
            contentType = "text/plain";
        }

        // S3 업로드 (임시 파일, 24시간 후 만료)
        String s3Key = String.format("diary-exports/%d/%s", userId, fileName);
        String fileUrl = s3Service.uploadTemporaryFile(s3Key, fileContent, contentType);

        // 만료 시간 설정 (24시간)
        LocalDateTime expiresAt = LocalDateTime.now().plusHours(24);

        return DiaryMapper.toDiaryExportDto(
                fileUrl, expiresAt, dto.format(), dto.startDate(), dto.endDate()
        );
    }

    private void verifyDiaryReqDto(Set<DiaryType> type, Integer emotionLevel, String content){
        // 일기 타입 선택 검증
        if (type == null || type.isEmpty()) {
            throw new CustomException(DiaryErrorCode.DIARY_TYPE_REQUIRED);
        }

        // '감정(EMOTION)' 일기 감정 레벨 검증
        if (type.contains(DiaryType.EMOTION)) {
            if (emotionLevel == null) {
                throw new CustomException(DiaryErrorCode.DIARY_EMOTION_LEVEL_REQUIRED);
            }

            if (emotionLevel < 1 || emotionLevel > 5) {
                throw new CustomException(DiaryErrorCode.DIARY_EMOTION_LEVEL_INVALID);
            }
        } else if (emotionLevel != null) {
            throw new CustomException(DiaryErrorCode.DIARY_EMOTION_LEVEL_NOT_ALLOWED);
        }

        // 일기 400자 이하 검증
        if (content != null && content.length() > 400) {
            throw new CustomException(DiaryErrorCode.DIARY_TEXT_LIMIT_EXCEEDED);
        }
    }
}
