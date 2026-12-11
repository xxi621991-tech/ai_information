// 保存单篇报道的结构化结果。
// 输入指纹和规则版本用于判断原文修改后旧结果是否仍可使用。
package com.aievent.aggregation.entity;
import jakarta.persistence.*;
import java.time.Instant;
@Entity
@Table(name="article_extractions")
public class ArticleExtraction {
    @Id private Long articleId;
    @Column(nullable=false,length=64) private String inputHash;
    @Column(nullable=false,length=40) private String extractorVersion;
    @Column(nullable=false,length=20) private String method;
    @Column(nullable=false,length=20) private String status;
    @Lob @Column(columnDefinition="LONGTEXT") private String resultJson;
    @Column(nullable=false) private Instant extractedAt;
    public ArticleExtraction() {}
    public ArticleExtraction(Long articleId,String inputHash,String version,String method,String status,String json) {
        this.articleId=articleId;this.inputHash=inputHash;this.extractorVersion=version;this.method=method;this.status=status;this.resultJson=json;this.extractedAt=Instant.now();
    }
    public Long getArticleId(){return articleId;} public String getInputHash(){return inputHash;}
    public String getExtractorVersion(){return extractorVersion;} public String getMethod(){return method;}
    public String getStatus(){return status;} public String getResultJson(){return resultJson;} public Instant getExtractedAt(){return extractedAt;}
}
