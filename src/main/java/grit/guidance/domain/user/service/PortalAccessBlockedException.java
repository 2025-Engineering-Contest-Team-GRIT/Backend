package grit.guidance.domain.user.service;

public class PortalAccessBlockedException extends RuntimeException {

    public PortalAccessBlockedException() {
        super("한성대 종합정보시스템이 보안 정책에 따라 학사 정보 연동 요청을 차단했습니다. 학교 전산지원에 문의해 주세요.");
    }
}
