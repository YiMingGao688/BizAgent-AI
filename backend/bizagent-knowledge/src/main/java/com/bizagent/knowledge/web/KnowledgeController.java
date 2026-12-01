package com.bizagent.knowledge.web;

import com.bizagent.common.error.InvalidRequestException;
import com.bizagent.iam.api.IamRequestAccess;
import com.bizagent.knowledge.api.KnowledgeQueries.Search;
import com.bizagent.knowledge.mapper.KnowledgeMapper.Library;
import com.bizagent.knowledge.service.KnowledgeService;
import com.bizagent.knowledge.service.KnowledgeService.DocumentView;
import com.bizagent.knowledge.service.KnowledgeService.KeywordIndex;
import com.bizagent.knowledge.service.KnowledgeRetrieval.Debug;
import com.bizagent.knowledge.service.KnowledgeRetrieval.Strategy;
import org.springframework.context.annotation.Profile;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** 知识中心和引用入口。会话和范围参数使用同源 IAM，修改操作沿用 CSRF。 */
@RestController
@RequestMapping("/api/knowledge")
@Profile("local & !demo & !prod & !production")
class KnowledgeController {
    private final KnowledgeService knowledge;

    KnowledgeController(KnowledgeService knowledge) {
        this.knowledge = knowledge;
    }

    @GetMapping("/libraries")
    ResponseEntity<List<Library>> list(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                      @RequestParam long tenantId, @RequestParam long shopId) {
        return uncached(knowledge.libraries(knowledge.bind(access, tenantId, shopId)));
    }

    @PostMapping("/libraries")
    ResponseEntity<Library> create(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                   @RequestParam long tenantId, @RequestParam long shopId, @RequestBody Create input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(knowledge.create(knowledge.bind(access, tenantId, shopId), input.name(), input.adminOnly()));
    }

    @PatchMapping("/libraries/{id}")
    ResponseEntity<Library> audience(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                     @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id,
                                     @RequestBody Audience input) {
        return uncached(knowledge.audience(knowledge.bind(access, tenantId, shopId), id, input.adminOnly()));
    }

    @GetMapping("/libraries/{id}/documents")
    ResponseEntity<List<DocumentView>> documents(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                                 @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id) {
        return uncached(knowledge.documents(knowledge.bind(access, tenantId, shopId), id));
    }

    /** 上传后立即返回持久化版本，后续详情提供实际解析状态。 */
    @PostMapping(path = "/libraries/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<DocumentView> upload(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                        @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id,
                                        @RequestParam(name = "file") MultipartFile file,
                                        @RequestParam(defaultValue = "false") boolean policy) {
        var scope = knowledge.bind(access, tenantId, shopId);
        return accepted(knowledge.upload(scope, id, null, file.getOriginalFilename(), bytes(file), policy));
    }

    @GetMapping("/documents/{id}")
    ResponseEntity<DocumentView> detail(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                        @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id) {
        return uncached(knowledge.document(knowledge.bind(access, tenantId, shopId), id));
    }

    @PostMapping(path = "/documents/{id}/versions", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<DocumentView> version(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                         @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id,
                                         @RequestParam(name = "file") MultipartFile file) {
        var scope = knowledge.bind(access, tenantId, shopId);
        long library = knowledge.document(scope, id).libraryId();
        return accepted(knowledge.upload(scope, library, id, file.getOriginalFilename(), bytes(file), false));
    }

    /** 在同一失败版本恢复入库。未知付费结果须附带管理员的外部核对编号。 */
    @PostMapping("/documents/{id}/versions/{versionId}/retry")
    ResponseEntity<DocumentView> retry(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                       @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id,
                                       @PathVariable long versionId, @RequestBody(required = false) Retry input) {
        return accepted(knowledge.retry(knowledge.bind(access, tenantId, shopId), id, versionId,
                input == null ? null : input.providerReference()));
    }

    @DeleteMapping("/documents/{id}")
    ResponseEntity<Void> delete(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id) {
        knowledge.delete(knowledge.bind(access, tenantId, shopId), id);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/search")
    ResponseEntity<Search> search(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                  @RequestParam long tenantId, @RequestParam long shopId, @RequestBody Query input) {
        var scope = knowledge.bind(access, tenantId, shopId);
        return uncached(knowledge.search(scope.initial(), scope.recheck(), input.query(),
                input.topK() == null ? 3 : input.topK(), input.libraryId()));
    }

    /** 调试策略及阶段排名只向具备知识管理权限的会话开放。 */
    @PostMapping("/search/debug")
    ResponseEntity<Debug> debug(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @RequestParam long tenantId, @RequestParam long shopId, @RequestBody DebugQuery input) {
        return uncached(knowledge.debugSearch(knowledge.bind(access, tenantId, shopId), input.libraryId(), input.query(),
                input.topK() == null ? 5 : input.topK(), input.strategy(), input.topic()));
    }

    /** 为现有发布版本回填全文索引，不触发嵌入和重新发布。 */
    @PostMapping("/libraries/{id}/keyword-index")
    ResponseEntity<KeywordIndex> keywordIndex(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                               @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id) {
        return uncached(knowledge.rebuildKeywords(knowledge.bind(access, tenantId, shopId), id));
    }

    /** 原件仍经租户、角色、有效版本及可选切片检查。使用浏览器 PDF 物理页片段定位。 */
    @GetMapping(value = "/versions/{id}/file", produces = MediaType.APPLICATION_PDF_VALUE)
    ResponseEntity<byte[]> file(@RequestAttribute(IamRequestAccess.REQUEST_ATTRIBUTE) IamRequestAccess access,
                                @RequestParam long tenantId, @RequestParam long shopId, @PathVariable long id,
                                @RequestParam(required = false) String chunkId) {
        var pdf = knowledge.pdf(knowledge.bind(access, tenantId, shopId), id, chunkId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline()
                        .filename(pdf.name(), StandardCharsets.UTF_8).build().toString())
                .header("Content-Security-Policy", "sandbox")
                .body(pdf.bytes());
    }

    private byte[] bytes(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 10L * 1024 * 1024) throw new InvalidRequestException("PDF 大小必须在 10 MiB 以内。");
        try {
            return file.getBytes();
        } catch (IOException failure) {
            throw new InvalidRequestException("无法读取上传的 PDF。");
        }
    }

    private <T> ResponseEntity<T> uncached(T value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
    private <T> ResponseEntity<T> accepted(T value) { return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(value); }

    /** @param name 用户填写的知识库名称
     *  @param adminOnly 是否仅向当前租户管理员开放
     */
    record Create(String name, boolean adminOnly) {}
    /** @param adminOnly 要应用到知识库的角色范围 */
    record Audience(boolean adminOnly) {}
    /** @param providerReference 已确认原请求结束的账单或服务商工单号，普通重试为空 */
    record Retry(String providerReference) {}
    /** @param query 本次自然语言检索文本
     *  @param topK 最多返回的有效片段数
     *  @param libraryId 可选的当前知识库范围
     */
    record Query(String query, Integer topK, Long libraryId) {}

    /** @param libraryId 当前调试的知识库
     *  @param query 用户输入的原始检索文本
     *  @param topK 返回数量上限
     *  @param strategy 管理者选择的检索策略
     *  @param topic 可选的模拟上一轮查询话题
     */
    record DebugQuery(long libraryId, String query, Integer topK, Strategy strategy, String topic) {}
}
