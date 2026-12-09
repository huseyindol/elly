package com.cms.service;

import java.util.List;
import java.util.function.Function;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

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
import com.cms.dto.DtoAiUsageLog;
import com.cms.dto.DtoAiUsageStats;

public interface IAiService {

  DtoAiSlugResponse generateSlug(DtoAiTitleRequest request);

  DtoAiSeoResponse generateSeoFields(DtoAiTitleRequest request);

  DtoAiDescriptionResponse generateDescription(DtoAiDescriptionRequest request);

  DtoAiAltTextResponse generateAltText(DtoAiTitleRequest request);

  DtoAiBlogInfoResponse generateBlogInfo(DtoAiBlogInfoRequest request);

  DtoAiArticleResponse generateArticle(DtoAiArticleRequest request);

  Page<DtoAiUsageLog> listUsageLogs(String action, String status, String username, String q, Pageable pageable);

  DtoAiUsageLog getUsageLogById(Long id);

  DtoAiUsageStats getUsageStats();

  DtoAiQuota getQuota();

  DtoAiQuota updateQuotaLimits(DtoAiQuotaLimitRequest request);

  // ---- RAG yapı taşları (kota + ai_usage_logs dahil; ikinci bir AI istemcisi yok) ----

  /** Yapılandırılmış Gemini embedding modeli (ör. gemini-embedding-2). */
  String getEmbeddingModel();

  /** GEMINI_API_KEY tanımlı mı. */
  boolean isConfigured();

  /**
   * Metinleri tek batchEmbedContents çağrısıyla embed eder (en fazla 50 metin). Çağrı kotaya
   * tabidir ve ai_usage_logs'a {@code action} ile tek satır yazar. Dönen vektör sayısı/boyutu
   * beklenenle uyuşmazsa 422 fırlatır.
   */
  List<float[]> embedTexts(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInputJson,
      List<String> texts,
      int dimensions);

  /**
   * Serbest prompt ile Gemini metin üretimi; ham metni {@code parser} ile dönüştürür.
   * Parser hata fırlatırsa log PARSE_ERROR olarak işaretlenir ve 422 döner.
   * Global model ({@code app.ai.gemini.model}) kullanılır.
   */
  default <T> T generateText(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInputJson,
      String prompt,
      Function<String, T> parser) {
    return generateText(requestId, stepOrder, endpoint, action, userInputJson, prompt, null, parser);
  }

  /**
   * {@link #generateText(String, int, String, String, String, String, Function)} ile aynı; {@code model}
   * doluysa global model yerine o kullanılır (ai_usage_logs.model'e de o yazılır), boşsa global modele düşer.
   */
  <T> T generateText(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInputJson,
      String prompt,
      String model,
      Function<String, T> parser);
}
