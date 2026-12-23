package grit.guidance.domain.user.dto;

import grit.guidance.domain.course.entity.Semester;
import java.util.List;
import grit.guidance.domain.graduation.entity.PortalGraduation;

// 최종 크롤링 결과를 담는 DTO
public record HansungDataResponse(
        UserInfoResponse userInfo,
        TotalGradeResponse grades,
        MajorRequiredCreditsResponse majorCredits, // 이 줄을 추가합니다.
        List<String> enrolledCourseNames,
        String timetableJson,
        Integer grade,
        Semester semester,
        PortalGraduation graduation
) {}
