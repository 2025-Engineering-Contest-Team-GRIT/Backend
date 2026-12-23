package grit.guidance.domain.graduation.service;

import grit.guidance.domain.user.entity.Users;
import jakarta.persistence.*;

@Entity
@Table(name = "graduation_check_settings")
class GraduationProfile {
    @Id Long id;
    @MapsId @OneToOne(fetch=FetchType.LAZY, optional=false)
    @JoinColumn(name="user_id") Users owner;
    @Column(nullable=false,columnDefinition="text") String payload;
    long revision;
}
