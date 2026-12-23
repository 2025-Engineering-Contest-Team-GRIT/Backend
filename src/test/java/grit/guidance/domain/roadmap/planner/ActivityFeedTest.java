package grit.guidance.domain.roadmap.planner;

import com.fasterxml.jackson.databind.ObjectMapper;
import grit.guidance.global.jwt.JwtService;
import jakarta.persistence.EntityManager;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@ActiveProfiles("test")
@DataJpaTest(showSql=false,properties={"spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.H2Dialect"})
class ActivityFeedTest {
    @Autowired EntityManager em;
    ActivityStore store;
    ActivityFeed feed;
    PlannerCatalog catalog;
    JwtService jwt;

    @BeforeEach void setup() throws Exception {
        store=new ActivityStore(new ObjectMapper(),em);
        catalog=mock(PlannerCatalog.class);
        when(catalog.load(null)).thenReturn(new PlannerCatalog.Catalog("",Set.of(),List.of(),Map.of()));
        jwt=mock(JwtService.class);
        when(jwt.validateToken("ok")).thenReturn(true);
        feed=new ActivityFeed(store,catalog,jwt);
    }

    private static Document page(int total,String... ids) {
        StringBuilder html=new StringBuilder("<div data-role='sortbar'><label>총 <b>"+total+
                "</b>개</label></div><select name=status><option value=wait selected>모집</option></select>");
        for(String id:ids)html.append("<a data-idx='"+id+"' href='/ko/program/all/view/"+id+"'>직무</a>");
        return Jsoup.parse(html.toString());
    }

    private static Document detail(String id,String day,String title,String... sessions) {
        var html=new StringBuilder("<link rel=canonical href='"+ActivityPortal.ROOT+"view/"+id+
                "/description'><div><h4>"+title+"</h4><ul><li class=target><span>재학생</span></li>"+
                "<li><span>3학년</span></li><li class=department><span>창업트랙</span></li></ul></div><ul>");
        for(String sid:sessions)html.append("""
                <li class=tbody>
                  <span class=title><input name="tidx[]" value="%s"><b>회차</b>
                    <time datetime="2027-01-12T10:00:00+09:00"></time>
                    <time datetime="2027-01-12T11:00:00+09:00"></time></span>
                  <span class=mileage>10</span><span class=date>
                    <time datetime="2026-12-01T09:00:00+09:00"></time>
                    <time datetime="2026-12-%sT17:00:00+09:00"></time></span>
                </li>""".formatted(sid,day));
        return Jsoup.parse(html+"</ul>");
    }
    private ActivityFeed.Feed read() {return feed.read("Bearer ok").getBody();}

    @Test void publishesCompleteBatchesAndKeepsLastGoodOnError() throws Exception {
        assertThatThrownBy(()->feed.read("Bearer bad")).isInstanceOf(ResponseStatusException.class);
        feed.refresh(p->p.startsWith("list")?page(1,"11"):detail("11","12","창업","0","1"));
        em.flush();em.clear();
        assertThat(read().items()).extracting(ActivityPortal.Session::key).containsExactly("11-0","11-1");
        assertThat(read().items().getFirst().terms()).containsExactly(2);
        long saved=read().updated();
        feed.refresh(p->p.startsWith("list")?page(1,"11"):Jsoup.parse("<form>로그인</form>"));
        assertThat(read().failed()).isTrue();
        assertThat(read().updated()).isEqualTo(saved);
        assertThat(read().items()).hasSize(2);
        feed.refresh(p->{throw new IOException("timeout");});
        assertThat(read().items()).hasSize(2);
        feed.refresh(p->p.startsWith("list")?page(1,"11"):detail("11","23","[취소] 창업","1"));
        assertThat(read().failed()).isFalse();
        assertThat(read().items()).hasSize(1);
        assertThat(read().items().getFirst().end()).contains("12-23");
        assertThat(read().items().getFirst().cancelled()).isTrue();
        assertThat(new ActivityFeed(store,catalog,jwt).read("Bearer ok").getBody().items()).hasSize(1);
        feed.refresh(p->Jsoup.parse(""));
        assertThat(read().items()).hasSize(1);
        feed.refresh(p->page(0));
        assertThat(read().items()).isEmpty();
        assertThat(read().failed()).isFalse();
    }

    @Test void handlesPaginationAndDetectsDuplicatesAndDrift() throws Exception {
        var data=ActivityPortal.collect(p->p.startsWith("list/0/1")?page(2,"4"):
                p.startsWith("list/0/2")?page(2,"5"):detail(p.substring(5),"29","창업","0"),
                Map.of("Y070","창업트랙"));
        assertThat(data).hasSize(2);
        assertThat(data.getFirst().majors()).containsExactly("Y070");
        assertThat(data.getFirst().target()).isEqualTo("재학생");
        assertThatThrownBy(()->ActivityPortal.collect(p->page(2,"4"),Map.of())).isInstanceOf(IOException.class);
        assertThatThrownBy(()->ActivityPortal.collect(p->p.startsWith("list")?page(1,"1"):
                detail("1","20","활동","1","1"),Map.of())).isInstanceOf(IOException.class);
        int[] n={0};
        assertThatThrownBy(()->ActivityPortal.collect(p->p.startsWith("list")?page(1,""+ ++n[0]):
                detail("1","20","활동","1"),Map.of())).isInstanceOf(IOException.class);
        assertThatThrownBy(()->ActivityPortal.detail(detail("1","21","활동","0"),"2",Map.of()))
                .isInstanceOf(IOException.class);
    }
}
