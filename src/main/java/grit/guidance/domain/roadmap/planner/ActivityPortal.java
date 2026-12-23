package grit.guidance.domain.roadmap.planner;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Public HS portal pages only. Never send student credentials, follow redirects or crawl external links. */
final class ActivityPortal {
    static final String ROOT = "https://hsportal.hansung.ac.kr/ko/program/all/";
    private static final Pattern COUNT = Pattern.compile("총\\s*([0-9,]+)\\s*개");
    private static final Pattern CANCELLED = Pattern.compile("취소|운영\\s*중단|폐강|모집\\s*중단");
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    record Listing(int count,List<String> ids) {}
    record Session(String key,String name,String org,String group,String period,String points,String start,
                   String end,String url,String target,String grade,String department,boolean cancelled,
                   List<Integer> terms,List<String> majors,String capacity) {}
    @FunctionalInterface interface Fetch {
        Document read(String path) throws IOException, InterruptedException;
    }

    static Document request(String path) throws IOException,InterruptedException {
        Thread.sleep(650);
        var response=Jsoup.connect(ROOT+path).followRedirects(false).timeout(12000)
                .maxBodySize(2*1024*1024).userAgent("HanGil/1.0 (public campus program updates)").execute();
        if(response.statusCode()!=200 || response.contentType()==null ||
                !response.contentType().startsWith("text/html"))throw new IOException("HS_HTTP");
        return response.parse();
    }

    private static void require(boolean ok) throws IOException {
        if(!ok)throw new IOException("HS_FORMAT");
    }
    static Listing listing(Document doc) throws IOException {
        var count=COUNT.matcher(doc.select("div[data-role=sortbar] > label").text());
        require(count.find() && doc.selectFirst("select[name=status] option[value=wait][selected]")!=null);
        int total=Integer.parseInt(count.group(1).replace(",",""));
        Set<String> ids=new LinkedHashSet<>();
        for(Element a:doc.select("a[data-idx][href^=/ko/program/all/view/]")) {
            String id=a.attr("data-idx");
            require(id.matches("\\d{1,12}") && a.attr("href").equals("/ko/program/all/view/"+id));
            require(ids.add(id));
        }
        require(total==0?ids.isEmpty():!ids.isEmpty() && ids.size()<=total);
        return new Listing(total,List.copyOf(ids));
    }

    private static String text(Element node,String selector) {
        Element e=node.selectFirst(selector);
        return e==null?"":e.text().strip();
    }
    private static List<OffsetDateTime> dates(Element row,String selector) throws IOException {
        var dates=row.select(selector+" time[datetime]").eachAttr("datetime").stream()
                .map(OffsetDateTime::parse).toList();
        require(dates.size()==2 && !dates.getLast().isBefore(dates.getFirst()));
        return dates;
    }

    static List<Session> detail(Document doc,String id,Map<String,String> labels) throws IOException {
        Element target=doc.selectFirst("li.target");
        Element link=doc.selectFirst("link[rel=canonical]");
        String url=ROOT+"view/"+id;
        require(target!=null && link!=null && (link.attr("href").equals(url)
                || link.attr("href").startsWith(url+"/")));
        String name=text(target.parent().parent(),"h4");
        String org=text(doc,"div.department > a"),group=text(doc,"div.info div.category");
        String students=text(target,"span"),grade=text(doc,"li.target + li > span");
        String department=text(doc,"li.target ~ li.department > span");
        require(!name.isBlank() && !students.isBlank());
        List<Session> result=new ArrayList<>();
        for(Element row:doc.select("li.tbody:has(span.title)")){
            var input=row.selectFirst("span.title input[name=\"tidx[]\"]");
            String topic=text(row,"span.title b");
            if(input==null && topic.isEmpty())continue;
            require(input!=null && input.val().matches("\\d{1,12}") && !topic.isBlank());
            String key=id+"-"+input.val();
            String title=name.equals(topic)?name:name+" · "+topic;
            require(title.length()<=500);
            var apply=dates(row,"span.date");
            var period=dates(row,"span.title");
            LocalDate date=period.getFirst().atZoneSameInstant(SEOUL).toLocalDate();
            int month=date.getMonthValue();
            String status=text(row,"span.status");
            boolean cancelled=CANCELLED.matcher(title+" "+status).find();
            String content=(title+" "+department+" "+org).replaceAll("\\s","");
            var codes=labels.entrySet().stream().filter(e->content.contains(e.getValue()))
                    .map(Map.Entry::getKey).sorted().toList();
            result.add(new Session(key,title,org,group,date.toString(),text(row,"span.mileage"),
                    apply.getFirst().toString(),apply.getLast().toString(),url,students,grade,department,cancelled,
                    List.of(month>=3 && month<=8?1:2),codes,status));
        }
        require(!result.isEmpty());
        return result;
    }

    private static Listing page(Fetch fetch,int page) throws IOException,InterruptedException {
        return listing(fetch.read("list/0/"+page+"?status=wait&sort=date"));
    }

    static List<Session> collect(Fetch fetch,Map<String,String> labels) throws IOException,InterruptedException {
        // wait includes both open and scheduled programs. Recheck page one before publishing.
        var first=page(fetch,1);
        var ids=new LinkedHashSet<>(first.ids());
        for(int page=2;ids.size()<first.count();page++) {
            require(page<=50);
            var next=page(fetch,page);
            require(first.count()==next.count());
            for(String id:next.ids())require(ids.add(id));
        }
        require(ids.size()==first.count());
        Map<String,Session> rows=new LinkedHashMap<>();
        for(String id:ids){
            for(var row:detail(fetch.read("view/"+id),id,labels))
                require(rows.putIfAbsent(row.key(),row)==null);
        }
        require(first.equals(page(fetch,1)));
        return List.copyOf(rows.values());
    }
}
