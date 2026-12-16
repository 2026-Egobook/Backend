package com.example.egobook_be.domain.question.service;

import com.example.egobook_be.domain.friend.repository.FriendRepository;
import com.example.egobook_be.domain.home.entity.Mission;
import com.example.egobook_be.domain.home.repository.MissionRepository;
import com.example.egobook_be.domain.question.dto.*;
import com.example.egobook_be.domain.question.entity.QuestionAnswer;
import com.example.egobook_be.domain.question.entity.TodayQuestion;
import com.example.egobook_be.domain.question.enums.AnswerVisibility;
import com.example.egobook_be.domain.question.exception.QuestionErrorCode;
import com.example.egobook_be.domain.question.mapper.MyAnswerHistoryMapper;
import com.example.egobook_be.domain.question.mapper.PublicAnswerMapper;
import com.example.egobook_be.domain.moderation.entity.ModerationReportArchive;
import com.example.egobook_be.domain.moderation.entity.ReportStrike;
import com.example.egobook_be.domain.moderation.repository.ModerationReportArchiveRepository;
import com.example.egobook_be.domain.question.entity.AnswerReport;
import com.example.egobook_be.domain.question.repository.AnswerEmpathyRepository;
import com.example.egobook_be.domain.question.repository.AnswerReportRepository;
import com.example.egobook_be.domain.question.repository.QuestionAnswerRepository;
import com.example.egobook_be.domain.question.repository.TodayQuestionRepository;
import com.example.egobook_be.domain.user.entity.Ability;
import com.example.egobook_be.domain.user.entity.InkLog;
import com.example.egobook_be.domain.user.entity.InkLogType;
import com.example.egobook_be.domain.user.entity.User;
import com.example.egobook_be.domain.user.exception.UserErrorCode;
import com.example.egobook_be.domain.user.repository.AbilityRepository;
import com.example.egobook_be.domain.user.repository.InkLogRepository;
import com.example.egobook_be.domain.user.repository.UserRepository;
import com.example.egobook_be.domain.restriction.service.RestrictionGuardService;
import com.example.egobook_be.global.exception.CustomException;
import com.example.egobook_be.global.response.SliceResponse;
import com.example.egobook_be.global.util.InkLogUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TodayQuestionService {

    private final TodayQuestionRepository todayQuestionRepository;
    private final QuestionAnswerRepository questionAnswerRepository;
    private final AnswerEmpathyRepository answerEmpathyRepository;
    private final AnswerReportRepository answerReportRepository;
    private final ModerationReportArchiveRepository archiveRepository;
    private final MissionRepository missionRepository;
    private final UserRepository userRepository;
    private final InkLogRepository inkLogRepository;
    private final AbilityRepository abilityRepository;
    private final FriendRepository friendRepository;
    private final InkLogUtil inkLogUtil;
    private final RestrictionGuardService restrictionGuardService;

    /** 오늘의 질문 조회 **/
    @Transactional(readOnly = true)
    public TodayQuestionResDto getTodayQuestion(Long userId) {
        log.info("[TodayQuestionService] getTodayQuestion Start - userId: {}", userId);

        TodayQuestion question = todayQuestionRepository
                .findByQuestionDateAndDeletedAtIsNull(LocalDate.now())
                .orElseThrow(() ->
                        new CustomException(QuestionErrorCode.TODAY_QUESTION_NOT_FOUND)
                );

        boolean answered = false;
        boolean marketingEnabled = false;
        MyTodayAnswerResDto myAnswer = null;

        if (userId != null) {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
            marketingEnabled = Boolean.TRUE.equals(user.getMarketingEnabled());

            Optional<QuestionAnswer> answerOpt =
                    questionAnswerRepository.findByUserIdAndQuestionIdWithQuestion(
                            userId,
                            question.getId()
                    );

            if (answerOpt.isPresent()) {
                answered = true;
                QuestionAnswer answer = answerOpt.get();

                myAnswer = MyTodayAnswerResDto.builder()
                        .answerId(answer.getId())
                        .content(answer.getContent())
                        .visibility(answer.getVisibility())
                        .answeredAt(answer.getCreatedAt())
                        .build();
            }
        }

        log.info("[TodayQuestionService] getTodayQuestion End - userId: {}", userId);
        return TodayQuestionResDto.builder()
                .questionId(question.getId())
                .content(question.getContent())
                .date(question.getQuestionDate())
                .answered(answered)
                .marketingEnabled(marketingEnabled)
                .myAnswer(myAnswer)
                .build();
    }

    /** 답변 작성 **/
    // READ_COMMITTED: 잉크 잠금(lockInkBalance)을 얻은 뒤의 "오늘 보상 받았나?" 조회가, 앞서 같은 사용자의 보상을 커밋한
    // 트랜잭션 결과를 볼 수 있게 한다. MySQL 기본(REPEATABLE READ)은 트랜잭션의 첫 조회 시점 스냅샷을 계속 보므로,
    // 잠금 전에 User를 읽은 이 메서드에서는 잠금을 기다린 뒤에도 이미 지급된 기록이 보이지 않아 중복 지급될 수 있다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void createAnswer(Long userId, AnswerCreateReqDto reqDto) {
        log.info("[TodayQuestionService] createAnswer Start - userId: {}", userId);
        // 1. User, Mission, Ability 객체 가져오기
        User user = userRepository.findById(userId).orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
        Mission userMission = missionRepository.findByUser(user).orElseThrow(() -> new CustomException(UserErrorCode.MISSION_NOT_FOUND));
        Ability userAbility = abilityRepository.findByUser(user).orElseThrow(() -> new CustomException(UserErrorCode.ABILITY_NOT_FOUND));

        TodayQuestion todayQuestion = todayQuestionRepository
                .findByQuestionDateAndDeletedAtIsNull(LocalDate.now())
                .orElseThrow(() ->
                        new CustomException(QuestionErrorCode.TODAY_QUESTION_NOT_FOUND)
                );

        // 확인 전에 사용자 잉크를 잠가, 같은 사용자의 동시 요청이 확인과 지급 사이에 끼어들지 못하게 한다.
        inkLogUtil.lockInkBalance(user);

        if (questionAnswerRepository.existsByUserAndQuestion(user, todayQuestion)) {
            throw new CustomException(QuestionErrorCode.ALREADY_ANSWERED_TODAY);
        }

        restrictionGuardService.checkQuestionAnswerRestriction(userId);

        // 오늘 처음 "오늘의 질문"에 답변했는지 여부 확인
        ZoneId zoneId = ZoneId.of("Asia/Seoul");
        LocalDate today = LocalDate.now(zoneId);
        LocalDateTime startOfDay = today.atStartOfDay(zoneId).toLocalDateTime();
        LocalDateTime endOfDay = today.plusDays(1).atStartOfDay(zoneId).toLocalDateTime();
        // 보상 여부는 지울 수 있는 답변 테이블이 아니라 원장(ink_log)으로 판단한다.
        // 답변 테이블로 판단하면, 답변을 삭제하고 다시 쓸 때 "오늘 첫 답변"으로 인정되어 보상이 또 지급된다. (운영 데이터에서 2건 확인)
        boolean isFirstAnswerToday = !inkLogRepository.existsByUserAndReasonAndCreatedAtBetween(
                user, InkLogType.FIRST_QUESTION_ANSWER, startOfDay, endOfDay);

        // 해당 사용자의 오늘의 답변 저장
        questionAnswerRepository.save(
                QuestionAnswer.builder()
                        .user(user)
                        .question(todayQuestion)
                        .content(reqDto.content())
                        .visibility(reqDto.visibility())
                        .build()
        );

        // =============================================
        // [ 보상 로직 ]
        // =============================================
        /*
         * 1. 해당 사용자가 오늘 처음 오늘의 질문에 답변했을 경우
         * - 잉크 +1
         * - 잉크 로그 작성
         * - 일일 미션 상태 업데이트
         * - 성실성 +1
         * + 레벨업 시 잉크 +1
         */
        List<InkLog> inkLogs = new ArrayList<>();
        if(isFirstAnswerToday){
            inkLogUtil.addInkLogToList(inkLogs, user, 1, InkLogType.FIRST_QUESTION_ANSWER); // 잉크 +1
            // 1-1. 만약 이번이 처음 일일 미션을 수행한 경우일 때
            if(userMission.updateDailyQuestionMissionStatus(true)){
                inkLogUtil.addInkLogToList(inkLogs, user, 1, InkLogType.DAILY_MISSION_REWARD);

                /*
                 * 1-2. 만약 오늘이 일일 미션을 7일째 완료한 날인 경우
                 * - 잉크 +2
                 * - 잉크 로그 추가
                 */
                if(userMission.isWeeklyMissionCompleted()){
                    inkLogUtil.addInkLogToList(inkLogs, user, 2, InkLogType.WEEKLY_MISSION_REWARD);
                }
            }
            int earnedInk = userAbility.addDiligence(1); // 성실성 +1
            // 1-3. 성실성 레벨업했는지 여부 확인
            if(earnedInk == 1){
                inkLogUtil.addInkLogToList(inkLogs, user, earnedInk, InkLogType.LEVEL_UP);
                user.levelUp();
            }
        }
        inkLogRepository.saveAll(inkLogs);
        log.info("[TodayQuestionService] createAnswer End - userId: {}", userId);
    }

    /** 오늘의 질문 PUBLIC 답변 전체 조회 **/
    @Transactional(readOnly = true)
    public SliceResponse<PublicAnswerResDto> getPublicAnswers(Long userId, int page, int size) {
        log.info("[TodayQuestionService] getPublicAnswers Start");

        TodayQuestion todayQuestion = todayQuestionRepository
                .findByQuestionDateAndDeletedAtIsNull(LocalDate.now())
                .orElseThrow(() -> new CustomException(QuestionErrorCode.TODAY_QUESTION_NOT_FOUND));

        PageRequest pageable = PageRequest.of(
                page - 1,
                size,
                Sort.by(Sort.Direction.DESC, "createdAt")
        );

        Slice<QuestionAnswer> slice = questionAnswerRepository.findPublicAnswersWithUser(
                todayQuestion,
                AnswerVisibility.PUBLIC,
                pageable
        );

        List<Long> userIds = slice.getContent().stream()
                .map(qa -> qa.getUser().getId())
                .toList();

        Map<Long, Ability> abilityMap = abilityRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.toMap(a -> a.getUser().getId(), a -> a));

        List<User> users = userRepository.findAllById(userIds);
        Map<Long, String> turtleImageMap = users.stream()
                .filter(u -> u.getTurtleImageUrl() != null)
                .collect(Collectors.toMap(User::getId, User::getTurtleImageUrl));
        Map<Long, String> backgroundImageMap = users.stream()
                .filter(u -> u.getBackgroundImageUrl() != null)
                .collect(Collectors.toMap(User::getId, User::getBackgroundImageUrl));

        List<Long> answerIds = slice.getContent().stream()
                .map(QuestionAnswer::getId)
                .toList();

        Map<Long, Long> empathyCountMap = Map.of();
        Set<Long> empathizedAnswerIds = Set.of();
        if (!answerIds.isEmpty()) {
            empathyCountMap = answerEmpathyRepository.countAllByAnswerIdIn(answerIds).stream()
                    .collect(Collectors.toMap(
                            AnswerEmpathyRepository.AnswerEmpathyCount::getAnswerId,
                            AnswerEmpathyRepository.AnswerEmpathyCount::getEmpathyCount
                    ));
            if (userId != null) {
                empathizedAnswerIds = new HashSet<>(answerEmpathyRepository.findEmpathizedAnswerIds(userId, answerIds));
            }
        }
        Map<Long, Long> finalEmpathyCountMap = empathyCountMap;
        Set<Long> finalEmpathizedAnswerIds = empathizedAnswerIds;

        log.info("[TodayQuestionService] getPublicAnswers End");
        return SliceResponse.of(slice, qa ->
                PublicAnswerMapper.toDto(
                        qa,
                        abilityMap.get(qa.getUser().getId()),
                        turtleImageMap.get(qa.getUser().getId()),
                        backgroundImageMap.get(qa.getUser().getId()),
                        finalEmpathyCountMap.getOrDefault(qa.getId(), 0L),
                        finalEmpathizedAnswerIds.contains(qa.getId())
                )
        );
    }

    /** 답변 수정 **/
    @Transactional
    public void updateAnswer(Long userId, AnswerUpdateReqDto reqDto) {
        log.info("[TodayQuestionService] updateAnswer Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new IllegalStateException("로그인 사용자 정보가 존재하지 않습니다.")
                );

        TodayQuestion todayQuestion = todayQuestionRepository
                .findByQuestionDateAndDeletedAtIsNull(LocalDate.now())
                .orElseThrow(() ->
                        new CustomException(QuestionErrorCode.TODAY_QUESTION_NOT_FOUND)
                );

        QuestionAnswer answer = questionAnswerRepository
                .findByUserAndQuestion(user, todayQuestion)
                .orElseThrow(() ->
                        new CustomException(QuestionErrorCode.ANSWER_NOT_FOUND)
                );

        restrictionGuardService.checkQuestionAnswerRestriction(userId);

        answer.update(
                reqDto.content(),
                reqDto.visibility()
        );
        log.info("[TodayQuestionService] updateAnswer End - userId: {}", userId);
    }

    /** 친구 답변 조회 **/
    @Transactional(readOnly = true)
    public SliceResponse<FriendAnswerResDto> getFriendsAnswers(Long userId, int page, int size) {
        log.info("[TodayQuestionService] getFriendsAnswers Start - userId: {}", userId);
        User me = userRepository.findById(userId)
                .orElseThrow(() -> new IllegalStateException("로그인 사용자 정보가 존재하지 않습니다."));

        TodayQuestion todayQuestion = todayQuestionRepository
                .findByQuestionDateAndDeletedAtIsNull(LocalDate.now())
                .orElseThrow(() -> new CustomException(QuestionErrorCode.TODAY_QUESTION_NOT_FOUND));

        List<Long> friendIds = friendRepository.findFriendIdsByUser(me);

        Pageable pageable = PageRequest.of(
                page - 1,
                size,
                Sort.by(Sort.Direction.DESC, "createdAt")
        );

        if (friendIds.isEmpty()) {
            return SliceResponse.of(new SliceImpl<>(List.of(), pageable, false));
        }

        Slice<FriendAnswerResDto> slice = questionAnswerRepository.findFriendsAnswersSlice(
                todayQuestion,
                List.of(AnswerVisibility.PUBLIC, AnswerVisibility.FRIEND),
                friendIds,
                pageable
        );

        List<Long> userIds = slice.getContent().stream()
                .map(FriendAnswerResDto::userId)
                .toList();

        Map<Long, Ability> abilityMap = abilityRepository.findByUserIdIn(userIds).stream()
                .collect(Collectors.toMap(a -> a.getUser().getId(), a -> a));

        List<User> users = userRepository.findAllById(userIds);
        Map<Long, String> turtleImageMap = users.stream()
                .filter(u -> u.getTurtleImageUrl() != null)
                .collect(Collectors.toMap(User::getId, User::getTurtleImageUrl));
        Map<Long, String> backgroundImageMap = users.stream()
                .filter(u -> u.getBackgroundImageUrl() != null)
                .collect(Collectors.toMap(User::getId, User::getBackgroundImageUrl));

        Slice<FriendAnswerResDto> enrichedSlice = new SliceImpl<>(
                slice.getContent().stream()
                        .map(dto -> FriendAnswerResDto.builder()
                                .answerId(dto.answerId())
                                .userId(dto.userId())
                                .nickname(dto.nickname())
                                .level(dto.level())
                                .topAbilityName(
                                        abilityMap.get(dto.userId()) != null
                                                ? abilityMap.get(dto.userId()).getTopAbilityName()
                                                : null
                                )
                                .turtleImageUrl(turtleImageMap.get(dto.userId()))
                                .backgroundImageUrl(backgroundImageMap.get(dto.userId()))
                                .content(dto.content())
                                .createdAt(dto.createdAt())
                                .build())
                        .toList(),
                pageable,
                slice.hasNext()
        );

        log.info("[TodayQuestionService] getFriendsAnswers End - userId: {}", userId);
        return SliceResponse.of(enrichedSlice);
    }

    /** 내가 지금까지 작성한 모든 답변 조회 **/
    @Transactional(readOnly = true)
    public SliceResponse<MyAnswerHistoryResDto> getMyAnswerHistory(
            Long userId,
            int page,
            int size
    ) {
        log.info("[TodayQuestionService] getMyAnswerHistory Start - userId: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new IllegalStateException("로그인 사용자 정보가 존재하지 않습니다.")
                );

        Pageable pageable = PageRequest.of(
                page -1 ,
                size,
                Sort.by(Sort.Direction.DESC, "createdAt")
        );

        Slice<QuestionAnswer> slice =
                questionAnswerRepository.findMyAnswerHistorySlice(user, pageable);

        log.info("[TodayQuestionService] getMyAnswerHistory End - userId: {}", userId);
        return SliceResponse.of(slice, MyAnswerHistoryMapper::toDto);
    }

    /** 내가 작성한 오늘의 질문 답변 삭제 **/
    @Transactional
    public void deleteAnswer(Long userId, Long answerId) {
        log.info("[TodayQuestionService] deleteAnswer Start - userId: {}, answerId: {}", userId, answerId);
        User user = userRepository.findById(userId)
                .orElseThrow(() ->
                        new IllegalStateException("로그인 사용자 정보가 존재하지 않습니다.")
                );

        QuestionAnswer answer = questionAnswerRepository
                .findByIdAndUser(answerId, user)
                .orElseThrow(() ->
                        new CustomException(QuestionErrorCode.ANSWER_NOT_FOUND)
                );

        restrictionGuardService.checkQuestionAnswerRestriction(userId);

        List<AnswerReport> reports = answerReportRepository.findAllByAnswerId(answerId);
        if (!reports.isEmpty()) {
            archiveRepository.saveAll(reports.stream()
                    .map(r -> ModerationReportArchive.of(ReportStrike.SourceType.ANSWER,
                            r.getId(), answer.getUser().getId(), answerId, r.getUser().getId(),
                            r.getReason() == null ? null : r.getReason().name(), r.getDescription(),
                            r.getStatus().name(), r.getAdminMemo(), r.getCreatedAt(), answer.getContent()))
                    .toList());
            archiveRepository.flush();
            answerReportRepository.deleteAllByAnswerId(answerId);
        }

        answerEmpathyRepository.deleteAllByAnswerId(answerId);
        questionAnswerRepository.delete(answer);
        log.info("[TodayQuestionService] deleteAnswer End - userId: {}, answerId: {}", userId, answerId);
    }

    @Transactional
    public void updateMarketingEnabled(Long userId, boolean enabled) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new CustomException(UserErrorCode.USER_NOT_FOUND));
        user.updateMarketingEnabled(enabled);
    }
}
