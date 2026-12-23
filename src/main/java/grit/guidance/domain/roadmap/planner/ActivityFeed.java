package grit.guidance.domain.roadmap.planner;

import grit.guidance.global.jwt.JwtService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Slf4j
@RestController
@RequiredArgsConstructor
public class ActivityFeed {
    private final ActivityStore store;
    private final PlannerCatalog catalog;
    private final JwtService jwt;
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile boolean failed;
    private volatile long checked;

    public record Feed(long updated,long checked,boolean failed,boolean refreshing,List<ActivityPortal.Session> items) {}

    @GetMapping("/api/roadmap/planner/activities")
    public ResponseEntity<Feed> read(@RequestHeader(value="Authorization",required=false) String header) {
        if(header==null || !header.startsWith("Bearer ") || !jwt.validateToken(header.substring(7)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        var data=store.current();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new Feed(data.updated(),Math.max(checked,data.updated()),failed,running.get(),data.items()));
    }

    // One complete publication. An invalid page, redirect or missing topic leaves the previous batch intact.
    void refresh(ActivityPortal.Fetch fetch) {
        if(!running.compareAndSet(false,true))return;
        try {
            Map<String,String> labels=new HashMap<>();
            for(var r:catalog.load(null).rows()){
                if(r.label()!=null && r.label().matches(".+(트랙|학과|전공|학부)$"))
                    labels.put(r.major(), r.label().replaceAll("\\s",""));
            }
            var sessions=ActivityPortal.collect(fetch,labels);
            store.publish(new ActivityStore.Snapshot(System.currentTimeMillis(),sessions));
            failed=false;
            log.info("HS포털 모집 회차 {}건 갱신",sessions.size());
        }catch(InterruptedException ex){
            failed=true;
            Thread.currentThread().interrupt();
        }catch(Exception ex){
            failed=true;
            log.warn("HS포털 갱신 실패. 이전 정상 자료 유지 ({})",ex.getClass().getSimpleName());
        }finally{
            checked=System.currentTimeMillis();
            running.set(false);
        }
    }
}

@Configuration
@Profile("!test")
@ConditionalOnProperty(name="hangil.activities.enabled",havingValue="true",matchIfMissing=true)
@EnableScheduling
@RequiredArgsConstructor
class PortalSchedule {
    private final ActivityFeed feed;

    @Scheduled(initialDelay=3000,fixedDelay=300000)
    void update() {
        feed.refresh(ActivityPortal::request);
    }
}
