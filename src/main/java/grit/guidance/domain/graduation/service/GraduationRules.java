package grit.guidance.domain.graduation.service;

import grit.guidance.domain.graduation.entity.CrawlingGraduation;
import grit.guidance.domain.graduation.entity.PortalGraduation.Linked;
import grit.guidance.domain.roadmap.planner.PlannerAcademicStore.History;
import java.util.*;

/** 한성대 학사안내 6234, 6218, 6219, 6221. 적용표를 확인한 연도까지만 평가한다. */
public final class GraduationRules {
    private GraduationRules() {}
    public record Input(int year, String entry, String path, Integer points, Integer terms, Integer areas,
                        Boolean primary, Boolean secondary, Boolean registered, Boolean core) {}
    public record Track(int basic, int required, int subtotal) {}
    public record Target(int credits, int points, int terms, int general, int core, int choice, int areas,
                         List<Track> tracks) {}
    public record Check(String label, Double actual, double minimum, String unit, Double missing,
                        String state, String basis) {}
    public record Result(Input input, boolean confirmed, String state, List<Check> checks, List<String> notes, Linked portal) {}
    private static final Set<String> GENERAL = Set.of("교필","교양필수","기초교양","토대교양","기교",
            "선필교","선택필수교양","선필","일교","일반교양","일선","일반선택","자율교양","교선","교양선택");
    private static final Set<String> CORE = Set.of("교필","교양필수","기초교양","토대교양","기교");
    private static final Set<String> CHOICE = Set.of("선필교","선택필수교양","선필");

    private static boolean valid(Integer value, int max) {
        return value==null || (value>=0 && value<=max);
    }

    public static Target target(Input i) {
        if (i==null || i.year()<2015 || i.year()>2026 || i.entry()==null || i.path()==null
                || !Set.of("NEW","TRANSFER","BACHELOR","SPECIAL").contains(i.entry())
                || !valid(i.points(),100000) || !valid(i.terms(),40) || !valid(i.areas(),5))
            throw new IllegalArgumentException("입학 기준을 확인해 주세요.");
        boolean bachelor=i.entry().equals("BACHELOR");
        boolean transfer=bachelor || i.entry().equals("TRANSFER");
        boolean old=i.year()<2016;
        Track common=new Track(3,15,39);
        List<Track> tracks=switch(i.path()) {
            case "DUAL" -> List.of(common,common);
            case "MINOR" -> List.of(new Track(3,15,57),new Track(3,12,21));
            case "DEEP" -> List.of(new Track(3,15,78));
            case "CREATIVE" -> List.of(new Track(3,21,78));
            case "SINGLE" -> List.of(common);
            default -> throw new IllegalArgumentException("전공 이수 방식을 확인해 주세요.");
        };
        if (bachelor ? !Set.of("DUAL","SINGLE").contains(i.path()) : i.path().equals("SINGLE"))
            throw new IllegalArgumentException("입학 유형과 전공 이수 방식이 맞지 않습니다.");
        if(i.year()<2017) tracks=tracks.stream().map(t->new Track(0,0,t.subtotal())).toList();
        int general=bachelor?0:i.year()<2017?-1:i.year()<=2018?22:i.year()<=2023?28:31;
        return new Target(bachelor ? (i.path().equals("DUAL")?78:old?70:65) : old?140:130,
                old?0:transfer?400:800, transfer?4:8, general, general==31?13:general==28?8:general==22?16:0,
                general==31?15:general==28?7:0,general==31?4:general==28?3:0,tracks);
    }

    private static void add(List<Check> out, String label, Number value, double min, String unit, String basis) {
        if(min<=0)return;
        Double n=value==null?null:value.doubleValue();
        Double missing=n==null?null:Math.max(0,Math.round((min-n)*100)/100.0);
        out.add(new Check(label,n,min,unit,missing,n==null?"REVIEW":missing>0?"SHORT":"MET",basis));
    }
    private static void proof(List<Check> out,String label,Boolean done) {
        add(out,label,done==null?null:done?1:0,1,"확인","직접 확인");
    }

    private static void certification(List<Check> out, String label, Boolean manual, String official) {
        if ("PASS".equals(official) || "ASSESSED".equals(official)) {
            add(out,label,1,1,"확인","PASS".equals(official) ? "종정시 졸업요건" : "종정시 졸업 가사정");
        } else if (manual != null) {
            proof(out,label,manual);
        } else {
            add(out,label,null,1,"확인","PENDING".equals(official) ? "종정시 합격 미확인" : "직접 확인");
        }
    }

    public static Result assess(Input input, boolean confirmed, CrawlingGraduation data, Double gpa,
                                List<String> names, List<History> history, boolean classified) {
        Target t=target(input);
        Linked portal = data == null || data.getPortal() == null ? null : data.getPortal().forTracks(names);
        List<Check> checks = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (!confirmed) notes.add("입학년도와 이수 방식을 확인하고 저장해 주세요.");
        if(input.entry().equals("SPECIAL")) {
            notes.add("특별전형·외국인·조기졸업·학석사연계 등은 별도 기준이 적용됩니다. 종합정보시스템에서 확인하세요.");
            return new Result(input,confirmed,"REVIEW",checks,notes,portal);
        }
        if(input.entry().equals("TRANSFER")) notes.add("전적대 인정학점의 개인별 배분을 확인하세요. 자동 가산하지 않습니다.");
        if(input.year()<2017)notes.add("2016년까지는 트랙제 전공 합계만 대조합니다. 종전 학부제와 교양은 따로 확인하세요.");
        add(checks,"총 취득학점",data==null?null:data.getTotalCompletedCredits(),t.credits(),"학점","학사 연동");
        add(checks,"누적 평점",gpa,2,"점","학사 연동");
        add(checks,"등록 학기",input.terms(),t.terms(),"학기","직접 입력");
        proof(checks,"졸업 심사 학기 등록",input.registered());
        if (portal != null && portal.points() != null) {
            add(checks,"비교과 인정 포인트",portal.points(),t.points(),"P",
                    "HS".equals(portal.source()) ? "HS포털 졸업 인정" : "종정시 졸업 가사정");
        } else {
            add(checks,"비교과 인정 포인트",input.points(),t.points(),"P","직접 입력");
        }
        int majorTotal=t.tracks().stream().mapToInt(Track::subtotal).sum();
        add(checks,"전공 합계",data==null?null:data.getTotalMajorCompleted(),majorTotal,"학점","종정시 인정 합계");
        if(data!=null && data.getTotalMajorRequired()!=null && data.getTotalMajorRequired()!=majorTotal)
            notes.add("종정시 전공 기준("+data.getTotalMajorRequired()+"학점)과 이수 방식이 다릅니다. 전공 구성을 확인하세요.");
        if(names.size()!=t.tracks().size())notes.add("연동된 전공 수와 선택한 이수 방식이 다릅니다. 전공 정보를 확인하세요.");
        for(int k=0;k<t.tracks().size();k++){
            Track track=t.tracks().get(k);
            String name=(k+1)+"전공"+(k<names.size()?" · "+names.get(k):"");
            add(checks,name+" 기초",data==null?null:k==0?data.getTrack1MajorBasic():data.getTrack2MajorBasic(),
                    track.basic(),"학점","학사 연동");
            add(checks,name+" 필수",data==null?null:k==0?data.getTrack1MajorRequired():data.getTrack2MajorRequired(),
                    track.required(),"학점","학사 연동");
            add(checks,name+" 소계",data==null?null:k==0?data.getTrack1MajorSubtotal():data.getTrack2MajorSubtotal(),
                    track.subtotal(),"학점","학사 연동");
            if(k==0 || input.path().equals("DUAL")) {
                String official = portal == null ? null : k == 0 ? portal.primary() : portal.secondary();
                certification(checks,name+" 졸업 인증",k==0?input.primary():input.secondary(),official);
            }
        }
        if(t.general()>0) {
            int total=0, core=0, choice=0;
            Set<String> codes=new HashSet<>();
            boolean uncertain=!classified;
            for(History h:new LinkedHashSet<>(history)) {
                if(!"passed".equals(h.state())) continue;
                if(h.category()==null || h.category().isBlank()){uncertain=true;continue;}
                if(h.code()==null||h.code().isBlank()) {uncertain=true;continue;}
                if(!codes.add(h.code())) {uncertain=true;continue;}
                String category=h.category().replaceAll("\\s","");
                if(!GENERAL.contains(category)) {
                    if(!category.matches("(전공|전필|전선|전기|복전|부전|연전|MD전).*")) uncertain=true;
                    continue;
                }
                if(h.credits()==null||h.credits()<=0){uncertain=true;continue;}
                total+=h.credits();
                if(CORE.contains(category))core+=h.credits();
                if(CHOICE.contains(category))choice+=h.credits();
            }
            if(uncertain)notes.add("성적표의 이수구분·코드·재수강 정보를 확인해야 합니다. 학사 정보를 다시 연동해 주세요.");
            add(checks,"교양 합계",uncertain?null:total,t.general(),"학점","이수구분 집계");
            add(checks,"교양필수",uncertain?null:core,t.core(),"학점","이수구분 집계");
            add(checks,"선택필수교양",uncertain?null:choice,t.choice(),"학점","이수구분 집계");
            add(checks,"배분이수 영역",input.areas(),t.areas(),"영역","직접 입력");
            proof(checks,"지정 교양과목·대체 및 면제 확인",input.core());
        }
        String state=checks.stream().anyMatch(c->c.state().equals("SHORT"))?"SHORT":
                !notes.isEmpty()||checks.stream().anyMatch(c->c.state().equals("REVIEW"))?"REVIEW":"MET";
        return new Result(input,confirmed,state,checks,notes,portal);
    }
}
