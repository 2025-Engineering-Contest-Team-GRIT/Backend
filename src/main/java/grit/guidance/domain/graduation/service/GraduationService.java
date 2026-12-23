package grit.guidance.domain.graduation.service;

import grit.guidance.domain.graduation.dto.CertificationStatusDto;
import grit.guidance.domain.graduation.dto.DetailedCreditDto;
import grit.guidance.domain.graduation.dto.GraduationResponseDto;
import grit.guidance.domain.graduation.dto.TrackProgressDto;
import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.repository.CrawlingGraduationRepository;
import grit.guidance.domain.user.entity.GraduationRequirement;
import grit.guidance.domain.user.entity.Users;
import grit.guidance.domain.user.repository.GraduationRequirementRepository;
import grit.guidance.domain.user.repository.UserTrackRepository;
import grit.guidance.domain.user.repository.UsersRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import static grit.guidance.domain.graduation.service.GraduationRules.*;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class GraduationService {

    private final UsersRepository usersRepository;
    private final GraduationRequirementRepository graduationRequirementRepository;
    private final CrawlingGraduationRepository crawlingGraduationRepository;
    private final UserTrackRepository userTrackRepository;

    private final PlannerAcademicStore academic;
    private final EntityManager em;
    private final ObjectMapper mapper;

    private Users owner(String id) {
        return usersRepository.findByStudentId(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }

    public record Update(long version, Input input) {}

    @Transactional
    public GraduationResponseDto update(String id, Update update) {
        Users user=owner(id);
        try {
            target(update.input());
        } catch(IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        em.lock(user,LockModeType.PESSIMISTIC_WRITE);
        var row=em.find(GraduationProfile.class,user.getId());
        if (row==null) {
            row=new GraduationProfile();
            row.owner=user;
        }
        if (row.revision!=update.version()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        try {
            row.payload=mapper.writeValueAsString(update.input());
        } catch(JsonProcessingException ex) {
            throw new IllegalStateException("졸업 기준 저장 오류");
        }
        row.revision++;
        if (!em.contains(row)) em.persist(row);
        return getDashboardData(id);
    }

    private static DetailedCreditDto detail(Integer value,int required) {
        return new DetailedCreditDto(value==null?0:value,required);
    }

    public GraduationResponseDto getDashboardData(String studentId) {
        Users user=owner(studentId);
        var settings=em.find(GraduationProfile.class,user.getId());
        var crawlingData=crawlingGraduationRepository.findByUsers(user)
                .orElseGet(()->CrawlingGraduation.builder().users(user).build());
        var requirement=graduationRequirementRepository.findByUsers(user)
                .orElseGet(()->GraduationRequirement.builder().users(user)
                        .capstoneCompleted(false).thesisSubmitted(false).awardOrCertificateReceived(false).build());
        Input input;
        PlannerAcademicStore.Records records;
        try {
            records=academic.find(user).orElseGet(()->new PlannerAcademicStore.Records(
                    userTrackRepository.findByUsers(user).stream().sorted(Comparator.comparing(t->t.getTrackType()))
                        .map(t->t.getTrack().getTrackName()).toList(),List.of(),false,false));
            // 학번은 최초 제안에만 사용한다. 교육과정 조회 연도나 첫 성적 연도를 입학 연도로 저장하지 않는다.
            int guessed=studentId.matches("[0-9]{7}")?2000+Integer.parseInt(studentId.substring(0,2)):0;
            input=settings==null ? new Input(guessed>=2015 && guessed<=2026?guessed:2026,
                    "NEW",records.tracks().size()==1?"DEEP":"DUAL",null,null,null,null,null,null,null)
                    :mapper.readValue(settings.payload,Input.class);
        } catch(JsonProcessingException ex) {
            throw new IllegalStateException("졸업 기준 조회 오류");
        }
        var result=assess(input,settings!=null,crawlingData,
                records.graded() && user.getGpa()!=null?user.getGpa().doubleValue():null,
                records.tracks(),records.history(),records.classified());
        var thresholds=target(input);
        List<TrackProgressDto> trackProgressList=new ArrayList<>();
        for(int k=0;k<thresholds.tracks().size();k++) {
            var t=thresholds.tracks().get(k);
            String name=k<records.tracks().size()?records.tracks().get(k):(k+1)+"전공 미확인";
            trackProgressList.add(TrackProgressDto.builder().trackName(name).category("트랙")
                .majorBasic(detail(k==0?crawlingData.getTrack1MajorBasic():crawlingData.getTrack2MajorBasic(),t.basic()))
                .majorRequired(detail(k==0?crawlingData.getTrack1MajorRequired():crawlingData.getTrack2MajorRequired(),t.required()))
                .majorSubtotal(detail(k==0?crawlingData.getTrack1MajorSubtotal():crawlingData.getTrack2MajorSubtotal(),t.subtotal()))
                .build());
        }

        List<CertificationStatusDto> certifications = List.of(
                CertificationStatusDto.builder().certificationName("캡스톤디자인 발표회 작품 출품").isCompleted(requirement.getCapstoneCompleted()).build(),
                CertificationStatusDto.builder().certificationName("졸업 논문").isCompleted(requirement.getThesisSubmitted()).build(),
                CertificationStatusDto.builder().certificationName("전공 관련 자격증/공모전 입상").isCompleted(requirement.getAwardOrCertificateReceived()).build()
        );

        // 5. 최종 응답 DTO 생성 및 반환
        return GraduationResponseDto.builder()
                .totalCompletedCredits(Objects.requireNonNullElse(crawlingData.getTotalCompletedCredits(),0))
                .totalRequiredCredits(thresholds.credits())
                .audit(result).version(settings==null?0:settings.revision)
                .trackProgressList(trackProgressList)
                .certifications(certifications)
                .build();
    }



        // ⭐ 졸업 요건 상태 업데이트 로직 구현
        @Transactional
        public void updateCertificationStatus(String studentId, String type, boolean isCompleted) {
            Users user=owner(studentId);

            GraduationRequirement requirement = graduationRequirementRepository.findByUsers(user)
                    .orElseThrow(() -> new IllegalStateException("졸업 요건 정보를 찾을 수 없습니다."));

            switch (type) {
                case "capstone":
                    // ⭐ 메서드 이름 수정
                    requirement.updateCapstoneStatus(isCompleted);
                    break;
                case "thesis":
                    // ⭐ 메서드 이름 수정
                    requirement.updateThesisStatus(isCompleted);
                    break;
                case "award":
                    // ⭐ 메서드 이름 수정
                    requirement.updateAwardStatus(isCompleted);
                    break;
                default:
                    throw new IllegalArgumentException("유효하지 않은 졸업 요건 타입입니다: " + type);
            }

            graduationRequirementRepository.save(requirement); // 변경된 상태 저장
        }
    }
