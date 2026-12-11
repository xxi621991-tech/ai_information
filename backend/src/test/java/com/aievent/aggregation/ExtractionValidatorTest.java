package com.aievent.aggregation;
import com.aievent.aggregation.dto.ExtractionDtos.*;
import com.aievent.aggregation.service.*;
import com.aievent.aggregation.repository.ArticleRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class ExtractionValidatorTest {
    private final ExtractionValidator validator=new ExtractionValidator();
    private final String text="🤖OpenAI计划于2027年1月14日发布GPT-4o mini。";
    private Document doc(){return new Document(1L,"a".repeat(64),text,"","","full",false);}
    private Claim claim(String value,String normalized,String modality,int start,int end,Attributes attributes){return new Claim(value,normalized,modality,new Evidence("title",start,end,text.substring(text.offsetByCodePoints(0,start),text.offsetByCodePoints(0,end))),attributes);}
    private Result valid(){return new Result(1L,"a".repeat(64),"EXTRACTED",false,
        List.of(claim("OpenAI","OpenAI","PLANNED",1,7,null)),List.of(claim("GPT-4o mini",null,"PLANNED",22,33,new Attributes("GPT","4o","mini"))),
        List.of(claim("MODEL_RELEASE",null,"PLANNED",0,34,null)),List.of(claim("2027年1月14日","2027-01-14","PLANNED",0,34,null)),List.of(claim(text,null,"PLANNED",0,34,null)),List.of());}
    private void validate(Result result){validator.validate(new Request(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(doc())),new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(result)));}
    private Result replace(Result r,List<Claim> org,List<Claim> prod,List<Claim> types,List<Claim> dates,List<Claim> facts){return new Result(r.articleId(),r.inputHash(),r.status(),r.truncated(),org,prod,types,dates,facts,r.warnings());}
    @Test void emojiEvidenceUsesCodePointsAndExplicitPlannedDate(){assertThatCode(()->validate(valid())).doesNotThrowAnyException();}
    @Test void fakeQuoteAndUtf16CoordinatesRejected(){var r=valid();var wrong=new Claim("OpenAI","OpenAI","PLANNED",new Evidence("title",2,8,"OpenAI"),null);assertThatThrownBy(()->validate(replace(r,List.of(wrong),r.products(),r.eventTypes(),r.eventTimes(),r.keyFacts()))).hasMessageContaining("证据");}
    @Test void versionCannotBeBorrowedFromOtherMention(){var r=valid();var wrong=claim("GPT-4o mini",null,"PLANNED",22,33,new Attributes("GPT","4.5","mini"));assertThatThrownBy(()->validate(replace(r,r.organizations(),List.of(wrong),r.eventTypes(),r.eventTimes(),r.keyFacts()))).hasMessageContaining("版本");}
    @Test void normalizedDateCannotInventDifferentDay(){var r=valid();var wrong=claim("2027年1月14日","2027-01-15","PLANNED",0,34,null);assertThatThrownBy(()->validate(replace(r,r.organizations(),r.products(),r.eventTypes(),List.of(wrong),r.keyFacts()))).hasMessageContaining("日期");}
    @Test void organizationCanonicalMustMatchFiniteAlias(){var r=valid();var wrong=claim("OpenAI","Anthropic","PLANNED",1,7,null);assertThatThrownBy(()->validate(replace(r,List.of(wrong),r.products(),r.eventTypes(),r.eventTimes(),r.keyFacts()))).hasMessageContaining("规范化");}
    @Test void generatedKeyFactNotAllowed(){var r=valid();var wrong=new Claim("OpenAI已经发布",null,"PLANNED",new Evidence("title",0,34,text),null);assertThatThrownBy(()->validate(replace(r,r.organizations(),r.products(),r.eventTypes(),r.eventTimes(),List.of(wrong)))).isInstanceOf(IllegalArgumentException.class);}
    @Test void partitionHashAndProtocolMustMatch(){var request=new Request(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(doc()));assertThatThrownBy(()->validator.validate(request,new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of()))).hasMessageContaining("覆盖");assertThatThrownBy(()->validator.validate(request,new Response(1,"fake","RULES","UNICODE_CODE_POINT",List.of(valid())))).hasMessageContaining("版本");var r=valid();var wrongHash=new Result(1L,"b".repeat(64),r.status(),r.truncated(),r.organizations(),r.products(),r.eventTypes(),r.eventTimes(),r.keyFacts(),r.warnings());assertThatThrownBy(()->validate(wrongHash)).hasMessageContaining("哈希");var wrong=new Result(2L,r.inputHash(),r.status(),r.truncated(),r.organizations(),r.products(),r.eventTypes(),r.eventTimes(),r.keyFacts(),r.warnings());assertThatThrownBy(()->validate(wrong)).hasMessageContaining("未知");}
    @Test void pythonRuleTypeCuesRemainCompatible(){
        String[][] examples={{"OpenAI released a technical report about GPT-5.","PAPER"},{"OpenAI held a workshop for GPT-5 developers.","CONFERENCE"},{"Google开放Gemini 3源码。","OPEN_SOURCE"},{"GPT-5亮相。","MODEL_RELEASE"},{"OpenAI发布GPT-5技术报告。","PAPER"}};
        for(String[] example:examples){String title=example[0];Document d=new Document(1L,"a".repeat(64),title,"","","full",false);Claim type=new Claim(example[1],null,"REPORTED",new Evidence("title",0,title.codePointCount(0,title.length()),title),null);Result result=new Result(1L,d.inputHash(),"EXTRACTED",false,List.of(),List.of(),List.of(type),List.of(),List.of(),List.of());assertThatCode(()->validator.validate(new Request(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(d)),new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(result)))).doesNotThrowAnyException();}
    }
    @Test void explicitDateCanUseHostingActionWithoutCategoryCue(){
        String title="OpenAI举办活动，日期为2027年1月14日。";Document d=new Document(1L,"a".repeat(64),title,"","","full",false);Claim time=new Claim("2027年1月14日","2027-01-14","PLANNED",new Evidence("title",0,title.length(),title),null);Result result=new Result(1L,d.inputHash(),"EXTRACTED",false,List.of(),List.of(),List.of(),List.of(time),List.of(),List.of());assertThatCode(()->validator.validate(new Request(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(d)),new Response(1,"rules-v1","RULES","UNICODE_CODE_POINT",List.of(result)))).doesNotThrowAnyException();
    }
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="SEMANTIC_REAL_TEST",matches="true")
    void actualPythonTypeRulesPassJavaEvidenceValidation()throws Exception{
        String[] titles={"OpenAI released a technical report about GPT-5.","OpenAI held a workshop for GPT-5 developers.","Google开放Gemini 3源码。","GPT-5亮相。","OpenAI发布GPT-5技术报告。"};List<Document> documents=new ArrayList<>();
        for(int n=0;n<titles.length;n++)documents.add(new Document((long)n+1,"a".repeat(64),titles[n],"","","full",false));
        Request request=new Request(1,"rules-v1","RULES","UNICODE_CODE_POINT",documents);
        var process=new ExtractionProcess(new ObjectMapper(),System.getenv().getOrDefault("APP_EXTRACTION_PYTHON","../collector/.venv/Scripts/python.exe"),System.getenv().getOrDefault("APP_EXTRACTION_SCRIPT","../collector/extract_structure.py"),30);
        Response response=process.execute(request);validator.validate(request,response);
        String[] expected={"PAPER","CONFERENCE","OPEN_SOURCE","MODEL_RELEASE","PAPER"};
        for(int n=0;n<expected.length;n++){final String code=expected[n];assertThat(response.results().get(n).eventTypes().stream().anyMatch(c->code.equals(c.value()))).isTrue();}
        assertThat(response.results().get(0).eventTypes().stream().noneMatch(c->"MODEL_RELEASE".equals(c.value()))).isTrue();
        assertThat(response.results().get(4).eventTypes().stream().noneMatch(c->"MODEL_RELEASE".equals(c.value()))).isTrue();
    }
    @Test void absentProductAttributesDoNotPolluteKeywordIndex(){
        Field product=new Field("ChatGPT",null,new Attributes("ChatGPT",null,null),"REPORTED",List.of());
        Structure structure=new Structure("READY","RULES","rules-v1","UNICODE_CODE_POINT",1,1,0,0,0,false,List.of(),List.of(product),List.of(),List.of(),List.of(),List.of(),List.of());
        assertThat(EventStructureService.searchText(structure)).contains("ChatGPT").doesNotContain("null");
    }
    @Test void globalCapacityIsRejectedBeforeReadingBodies(){ArticleRepository articles=mock(ArticleRepository.class);when(articles.count()).thenReturn(501L);var snapshots=new ExtractionSnapshotService(articles,mock(EventCanonicalService.class),new ObjectMapper());assertThatThrownBy(()->snapshots.capture(null)).hasMessageContaining("500");verify(articles,never()).findAll();}
}
