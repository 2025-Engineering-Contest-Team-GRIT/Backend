package grit.guidance.domain.graduation.controller;

import grit.guidance.domain.graduation.dto.GraduationResponseDto;
import grit.guidance.domain.graduation.service.GraduationService;
import grit.guidance.global.common.response.ApiResponse;
import lombok.RequiredArgsConstructor;
import grit.guidance.global.jwt.JwtService;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/graduation")
public class GraduationController {

    private final GraduationService graduationService;

    private final JwtService jwt;

    private String subject(String header) {
        if (header!=null && header.startsWith("Bearer ")) {
            try {
                var id=jwt.getStudentIdFromToken(header.substring(7));
                if(id!=null && !id.isBlank())return id;
            } catch (io.jsonwebtoken.JwtException | IllegalArgumentException ex) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    @PutMapping("/criteria")
    public ResponseEntity<GraduationResponseDto> update(
            @RequestHeader(value="Authorization",required=false) String header,
            @RequestBody GraduationService.Update update) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(graduationService.update(subject(header),update));
    }

    @GetMapping("/dashboard")
    public ResponseEntity<ApiResponse<GraduationResponseDto>> getGraduationDashboard(@RequestHeader(value="Authorization",required=false) String header) {
        GraduationResponseDto dashboardData = graduationService.getDashboardData(subject(header));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.onSuccess(dashboardData));
    }

    @PutMapping("/certifications/{type}")
    public ResponseEntity<ApiResponse<Void>> updateCertificationStatus(
            @PathVariable String type,
            @RequestHeader(value="Authorization",required=false) String header,
            @RequestParam boolean isCompleted) {

        graduationService.updateCertificationStatus(subject(header), type, isCompleted);
        return ResponseEntity.ok(ApiResponse.onSuccess(null));
    }
}
