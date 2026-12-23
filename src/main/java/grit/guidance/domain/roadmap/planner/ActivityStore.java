package grit.guidance.domain.roadmap.planner;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ActivityStore {
    public record Snapshot(long updated, List<ActivityPortal.Session> items) {}
    private final ObjectMapper mapper;
    private final EntityManager em;

    @Transactional(readOnly=true)
    public Snapshot current() {
        var row=em.find(PortalSnapshot.class,1);
        if(row==null)return new Snapshot(0,List.of());
        try {
            return mapper.readValue(row.payload,Snapshot.class);
        } catch(JsonProcessingException ex) {
            throw new IllegalStateException("비교과 보관본 형식 오류");
        }
    }

    @Transactional
    public void publish(Snapshot snapshot) {
        var row=em.find(PortalSnapshot.class,1,LockModeType.PESSIMISTIC_WRITE);
        if(row==null)row=new PortalSnapshot();
        if(row.updated>=snapshot.updated())return;
        try {
            row.payload=mapper.writeValueAsString(snapshot);
            row.updated=snapshot.updated();
            if(!em.contains(row))em.persist(row);
        }catch(JsonProcessingException ex){
            throw new IllegalStateException("비교과 자료 저장 오류");
        }
    }
}

@Entity
@Table(name="hs_activity_snapshot")
class PortalSnapshot {
    @Id int id=1;
    long updated;
    @Column(nullable=false,columnDefinition="text") String payload;
}
