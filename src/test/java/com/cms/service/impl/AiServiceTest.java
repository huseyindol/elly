package com.cms.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.cms.dto.DtoAiAltTextResponse;
import com.cms.dto.DtoAiArticleRequest;
import com.cms.dto.DtoAiArticleResponse;
import com.cms.dto.DtoAiBlogInfoRequest;
import com.cms.dto.DtoAiBlogInfoResponse;
import com.cms.dto.DtoAiDescriptionRequest;
import com.cms.dto.DtoAiDescriptionResponse;
import com.cms.dto.DtoAiQuota;
import com.cms.dto.DtoAiQuotaLimitRequest;
import com.cms.dto.DtoAiSeoResponse;
import com.cms.dto.DtoAiSlugResponse;
import com.cms.dto.DtoAiTitleRequest;
import com.cms.dto.DtoAiUsageStats;
import com.cms.entity.AiQuota;
import com.cms.entity.AiUsageLog;
import com.cms.exception.BadRequestException;
import com.cms.repository.AiQuotaRepository;
import com.cms.repository.AiUsageLogRepository;
import com.cms.service.impl.AiService.AiServiceException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;

class AiServiceTest {

  private static final String INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions";
  private static final String TEST_API_KEY = "test-secret-api-key-123";

  private ObjectMapper objectMapper;
  private RestClient.Builder builder;
  private MockRestServiceServer mockServer;
  private AiUsageLogRepository logRepository;
  private AiQuotaRepository quotaRepository;
  private AiUsageLogWriter logWriter;
  private AiService aiService;

  @BeforeEach
  void setUp() {
    objectMapper = new ObjectMapper();
    builder = RestClient.builder();
    mockServer = MockRestServiceServer.bindTo(builder).build();
    logRepository = mock(AiUsageLogRepository.class);
    quotaRepository = mock(AiQuotaRepository.class);
    logWriter = mock(AiUsageLogWriter.class);
    when(logWriter.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(quotaRepository.findById(any())).thenReturn(Optional.empty());
    when(quotaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
    when(logRepository.aggregateSince(any()))
        .thenReturn(List.<Object[]>of(new Object[] {0L, 0L, 0L, 0L, 0L, 0L, 0L}));
    when(logRepository.aggregateTotals())
        .thenReturn(List.<Object[]>of(new Object[] {0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, 0.0}));
    aiService = new AiService(
        objectMapper, builder.build(), TEST_API_KEY, "gemini-3.8-flash", logRepository, logWriter, quotaRepository);
  }

  private String interactionJson(String text) {
    return """
        {
          "id": "v1_test",
          "model": "gemini-3.8-flash",
          "object": "interaction",
          "status": "completed",
          "usage": {
            "total_input_tokens": 42,
            "total_output_tokens": 18,
            "total_thought_tokens": 120,
            "total_cached_tokens": 5,
            "total_tokens": 180
          },
          "steps": [
            {
              "type": "model_output",
              "content": [
                {
                  "type": "text",
                  "text": %s
                }
              ]
            }
          ]
        }
        """.formatted(text);
  }

  @Test
  void generateSlug_normalizesTurkishAndSpecialCharsAndRecordsUsageLog() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("x-goog-api-key", TEST_API_KEY))
        .andRespond(withSuccess(interactionJson("\"  Spring Boot 3 -- İle Çoklu Kiracı!  \""), MediaType.APPLICATION_JSON));

    DtoAiSlugResponse res = aiService.generateSlug(new DtoAiTitleRequest("Spring Boot 3 ile Çoklu Kiracı"));
    assertEquals("spring-boot-3-ile-coklu-kiraci", res.getSlug());
    mockServer.verify();

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    AiUsageLog saved = captor.getValue();
    assertEquals("/api/v1/ai/slug", saved.getEndpoint());
    assertEquals("slug", saved.getAction());
    assertEquals(1, saved.getStepOrder());
    assertEquals("SUCCESS", saved.getStatus());
    assertEquals(42, saved.getInputTokens());
    assertEquals(18, saved.getOutputTokens());
    assertEquals(120, saved.getThoughtTokens());
    assertEquals(5, saved.getCachedTokens());
    assertEquals(180, saved.getTotalTokens());
    assertTrue(saved.getParsedOutput().contains("spring-boot-3-ile-coklu-kiraci"));
  }

  @Test
  void generateSeoFields_stripsMarkdownCodeFenceAndParsesJson() {
    String modelText = "\"```json\\n{\\\"seoTitle\\\":\\\"Test Başlık\\\",\\\"seoDescription\\\":\\\"Test açıklama\\\",\\\"seoKeywords\\\":\\\"java, spring\\\"}\\n```\"";
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson(modelText), MediaType.APPLICATION_JSON));

    DtoAiSeoResponse res = aiService.generateSeoFields(new DtoAiTitleRequest("Test"));
    assertEquals("Test Başlık", res.getSeoTitle());
    assertEquals("Test açıklama", res.getSeoDescription());
    assertEquals("java, spring", res.getSeoKeywords());
  }

  @Test
  void generateDescription_returnsTrimmedDescription() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson("\" Kısa bileşen açıklaması. \""), MediaType.APPLICATION_JSON));

    DtoAiDescriptionResponse res = aiService.generateDescription(new DtoAiDescriptionRequest("Hero", "component"));
    assertEquals("Kısa bileşen açıklaması.", res.getDescription());
  }

  @Test
  void generateAltText_returnsTrimmedAltText() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson("\"Kampanya afişi tanıtım görseli\""), MediaType.APPLICATION_JSON));

    DtoAiAltTextResponse res = aiService.generateAltText(new DtoAiTitleRequest("Kampanya"));
    assertEquals("Kampanya afişi tanıtım görseli", res.getAltText());
  }

  @Test
  void generateBlogInfo_stripsHtmlAndParsesJson() {
    String modelText = "\"{\\\"description\\\":\\\"Özet\\\",\\\"category\\\":\\\"Backend\\\",\\\"readingTime\\\":\\\"4 dk okuma\\\",\\\"imagePrompt\\\":\\\"modern cloud server\\\"}\"";
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson(modelText), MediaType.APPLICATION_JSON));

    DtoAiBlogInfoResponse res = aiService.generateBlogInfo(
        new DtoAiBlogInfoRequest("Başlık", "<p>Merhaba <strong>dünya</strong> içerik</p>"));
    assertEquals("Özet", res.getDescription());
    assertEquals("Backend", res.getCategory());
    assertEquals("4 dk okuma", res.getReadingTime());
    assertEquals("modern cloud server", res.getImagePrompt());
  }

  @Test
  void generateBlogInfo_emptyPlainContent_throwsBadRequest() {
    assertThrows(BadRequestException.class,
        () -> aiService.generateBlogInfo(new DtoAiBlogInfoRequest("Başlık", "<p>   </p>")));
  }

  @Test
  void generateArticle_runsSingleStepPipelineAndSanitizesHtmlWithJsoup() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(
            interactionJson("\"```html\\n<h1>Başlık</h1><script>alert(1)</script><p class=\\\"x\\\">Temiz içerik</p><img src=\\\"https://image.pollinations.ai/prompt/modern%20cloud\\\" /><img src=\\\"https://evil.example.com/x.png\\\" />\\n```\""),
            MediaType.APPLICATION_JSON));

    DtoAiArticleResponse res = aiService.generateArticle(new DtoAiArticleRequest("Spring Boot Mimari", "java, spring"));
    assertTrue(res.getHtml().contains("<h1>Başlık</h1>"));
    assertTrue(res.getHtml().contains("<p>Temiz içerik</p>"));
    assertTrue(res.getHtml().contains("https://image.pollinations.ai/prompt/modern%20cloud"));
    assertTrue(!res.getHtml().contains("script"));
    assertTrue(!res.getHtml().contains("evil.example.com"));
    mockServer.verify();

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter, times(1)).save(captor.capture());
    AiUsageLog saved = captor.getValue();
    assertEquals("article", saved.getAction());
    assertEquals(1, saved.getStepOrder());
    assertEquals("SUCCESS", saved.getStatus());
  }

  @Test
  void missingApiKey_throwsSanitizedMessageWithoutLeakingKey() {
    AiService noKeyService = new AiService(objectMapper, builder.build(), "", "gemini-3.8-flash", logRepository, logWriter, quotaRepository);
    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> noKeyService.generateSlug(new DtoAiTitleRequest("Test")));
    assertNotNull(ex.getMessage());
    assertTrue(ex.getMessage().contains("Gemini API anahtarı"));

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("ERROR", captor.getValue().getStatus());
    assertEquals("API_KEY_MISSING", captor.getValue().getErrorCode());
  }

  @Test
  void invalidApiKeyHttpError_neverLeaksSecretKeyAndRecordsErrorLog() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withStatus(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_JSON)
            .body("{\"error\":{\"message\":\"API_KEY_INVALID: key=" + TEST_API_KEY + "\"}}"));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.generateSlug(new DtoAiTitleRequest("Test")));
    assertTrue(!ex.getMessage().contains(TEST_API_KEY));
    assertTrue(ex.getMessage().contains("Gemini API anahtarı geçersiz"));

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("ERROR", captor.getValue().getStatus());
    assertEquals("INVALID_API_KEY", captor.getValue().getErrorCode());
    assertEquals(400, captor.getValue().getHttpStatus());
    assertTrue(!captor.getValue().getResponseText().contains(TEST_API_KEY));
  }

  @Test
  void prepayCreditsDepletedHttp402_returns422AndLogsDetailedError() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withStatus(HttpStatus.PAYMENT_REQUIRED)
            .contentType(MediaType.APPLICATION_JSON)
            .body("[{\"error\":{\"code\":402,\"message\":\"Your prepayment credits are depleted.\",\"status\":\"RESOURCE_EXHAUSTED\"}}]"));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.generateSlug(new DtoAiTitleRequest("Test")));
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatus());
    assertTrue(ex.getMessage().contains("prepay"));

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("ERROR", captor.getValue().getStatus());
    assertEquals("PREPAY_CREDITS_DEPLETED", captor.getValue().getErrorCode());
    assertEquals(402, captor.getValue().getHttpStatus());
    assertTrue(captor.getValue().getErrorMessage().contains("Your prepayment credits are depleted."));
  }

  @Test
  void getUsageStats_mapsRepositoryAggregates() {
    when(logRepository.aggregateTotals())
        .thenReturn(List.<Object[]>of(new Object[] {10L, 9L, 1L, 1200L, 600L, 2400L, 100L, 4200L, 845.67}));
    when(logRepository.aggregateByAction())
        .thenReturn(List.<Object[]>of(
            new Object[] {"slug", "/api/v1/ai/slug", 5L, 5L, 0L, 300L, 100L, 500L, 900L, 412.3}));

    DtoAiUsageStats stats = aiService.getUsageStats();
    assertEquals(10L, stats.getTotalCalls());
    assertEquals(9L, stats.getSuccessCalls());
    assertEquals(1L, stats.getErrorCalls());
    assertEquals(1200L, stats.getTotalInputTokens());
    assertEquals(600L, stats.getTotalOutputTokens());
    assertEquals(2400L, stats.getTotalThoughtTokens());
    assertEquals(4200L, stats.getTotalTokens());
    assertEquals(845.7, stats.getAvgDurationMs());
    assertEquals(1, stats.getByAction().size());
    assertEquals("slug", stats.getByAction().get(0).getAction());
    assertEquals(900L, stats.getByAction().get(0).getTotalTokens());
  }

  @Test
  void getQuota_calculatesRemainingTokensPercentageAndEstimatedCost() {
    AiQuota stored = AiQuota.builder().tenantId("default").monthlyTokenLimit(500_000L).dailyRequestLimit(100L).build();
    when(quotaRepository.findById("default")).thenReturn(Optional.of(stored));
    when(logRepository.aggregateSince(any()))
        .thenReturn(List.<Object[]>of(new Object[] {25L, 24L, 40_000L, 10_000L, 50_000L, 2_000L, 100_000L}))
        .thenReturn(List.<Object[]>of(new Object[] {10L, 10L, 4_000L, 1_000L, 5_000L, 200L, 10_000L}));

    DtoAiQuota quota = aiService.getQuota();
    assertEquals("default", quota.getTenantId());
    assertEquals(100_000L, quota.getMonthlyTokensUsed());
    assertEquals(500_000L, quota.getMonthlyTokenLimit());
    assertEquals(400_000L, quota.getMonthlyTokensRemaining());
    assertEquals(20.0, quota.getMonthlyTokenUsedPercent());
    assertEquals(10L, quota.getDailyRequestsUsed());
    assertEquals(100L, quota.getDailyRequestLimit());
    assertEquals(90L, quota.getDailyRequestsRemaining());
    assertEquals(10.0, quota.getDailyRequestUsedPercent());
    // 40k * $0.75/1M ($0.03) + (10k + 50k) * $3.75/1M ($0.225) = $0.255
    assertEquals(0.255, quota.getMonthlyEstimatedCostUsd());
  }

  @Test
  void updateQuotaLimits_updatesAndPersistsLimits() {
    AiQuota existing = AiQuota.builder().tenantId("default").monthlyTokenLimit(1_000_000L).dailyRequestLimit(250L).build();
    when(quotaRepository.findById("default")).thenReturn(Optional.of(existing));

    DtoAiQuota updated = aiService.updateQuotaLimits(new DtoAiQuotaLimitRequest(2_000_000L, 500L));
    assertEquals(2_000_000L, updated.getMonthlyTokenLimit());
    assertEquals(500L, updated.getDailyRequestLimit());
    verify(quotaRepository).save(existing);
  }

  @Test
  void monthlyTokenQuotaExceeded_blocksGeminiCallAndLogsError() {
    AiQuota stored = AiQuota.builder().tenantId("default").monthlyTokenLimit(10_000L).dailyRequestLimit(250L).build();
    when(quotaRepository.findById("default")).thenReturn(Optional.of(stored));
    when(logRepository.aggregateSince(any()))
        .thenReturn(List.<Object[]>of(new Object[] {5L, 5L, 3_000L, 2_000L, 5_500L, 0L, 10_500L}));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.generateSlug(new DtoAiTitleRequest("Kota Test")));
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatus());
    assertTrue(ex.getMessage().contains("Aylık AI token kotası doldu"));

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("ERROR", captor.getValue().getStatus());
    assertEquals("MONTHLY_TOKEN_QUOTA_EXCEEDED", captor.getValue().getErrorCode());
    assertEquals(429, captor.getValue().getHttpStatus());
  }

  @Test
  void dailyRequestQuotaExceeded_blocksGeminiCallAndLogsError() {
    AiQuota stored = AiQuota.builder().tenantId("default").monthlyTokenLimit(1_000_000L).dailyRequestLimit(10L).build();
    when(quotaRepository.findById("default")).thenReturn(Optional.of(stored));
    when(logRepository.aggregateSince(any()))
        .thenReturn(List.<Object[]>of(new Object[] {10L, 10L, 1_000L, 500L, 1_500L, 0L, 3_000L}));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.generateSlug(new DtoAiTitleRequest("Günlük Kota Test")));
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatus());
    assertTrue(ex.getMessage().contains("Günlük AI istek kotası doldu"));

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("ERROR", captor.getValue().getStatus());
    assertEquals("DAILY_REQUEST_QUOTA_EXCEEDED", captor.getValue().getErrorCode());
    assertEquals(429, captor.getValue().getHttpStatus());
  }

  // ==================== RAG yapı taşları ====================

  private static final String EMBED_URL =
      "https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-2:batchEmbedContents";

  private static String embeddingsJson(int count, int dims, Integer promptTokens) {
    StringBuilder sb = new StringBuilder("{\"embeddings\":[");
    for (int i = 0; i < count; i++) {
      if (i > 0) {
        sb.append(',');
      }
      sb.append("{\"values\":[");
      for (int d = 0; d < dims; d++) {
        if (d > 0) {
          sb.append(',');
        }
        sb.append(d == 0 ? "0.5" : "0.01");
      }
      sb.append("]}");
    }
    sb.append(']');
    if (promptTokens != null) {
      sb.append(",\"usageMetadata\":{\"promptTokenCount\":").append(promptTokens).append('}');
    }
    return sb.append('}').toString();
  }

  @Test
  void embedTexts_callsBatchEmbedContentsAndLogsTokens() {
    mockServer.expect(requestTo(EMBED_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(header("x-goog-api-key", TEST_API_KEY))
        .andExpect(jsonPath("$.requests.length()").value(2))
        .andExpect(jsonPath("$.requests[0].model").value("models/gemini-embedding-2"))
        .andExpect(jsonPath("$.requests[0].content.parts[0].text").value("title: A | text: bir"))
        .andExpect(jsonPath("$.requests[1].outputDimensionality").value(4))
        .andRespond(withSuccess(embeddingsJson(2, 4, 17), MediaType.APPLICATION_JSON));

    List<float[]> vectors = aiService.embedTexts(
        "req-1", 1, "/api/v1/ai/rag/reindex", "rag-embed-post", "{}",
        List.of("title: A | text: bir", "title: A | text: iki"), 4);

    assertEquals(2, vectors.size());
    assertEquals(4, vectors.get(0).length);
    assertEquals(0.5f, vectors.get(0)[0]);
    mockServer.verify();

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    AiUsageLog saved = captor.getValue();
    assertEquals("SUCCESS", saved.getStatus());
    assertEquals("rag-embed-post", saved.getAction());
    assertEquals("gemini-embedding-2", saved.getModel());
    assertEquals("req-1", saved.getRequestId());
    assertEquals(17, saved.getInputTokens());
    assertEquals(17, saved.getTotalTokens());
    assertTrue(!saved.getResponseText().contains("0.01")); // vektörler log'a yazılmaz
  }

  @Test
  void embedTexts_estimatesTokensWhenUsageMissing() {
    mockServer.expect(requestTo(EMBED_URL))
        .andRespond(withSuccess(embeddingsJson(1, 3, null), MediaType.APPLICATION_JSON));

    aiService.embedTexts("r", 1, "/x", "rag-embed-query", "{}", List.of("12345678"), 3);

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals(2, captor.getValue().getInputTokens()); // 8 karakter / 4
  }

  @Test
  void embedTexts_dimensionMismatchFailsAndLogsError() {
    mockServer.expect(requestTo(EMBED_URL))
        .andRespond(withSuccess(embeddingsJson(1, 3, 5), MediaType.APPLICATION_JSON));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.embedTexts("r", 1, "/x", "rag-embed-query", "{}", List.of("soru"), 768));
    assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getStatus());

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("EMBEDDING_SHAPE_MISMATCH", captor.getValue().getErrorCode());
  }

  @Test
  void embedTexts_respectsQuotaBeforeCallingGemini() {
    AiQuota stored = AiQuota.builder().tenantId("default").monthlyTokenLimit(100L).dailyRequestLimit(250L).build();
    when(quotaRepository.findById("default")).thenReturn(Optional.of(stored));
    when(logRepository.aggregateSince(any()))
        .thenReturn(List.<Object[]>of(new Object[] {1L, 1L, 0L, 0L, 0L, 0L, 100L}));

    assertThrows(AiServiceException.class,
        () -> aiService.embedTexts("r", 1, "/x", "rag-embed-query", "{}", List.of("soru"), 768));
    mockServer.verify(); // hiçbir HTTP çağrısı yapılmadı
  }

  @Test
  void embedTexts_rejectsOversizedBatch() {
    List<String> many = java.util.Collections.nCopies(AiService.MAX_EMBED_BATCH + 1, "x");
    assertThrows(IllegalArgumentException.class,
        () -> aiService.embedTexts("r", 1, "/x", "a", "{}", many, 768));
  }

  @Test
  void generateText_parserFailureIsLoggedAsParseError() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson("\"düz metin\""), MediaType.APPLICATION_JSON));

    AiServiceException ex = assertThrows(AiServiceException.class,
        () -> aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", "prompt", raw -> {
          throw new IllegalArgumentException("JSON yok");
        }));
    assertEquals("AI yanıtı ayrıştırılamadı.", ex.getMessage());

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("PARSE_ERROR", captor.getValue().getErrorCode());
    assertEquals(2, captor.getValue().getStepOrder());
  }

  @Test
  void generateText_successLogsParsedOutput() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson("\"merhaba\""), MediaType.APPLICATION_JSON));

    String out = aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", "prompt",
        raw -> raw.toUpperCase());
    assertEquals("MERHABA", out);

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("SUCCESS", captor.getValue().getStatus());
    assertEquals("rag-answer", captor.getValue().getAction());
    assertEquals("\"MERHABA\"", captor.getValue().getParsedOutput());
  }

  @Test
  void generateText_modelOverrideIsSentAndLogged() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andExpect(jsonPath("$.model").value("gemini-3.5-flash-lite"))
        .andRespond(withSuccess(interactionJson("\"ok\""), MediaType.APPLICATION_JSON));

    aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", "prompt", "gemini-3.5-flash-lite",
        raw -> raw);
    mockServer.verify();

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    assertEquals("gemini-3.5-flash-lite", captor.getValue().getModel());
  }

  @Test
  void generateText_withoutOrBlankOverrideUsesGlobalModel() {
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andExpect(jsonPath("$.model").value("gemini-3.8-flash"))
        .andRespond(withSuccess(interactionJson("\"ok\""), MediaType.APPLICATION_JSON));
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andExpect(jsonPath("$.model").value("gemini-3.8-flash"))
        .andRespond(withSuccess(interactionJson("\"ok\""), MediaType.APPLICATION_JSON));

    aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", "prompt", raw -> raw);
    aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", "prompt", "  ", raw -> raw);
    mockServer.verify();

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter, times(2)).save(captor.capture());
    captor.getAllValues().forEach(saved -> assertEquals("gemini-3.8-flash", saved.getModel()));
  }

  @Test
  void ragLogs_truncatePromptAndOutputButKeepRealLengths() {
    String longPrompt = "kaynak ".repeat(1000); // 7000 karakter
    mockServer.expect(requestTo(INTERACTIONS_URL))
        .andRespond(withSuccess(interactionJson("\"" + "y".repeat(5000) + "\""), MediaType.APPLICATION_JSON));

    aiService.generateText("r", 2, "/api/v1/ai/rag/ask", "rag-answer", "{}", longPrompt, raw -> raw);

    ArgumentCaptor<AiUsageLog> captor = ArgumentCaptor.forClass(AiUsageLog.class);
    verify(logWriter).save(captor.capture());
    AiUsageLog saved = captor.getValue();
    assertEquals(7000, saved.getPromptChars());
    assertTrue(saved.getPromptText().length() <= AiService.MAX_LOGGED_PROMPT_CHARS + 3);
    assertEquals(5000, saved.getResponseChars());
    assertTrue(saved.getResponseText().length() <= AiService.MAX_LOGGED_PROMPT_CHARS + 3);
    assertTrue(saved.getParsedOutput().length() <= AiService.MAX_LOGGED_PROMPT_CHARS + 3);
  }

  @Test
  void nonRagLogs_keepFullPrompt() {
    assertEquals("x".repeat(5000), AiService.logText("article", "x".repeat(5000)));
    assertEquals(AiService.MAX_LOGGED_PROMPT_CHARS + 3, AiService.logText("rag-embed-post", "x".repeat(5000)).length());
  }
}
