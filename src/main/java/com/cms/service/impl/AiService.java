package com.cms.service.impl;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.safety.Safelist;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.cms.config.TenantContext;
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
import com.cms.dto.DtoAiUsageStats.DtoAiActionStat;
import com.cms.entity.AiQuota;
import com.cms.entity.AiUsageLog;
import com.cms.exception.BadRequestException;
import com.cms.exception.BaseException;
import com.cms.exception.ResourceNotFoundException;
import com.cms.repository.AiQuotaRepository;
import com.cms.repository.AiUsageLogRepository;
import com.cms.service.IAiService;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * Google Gemini Interactions API (/v1beta/interactions) üzerinden AI içerik üretim servisi.
 * Model varsayılan olarak {@code gemini-3.8-flash} kullanır.
 * API anahtarı sadece backend'de tutulur ve hata mesajlarında asla dışarı sızdırılmaz.
 * Her Gemini alt çağrısı (istek, prompt, yanıt, token kırılımı, süre, durum) ai_usage_logs tablosuna kaydedilir.
 */
@Service
@Slf4j
public class AiService implements IAiService {

  private static final String INTERACTIONS_URL = "https://generativelanguage.googleapis.com/v1beta/interactions";
  /** Gemini embedding REST ucu: POST /v1beta/models/{model}:batchEmbedContents */
  private static final String EMBED_URL_TEMPLATE =
      "https://generativelanguage.googleapis.com/v1beta/models/%s:batchEmbedContents";
  private static final String DEFAULT_EMBEDDING_MODEL = "gemini-embedding-2";
  /** Tek embedding çağrısındaki en fazla metin (istek gövdesini makul tutmak için). */
  public static final int MAX_EMBED_BATCH = 50;
  /**
   * RAG kayıtlarında (action "rag-" ile başlar) prompt/yanıt metni bu uzunlukta kısaltılarak loglanır:
   * yazı içerikleri log tablosuna kopyalanmasın. promptChars/responseChars gerçek uzunluğu tutar.
   * Diğer AI uçlarının logları değişmez (tam prompt — /ai/logs/{id} sözleşmesi).
   */
  static final int MAX_LOGGED_PROMPT_CHARS = 2000;
  private static final int MAX_PLAIN_CONTENT_LEN = 4000;
  private static final long DEFAULT_MONTHLY_TOKEN_LIMIT = 1_000_000L;
  private static final long DEFAULT_DAILY_REQUEST_LIMIT = 250L;
  private static final double INPUT_USD_PER_1M = 0.75;
  private static final double OUTPUT_USD_PER_1M = 3.75;

  private final ObjectMapper objectMapper;
  private final RestClient restClient;
  private final String apiKey;
  private final String modelName;
  private final String embeddingModel;
  private final AiUsageLogRepository aiUsageLogRepository;
  private final AiUsageLogWriter aiUsageLogWriter;
  private final AiQuotaRepository aiQuotaRepository;

  @Autowired
  public AiService(
      ObjectMapper objectMapper,
      AiUsageLogRepository aiUsageLogRepository,
      AiUsageLogWriter aiUsageLogWriter,
      AiQuotaRepository aiQuotaRepository,
      @Value("${app.ai.gemini.api-key:}") String apiKey,
      @Value("${app.ai.gemini.model:gemini-3.8-flash}") String modelName,
      @Value("${app.ai.gemini.embedding-model:gemini-embedding-2}") String embeddingModel,
      @Value("${app.ai.gemini.connect-timeout-ms:10000}") int connectTimeoutMs,
      @Value("${app.ai.gemini.read-timeout-ms:90000}") int readTimeoutMs) {
    this(
        objectMapper,
        createDefaultRestClient(connectTimeoutMs, readTimeoutMs),
        apiKey,
        modelName,
        embeddingModel,
        aiUsageLogRepository,
        aiUsageLogWriter,
        aiQuotaRepository);
  }

  public AiService(
      ObjectMapper objectMapper,
      RestClient restClient,
      String apiKey,
      String modelName) {
    this(objectMapper, restClient, apiKey, modelName, null, null, null);
  }

  public AiService(
      ObjectMapper objectMapper,
      RestClient restClient,
      String apiKey,
      String modelName,
      AiUsageLogRepository aiUsageLogRepository,
      AiUsageLogWriter aiUsageLogWriter) {
    this(objectMapper, restClient, apiKey, modelName, aiUsageLogRepository, aiUsageLogWriter, null);
  }

  public AiService(
      ObjectMapper objectMapper,
      RestClient restClient,
      String apiKey,
      String modelName,
      AiUsageLogRepository aiUsageLogRepository,
      AiUsageLogWriter aiUsageLogWriter,
      AiQuotaRepository aiQuotaRepository) {
    this(objectMapper, restClient, apiKey, modelName, null, aiUsageLogRepository, aiUsageLogWriter, aiQuotaRepository);
  }

  public AiService(
      ObjectMapper objectMapper,
      RestClient restClient,
      String apiKey,
      String modelName,
      String embeddingModel,
      AiUsageLogRepository aiUsageLogRepository,
      AiUsageLogWriter aiUsageLogWriter,
      AiQuotaRepository aiQuotaRepository) {
    this.objectMapper = objectMapper;
    this.restClient = restClient;
    this.apiKey = apiKey != null ? apiKey.trim() : "";
    this.modelName = (modelName != null && !modelName.isBlank()) ? modelName.trim() : "gemini-3.8-flash";
    this.embeddingModel =
        (embeddingModel != null && !embeddingModel.isBlank()) ? embeddingModel.trim() : DEFAULT_EMBEDDING_MODEL;
    this.aiUsageLogRepository = aiUsageLogRepository;
    this.aiUsageLogWriter = aiUsageLogWriter;
    this.aiQuotaRepository = aiQuotaRepository;
  }

  private static RestClient createDefaultRestClient(int connectTimeoutMs, int readTimeoutMs) {
    SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofMillis(connectTimeoutMs));
    factory.setReadTimeout(Duration.ofMillis(readTimeoutMs));
    return RestClient.builder().requestFactory(factory).build();
  }

  @Override
  public DtoAiSlugResponse generateSlug(DtoAiTitleRequest request) {
    String title = requireNonBlank(request.getTitle(), "Başlık alanı zorunludur");
    log.info("[AiService] Slug üretiliyor: titleLen={}", title.length());

    String prompt = """
        Aşağıdaki Türkçe başlıktan SEO dostu bir URL slug'ı oluştur.
        Kurallar:
        - Sadece küçük harf, rakam ve tire (-) kullan
        - Türkçe karakterleri dönüştür (ş→s, ğ→g, ü→u, ö→o, ı→i, ç→c)
        - Boşlukları tire ile değiştir
        - Ardışık tireleri tekleştir
        - Maksimum 80 karakter
        - Sadece slug'ı döndür, başka hiçbir şey yazma

        Başlık: %s""".formatted(title);

    GeminiCallResult call = callGemini(
        new GeminiCallSpec(newRequestId(), 1, "/api/v1/ai/slug", "slug", toJsonSafe(Map.of("title", title)), prompt));
    String slug = call.text().trim()
        .replace('İ', 'i')
        .replace('I', 'i')
        .replace('ı', 'i')
        .replace('Ş', 's')
        .replace('ş', 's')
        .replace('Ğ', 'g')
        .replace('ğ', 'g')
        .replace('Ü', 'u')
        .replace('ü', 'u')
        .replace('Ö', 'o')
        .replace('ö', 'o')
        .replace('Ç', 'c')
        .replace('ç', 'c')
        .toLowerCase(java.util.Locale.ROOT)
        .replaceAll("[\\s_]+", "-")
        .replaceAll("[^a-z0-9-]", "")
        .replaceAll("-+", "-")
        .replaceAll("^-|-$", "");

    if (slug.length() > 80) {
      slug = slug.substring(0, 80).replaceAll("-+$", "");
    }
    if (slug.isBlank()) {
      recordParseFailure(call.logEntry(), "EMPTY_SLUG", "AI geçerli bir slug üretemedi.");
      throw new AiServiceException("AI geçerli bir slug üretemedi.");
    }

    DtoAiSlugResponse result = DtoAiSlugResponse.builder().slug(slug).build();
    recordSuccess(call.logEntry(), toJsonSafe(result));
    return result;
  }

  @Override
  public DtoAiSeoResponse generateSeoFields(DtoAiTitleRequest request) {
    String title = requireNonBlank(request.getTitle(), "Başlık alanı zorunludur");
    log.info("[AiService] SEO alanları üretiliyor: titleLen={}", title.length());

    String prompt = """
        Aşağıdaki başlık için SEO meta verilerini Türkçe olarak oluştur.
        Başlık: "%s"

        Tam olarak şu JSON formatında yanıt ver (başka hiçbir şey yazma):
        {
          "seoTitle": "max 60 karakter SEO başlığı",
          "seoDescription": "max 155 karakter meta açıklaması, kullanıcıyı tıklamaya teşvik edecek",
          "seoKeywords": "anahtar1, anahtar2, anahtar3, anahtar4, anahtar5"
        }""".formatted(title);

    GeminiCallResult call = callGemini(
        new GeminiCallSpec(newRequestId(), 1, "/api/v1/ai/seo", "seo", toJsonSafe(Map.of("title", title)), prompt));
    String raw = stripCodeFences(call.text());
    try {
      JsonNode node = objectMapper.readTree(raw);
      DtoAiSeoResponse result = DtoAiSeoResponse.builder()
          .seoTitle(node.path("seoTitle").asString("").trim())
          .seoDescription(node.path("seoDescription").asString("").trim())
          .seoKeywords(node.path("seoKeywords").asString("").trim())
          .build();
      recordSuccess(call.logEntry(), toJsonSafe(result));
      return result;
    } catch (Exception e) {
      log.error("[AiService] SEO JSON ayrıştırma hatası", e);
      recordParseFailure(call.logEntry(), "PARSE_ERROR", "SEO alanları üretilirken yanıt ayrıştırılamadı.");
      throw new AiServiceException("SEO alanları üretilirken yanıt ayrıştırılamadı.");
    }
  }

  @Override
  public DtoAiDescriptionResponse generateDescription(DtoAiDescriptionRequest request) {
    String name = requireNonBlank(request.getName(), "Ad/başlık alanı zorunludur");
    String context = (request.getContext() != null && !request.getContext().isBlank())
        ? request.getContext().trim()
        : "içerik";
    log.info("[AiService] Açıklama üretiliyor: context={}, nameLen={}", context, name.length());

    String prompt = """
        Aşağıdaki %s adı için kısa ve açıklayıcı bir Türkçe açıklama yaz.
        Ad: "%s"

        Kurallar:
        - Maksimum 2 cümle
        - Türkçe yaz
        - Sadece açıklamayı döndür, başka hiçbir şey yazma""".formatted(context, name);

    GeminiCallResult call = callGemini(new GeminiCallSpec(
        newRequestId(),
        1,
        "/api/v1/ai/description",
        "description",
        toJsonSafe(Map.of("name", name, "context", context)),
        prompt));
    String description = call.text().trim();
    DtoAiDescriptionResponse result = DtoAiDescriptionResponse.builder().description(description).build();
    recordSuccess(call.logEntry(), toJsonSafe(result));
    return result;
  }

  @Override
  public DtoAiAltTextResponse generateAltText(DtoAiTitleRequest request) {
    String title = requireNonBlank(request.getTitle(), "Başlık alanı zorunludur");
    log.info("[AiService] Alt metin üretiliyor: titleLen={}", title.length());

    String prompt = """
        Aşağıdaki başlık için bir banner görselinin SEO dostu alt metnini yaz.
        Başlık: "%s"

        Kurallar:
        - Maksimum 10 kelime
        - Görseli kısaca açıkla, anahtar kelime içersin
        - Türkçe yaz
        - Sadece alt metni döndür, başka hiçbir şey yazma""".formatted(title);

    GeminiCallResult call = callGemini(new GeminiCallSpec(
        newRequestId(), 1, "/api/v1/ai/alt-text", "alt-text", toJsonSafe(Map.of("title", title)), prompt));
    String altText = call.text().trim();
    DtoAiAltTextResponse result = DtoAiAltTextResponse.builder().altText(altText).build();
    recordSuccess(call.logEntry(), toJsonSafe(result));
    return result;
  }

  @Override
  public DtoAiBlogInfoResponse generateBlogInfo(DtoAiBlogInfoRequest request) {
    String title = requireNonBlank(request.getTitle(), "Başlık alanı zorunludur");
    String plainContent = stripHtmlForPrompt(request.getContent(), MAX_PLAIN_CONTENT_LEN);
    if (plainContent.isBlank()) {
      throw new BadRequestException("Başlık ve içerik gerekli");
    }

    log.info("[AiService] Blog meta üretiliyor: titleLen={}, contentLen={}", title.length(), plainContent.length());

    String prompt = """
        Aşağıdaki blog yazısının başlığı ve içeriğine göre meta bilgileri üret.

        Başlık: "%s"
        İçerik:
        \"\"\"
        %s
        \"\"\"

        Çıktı kuralları:
        - description: İçeriği özetleyen, kullanıcıyı meraklandıran, tek cümlelik Türkçe özet. Maksimum 180 karakter. Soru cümlesi olabilir.
        - category: İçeriğin ait olduğu kısa Türkçe kategori adı (1-3 kelime). Örnek: "Backend Güvenlik", "Frontend", "DevOps", "Yapay Zeka", "Veritabanı", "Mobil".
        - readingTime: İçeriği yaklaşık 200 kelime/dk hızla okuma süresi. Format: "X dk okuma" (örn: "4 dk okuma").
        - imagePrompt: İçeriği temsil eden, fotogerçekçi bir kapak görseli için kısa İNGİLİZCE görsel prompt'u. Maksimum 14 kelime, kişisel veya marka isimleri içermesin, "blog cover, modern, professional" gibi stilistik ipuçları içerebilir.

        Tam olarak şu JSON formatında yanıt ver, başka hiçbir şey yazma:
        {
          "description": "...",
          "category": "...",
          "readingTime": "X dk okuma",
          "imagePrompt": "..."
        }""".formatted(title, plainContent);

    GeminiCallResult call = callGemini(new GeminiCallSpec(
        newRequestId(),
        1,
        "/api/v1/ai/blog-info",
        "blog-info",
        toJsonSafe(Map.of("title", title, "contentPreview", truncate(plainContent, 500), "contentChars", plainContent.length())),
        prompt));
    String raw = stripCodeFences(call.text());
    try {
      JsonNode node = objectMapper.readTree(raw);
      DtoAiBlogInfoResponse result = DtoAiBlogInfoResponse.builder()
          .description(node.path("description").asString("").trim())
          .category(node.path("category").asString("").trim())
          .readingTime(node.path("readingTime").asString("").trim())
          .imagePrompt(node.path("imagePrompt").asString("").trim())
          .build();
      recordSuccess(call.logEntry(), toJsonSafe(result));
      return result;
    } catch (Exception e) {
      log.error("[AiService] BlogInfo JSON ayrıştırma hatası", e);
      recordParseFailure(call.logEntry(), "PARSE_ERROR", "Blog bilgileri üretilirken yanıt ayrıştırılamadı.");
      throw new AiServiceException("Blog bilgileri üretilirken yanıt ayrıştırılamadı.");
    }
  }

  @Override
  public DtoAiArticleResponse generateArticle(DtoAiArticleRequest request) {
    String topic = requireNonBlank(request.getTopic(), "Makale konusu zorunludur");
    if (topic.length() < 3) {
      throw new BadRequestException("Makale konusu en az 3 karakter olmalıdır");
    }
    String keywords = request.getKeywords() != null ? request.getKeywords().trim() : "";

    log.info("[AiService] Tek aşamalı makale üretimi başlatıldı: topicLen={}", topic.length());
    String requestId = newRequestId();
    String userInputJson = toJsonSafe(Map.of("topic", topic, "keywords", keywords));

    String articlePrompt = """
        Sen profesyonel bir Türkçe içerik stratejisti, teknik yazar ve SEO editörüsün.
        Görevin: Verilen konu ve yardımcı anahtar kelimeler için önce kendi içinde kapsamlı bir içerik planı (hedef kitle, ana mesaj, 5-7 bölüm, somut örnekler ve 2-3 görsel yerleşimi) kurgulamak ve ardından DERİNLEMESİNE, görsel destekli, SEO uyumlu tam makaleyi doğrudan temiz HTML olarak yazmak.

        Ham Konu: %s
        Yardımcı Anahtar Kelimeler: %s

        YAZIM KURALLARI:
        - Makaleyi Türkçe, akıcı, anlaşılır ve profesyonel bir dille yaz
        - Yüzeysel geçme: 5 ila 7 ana bölüm oluştur; her bölümde kavramları tanımla, gerekçelendir ve somut örnek/senaryo/karşılaştırma ver
        - Toplam uzunluk minimum 800, maksimum 1500 kelime olmalı (bölüm başına ortalama 150-250 kelime)
        - Son bölümde okuyucuyu harekete geçiren kısa bir sonuç ve çağrı-eylem (CTA) yer alsın
        - Sadece geçerli HTML çıktısı ver (body içeriği; html/head/body etiketleri olmadan)
        - SADECE şu HTML etiketlerini kullan: h1, h2, h3, p, ul, ol, li, strong, em, blockquote, img
        - Başlık hiyerarşisi: sadece 1 adet h1 (ana başlık), bölüm başlıkları için h2, alt başlıklar için h3
        - Önemli kavramları <strong> ile vurgula; listeleri yalnızca gerçekten açıklayıcı olduğu yerde kullan

        GÖRSEL KURALLARI (ZORUNLU):
        - Makale gövdesine 2 (en fazla 3) görsel yerleştir: ilk görsel 1. veya 2. bölümün sonunda, son görsel sonuç bölümünden önce olsun (h1'den önce görsel koyma)
        - Her görsel ayrı bir <p>...</p> bloğu içinde olmalı:
          <p><img src="https://image.pollinations.ai/prompt/{ENCODED_PROMPT}?width=1200&height=675&nologo=true" alt="..." width="1200" height="675" loading="lazy" /></p>
        - {ENCODED_PROMPT}: 6-14 kelimelik URL-encoded İNGİLİZCE görsel prompt'u (boşluk yerine %%20, virgül yerine %%2C; fotogerçekçi/illustration/diagram stilini belirt; marka veya kişi adı içermesin)
        - alt: görseli açıklayan kısa TÜRKÇE alt metin (maksimum 12 kelime)

        Herhangi bir markdown, ön plan metni, açıklama veya ```html kod bloğu ekleme — doğrudan yalnızca saf HTML makaleyi döndür."""
        .formatted(topic, keywords.isEmpty() ? "Belirtilmedi" : keywords);

    GeminiCallResult call = callGemini(
        new GeminiCallSpec(requestId, 1, "/api/v1/ai/article", "article", userInputJson, articlePrompt));
    String cleanHtml = sanitizeArticleHtml(stripCodeFences(call.text()), topic);
    recordSuccess(call.logEntry(), cleanHtml);
    log.info("[AiService] Makale üretimi tamamlandı (chars={})", cleanHtml.length());
    return DtoAiArticleResponse.builder().html(cleanHtml).build();
  }

  // ==================== RAG YAPI TAŞLARI (embedding + serbest üretim) ====================

  @Override
  public String getEmbeddingModel() {
    return embeddingModel;
  }

  @Override
  public boolean isConfigured() {
    return !apiKey.isBlank();
  }

  @Override
  public List<float[]> embedTexts(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInputJson,
      List<String> texts,
      int dimensions) {
    if (texts == null || texts.isEmpty()) {
      return List.of();
    }
    if (texts.size() > MAX_EMBED_BATCH) {
      throw new IllegalArgumentException("Tek çağrıda en fazla " + MAX_EMBED_BATCH + " metin embed edilebilir");
    }
    int totalChars = texts.stream().mapToInt(t -> t != null ? t.length() : 0).sum();
    GeminiCallSpec spec = new GeminiCallSpec(
        requestId, stepOrder, endpoint, action, userInputJson,
        String.join("\n---\n", texts));
    long startNanos = System.nanoTime();
    AiUsageLog entry = newLogEntry(spec, embeddingModel);
    entry.setPromptChars(totalChars);
    preflight(spec, entry, startNanos);

    String modelRef = "models/" + embeddingModel;
    List<Map<String, Object>> requests = new ArrayList<>(texts.size());
    for (String text : texts) {
      Map<String, Object> req = new LinkedHashMap<>();
      req.put("model", modelRef);
      req.put("content", Map.of("parts", List.of(Map.of("text", text != null ? text : ""))));
      req.put("outputDimensionality", dimensions);
      requests.add(req);
    }

    try {
      String rawResponse = restClient.post()
          .uri(EMBED_URL_TEMPLATE.formatted(embeddingModel))
          .header("x-goog-api-key", apiKey)
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .body(Map.of("requests", requests))
          .retrieve()
          .body(String.class);

      entry.setDurationMs(Duration.ofNanos(System.nanoTime() - startNanos).toMillis());
      entry.setHttpStatus(200);
      if (rawResponse == null || rawResponse.isBlank()) {
        recordError(entry, startNanos, 200, "EMPTY_RESPONSE", "AI servisinden boş yanıt döndü.");
        throw new AiServiceException("AI servisinden boş yanıt döndü.");
      }

      JsonNode root = objectMapper.readTree(rawResponse);
      JsonNode embeddings = root.path("embeddings");
      List<float[]> vectors = new ArrayList<>(texts.size());
      if (embeddings.isArray()) {
        for (JsonNode emb : embeddings) {
          JsonNode values = emb.path("values");
          float[] v = new float[values.size()];
          for (int i = 0; i < v.length; i++) {
            v[i] = (float) values.get(i).asDouble();
          }
          vectors.add(v);
        }
      }
      if (vectors.size() != texts.size() || vectors.stream().anyMatch(v -> v.length != dimensions)) {
        String msg = "Embedding yanıtı beklenen biçimde değil (beklenen " + texts.size() + " x " + dimensions + ").";
        recordError(entry, startNanos, 200, "EMBEDDING_SHAPE_MISMATCH", msg);
        throw new AiServiceException(msg);
      }

      // usageMetadata.promptTokenCount yoksa kota için ~4 karakter/token tahmini
      int tokens = root.path("usageMetadata").path("promptTokenCount").asInt(0);
      if (tokens <= 0) {
        tokens = (int) Math.ceil(totalChars / 4.0);
      }
      entry.setInputTokens(tokens);
      entry.setTotalTokens(tokens);
      String summary = toJsonSafe(Map.of("vectors", vectors.size(), "dimensions", dimensions));
      entry.setResponseText(summary);
      entry.setResponseChars(summary.length());
      recordSuccess(entry, summary);
      return vectors;
    } catch (BaseException e) {
      throw e;
    } catch (Exception e) {
      throw mapFailure(e, entry, startNanos);
    }
  }

  @Override
  public <T> T generateText(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInputJson,
      String prompt,
      String model,
      Function<String, T> parser) {
    GeminiCallResult call =
        callGemini(new GeminiCallSpec(requestId, stepOrder, endpoint, action, userInputJson, prompt, model));
    T result;
    try {
      result = parser.apply(call.text());
    } catch (BaseException e) {
      recordParseFailure(call.logEntry(), e.getErrorCode(), e.getMessage());
      throw e;
    } catch (Exception e) {
      log.error("[AiService] {} yanıtı ayrıştırılamadı: {}", action, e.getClass().getSimpleName());
      recordParseFailure(call.logEntry(), "PARSE_ERROR", "AI yanıtı ayrıştırılamadı.");
      throw new AiServiceException("AI yanıtı ayrıştırılamadı.");
    }
    recordSuccess(call.logEntry(), toJsonSafe(result));
    return result;
  }

  // ==================== REPORTING & LOG LISTING ====================

  @Override
  @Transactional(readOnly = true)
  public Page<DtoAiUsageLog> listUsageLogs(
      String action, String status, String username, String q, Pageable pageable) {
    if (aiUsageLogRepository == null) {
      return Page.empty(pageable);
    }
    return aiUsageLogRepository
        .search(trimToNull(action), trimToNull(status), trimToNull(username), trimToNull(q), pageable)
        .map(AiService::toDto);
  }

  @Override
  @Transactional(readOnly = true)
  public DtoAiUsageLog getUsageLogById(Long id) {
    if (aiUsageLogRepository == null) {
      throw new ResourceNotFoundException("AI kullanım logu bulunamadı: " + id);
    }
    AiUsageLog entity = aiUsageLogRepository
        .findById(id)
        .orElseThrow(() -> new ResourceNotFoundException("AI kullanım logu bulunamadı: " + id));
    return toDto(entity);
  }

  @Override
  @Transactional(readOnly = true)
  public DtoAiUsageStats getUsageStats() {
    if (aiUsageLogRepository == null) {
      return DtoAiUsageStats.builder().byAction(List.of()).build();
    }
    List<Object[]> totalsRows = aiUsageLogRepository.aggregateTotals();
    Object[] totals = (totalsRows != null && !totalsRows.isEmpty()) ? totalsRows.get(0) : null;

    long totalCalls = toLong(totals, 0);
    long successCalls = toLong(totals, 1);
    long errorCalls = toLong(totals, 2);
    long totalInputTokens = toLong(totals, 3);
    long totalOutputTokens = toLong(totals, 4);
    long totalThoughtTokens = toLong(totals, 5);
    long totalCachedTokens = toLong(totals, 6);
    long totalTokens = toLong(totals, 7);
    double avgDurationMs = Math.round(toDouble(totals, 8) * 10.0) / 10.0;

    List<DtoAiActionStat> byAction = new ArrayList<>();
    for (Object[] row : aiUsageLogRepository.aggregateByAction()) {
      byAction.add(DtoAiActionStat.builder()
          .action(row[0] != null ? row[0].toString() : "")
          .endpoint(row[1] != null ? row[1].toString() : "")
          .callCount(toLong(row, 2))
          .successCount(toLong(row, 3))
          .errorCount(toLong(row, 4))
          .inputTokens(toLong(row, 5))
          .outputTokens(toLong(row, 6))
          .thoughtTokens(toLong(row, 7))
          .totalTokens(toLong(row, 8))
          .avgDurationMs(Math.round(toDouble(row, 9) * 10.0) / 10.0)
          .build());
    }

    return DtoAiUsageStats.builder()
        .totalCalls(totalCalls)
        .successCalls(successCalls)
        .errorCalls(errorCalls)
        .totalInputTokens(totalInputTokens)
        .totalOutputTokens(totalOutputTokens)
        .totalThoughtTokens(totalThoughtTokens)
        .totalCachedTokens(totalCachedTokens)
        .totalTokens(totalTokens)
        .avgDurationMs(avgDurationMs)
        .byAction(byAction)
        .build();
  }

  @Override
  @Transactional(readOnly = true)
  public DtoAiQuota getQuota() {
    String tenant = resolveTenantIdOrDefault();
    AiQuota quotaEntity =
        aiQuotaRepository != null ? aiQuotaRepository.findById(tenant).orElse(null) : null;
    long monthlyTokenLimit = effectiveMonthlyTokenLimit(quotaEntity);
    long dailyRequestLimit = effectiveDailyRequestLimit(quotaEntity);

    if (aiUsageLogRepository == null) {
      return DtoAiQuota.builder()
          .tenantId(tenant)
          .monthlyTokenLimit(monthlyTokenLimit)
          .monthlyTokensRemaining(monthlyTokenLimit)
          .dailyRequestLimit(dailyRequestLimit)
          .dailyRequestsRemaining(dailyRequestLimit)
          .build();
    }

    ZoneId zone = ZoneId.systemDefault();
    Date monthStart = Date.from(LocalDate.now(zone).withDayOfMonth(1).atStartOfDay(zone).toInstant());
    Date dayStart = Date.from(LocalDate.now(zone).atStartOfDay(zone).toInstant());

    List<Object[]> monthRows = aiUsageLogRepository.aggregateSince(monthStart);
    Object[] month = (monthRows != null && !monthRows.isEmpty()) ? monthRows.get(0) : null;
    long monthlyInput = toLong(month, 2);
    long monthlyOutput = toLong(month, 3);
    long monthlyThought = toLong(month, 4);
    long monthlyCached = toLong(month, 5);
    long monthlyTokensUsed = toLong(month, 6);

    List<Object[]> dayRows = aiUsageLogRepository.aggregateSince(dayStart);
    Object[] day = (dayRows != null && !dayRows.isEmpty()) ? dayRows.get(0) : null;
    long dailyRequestsUsed = toLong(day, 1);
    long dailyTokensUsed = toLong(day, 6);

    List<Object[]> allRows = aiUsageLogRepository.aggregateTotals();
    Object[] all = (allRows != null && !allRows.isEmpty()) ? allRows.get(0) : null;
    long totalInput = toLong(all, 3);
    long totalOutput = toLong(all, 4);
    long totalThought = toLong(all, 5);

    long monthlyRemaining = Math.max(monthlyTokenLimit - monthlyTokensUsed, 0L);
    double monthlyPct =
        monthlyTokenLimit > 0
            ? Math.round((monthlyTokensUsed * 100.0 / monthlyTokenLimit) * 10.0) / 10.0
            : 0.0;

    long dailyRemaining = Math.max(dailyRequestLimit - dailyRequestsUsed, 0L);
    double dailyPct =
        dailyRequestLimit > 0
            ? Math.round((dailyRequestsUsed * 100.0 / dailyRequestLimit) * 10.0) / 10.0
            : 0.0;

    return DtoAiQuota.builder()
        .tenantId(tenant)
        .monthlyTokenLimit(monthlyTokenLimit)
        .monthlyTokensUsed(monthlyTokensUsed)
        .monthlyTokensRemaining(monthlyRemaining)
        .monthlyTokenUsedPercent(monthlyPct)
        .dailyRequestLimit(dailyRequestLimit)
        .dailyRequestsUsed(dailyRequestsUsed)
        .dailyRequestsRemaining(dailyRemaining)
        .dailyRequestUsedPercent(dailyPct)
        .dailyTokensUsed(dailyTokensUsed)
        .monthlyInputTokens(monthlyInput)
        .monthlyOutputTokens(monthlyOutput)
        .monthlyThoughtTokens(monthlyThought)
        .monthlyCachedTokens(monthlyCached)
        .monthlyEstimatedCostUsd(estimateCostUsd(monthlyInput, monthlyOutput, monthlyThought))
        .totalEstimatedCostUsd(estimateCostUsd(totalInput, totalOutput, totalThought))
        .build();
  }

  @Override
  @Transactional
  public DtoAiQuota updateQuotaLimits(DtoAiQuotaLimitRequest request) {
    if (request == null) {
      throw new BadRequestException("Limit bilgileri boş olamaz.");
    }
    Long monthlyLimit = request.getMonthlyTokenLimit();
    Long dailyLimit = request.getDailyRequestLimit();
    if (monthlyLimit != null && monthlyLimit <= 0) {
      throw new BadRequestException("Aylık token limiti 0'dan büyük olmalıdır.");
    }
    if (dailyLimit != null && dailyLimit <= 0) {
      throw new BadRequestException("Günlük istek limiti 0'dan büyük olmalıdır.");
    }
    String tenant = resolveTenantIdOrDefault();
    if (aiQuotaRepository != null) {
      AiQuota q =
          aiQuotaRepository
              .findById(tenant)
              .orElseGet(() -> AiQuota.builder().tenantId(tenant).build());
      if (monthlyLimit != null) {
        q.setMonthlyTokenLimit(monthlyLimit);
      }
      if (dailyLimit != null) {
        q.setDailyRequestLimit(dailyLimit);
      }
      aiQuotaRepository.save(q);
    }
    return getQuota();
  }

  // ==================== INTERNAL HELPERS ====================

  private static String resolveTenantIdOrDefault() {
    String t = TenantContext.getTenantId();
    if (t == null || t.isBlank()) {
      return "default";
    }
    return t.replaceAll("[^a-zA-Z0-9_-]", "_");
  }

  private static long effectiveMonthlyTokenLimit(AiQuota q) {
    return (q != null && q.getMonthlyTokenLimit() != null && q.getMonthlyTokenLimit() > 0)
        ? q.getMonthlyTokenLimit()
        : DEFAULT_MONTHLY_TOKEN_LIMIT;
  }

  private static long effectiveDailyRequestLimit(AiQuota q) {
    return (q != null && q.getDailyRequestLimit() != null && q.getDailyRequestLimit() > 0)
        ? q.getDailyRequestLimit()
        : DEFAULT_DAILY_REQUEST_LIMIT;
  }

  private static double estimateCostUsd(long inputTokens, long outputTokens, long thoughtTokens) {
    double raw =
        (inputTokens * INPUT_USD_PER_1M + (outputTokens + thoughtTokens) * OUTPUT_USD_PER_1M)
            / 1_000_000.0;
    return Math.round(raw * 10000.0) / 10000.0;
  }

  private void ensureWithinQuota(GeminiCallSpec spec, AiUsageLog entry, long startNanos) {
    if (aiUsageLogRepository == null) {
      return;
    }
    String tenant = resolveTenantIdOrDefault();
    AiQuota quotaEntity =
        aiQuotaRepository != null ? aiQuotaRepository.findById(tenant).orElse(null) : null;
    long monthlyTokenLimit = effectiveMonthlyTokenLimit(quotaEntity);
    long dailyRequestLimit = effectiveDailyRequestLimit(quotaEntity);

    ZoneId zone = ZoneId.systemDefault();
    Date monthStart = Date.from(LocalDate.now(zone).withDayOfMonth(1).atStartOfDay(zone).toInstant());
    List<Object[]> monthRows = aiUsageLogRepository.aggregateSince(monthStart);
    Object[] month = (monthRows != null && !monthRows.isEmpty()) ? monthRows.get(0) : null;
    long monthlyTokensUsed = toLong(month, 6);

    if (monthlyTokensUsed >= monthlyTokenLimit) {
      String msg =
          "Aylık AI token kotası doldu ("
              + monthlyTokensUsed
              + " / "
              + monthlyTokenLimit
              + " token). Limit artışı için Süper Admin ile iletişime geçin.";
      recordError(entry, startNanos, 429, "MONTHLY_TOKEN_QUOTA_EXCEEDED", msg);
      throw new AiServiceException(msg);
    }

    if (spec.stepOrder() <= 1) {
      Date dayStart = Date.from(LocalDate.now(zone).atStartOfDay(zone).toInstant());
      List<Object[]> dayRows = aiUsageLogRepository.aggregateSince(dayStart);
      Object[] day = (dayRows != null && !dayRows.isEmpty()) ? dayRows.get(0) : null;
      long dailyRequestsUsed = toLong(day, 1);
      if (dailyRequestsUsed >= dailyRequestLimit) {
        String msg =
            "Günlük AI istek kotası doldu ("
                + dailyRequestsUsed
                + " / "
                + dailyRequestLimit
                + " istek). Yarın tekrar deneyin veya limit artışı için Süper Admin ile iletişime geçin.";
        recordError(entry, startNanos, 429, "DAILY_REQUEST_QUOTA_EXCEEDED", msg);
        throw new AiServiceException(msg);
      }
    }
  }

  private record GeminiCallSpec(
      String requestId,
      int stepOrder,
      String endpoint,
      String action,
      String userInput,
      String prompt,
      String model) {
    /** Global modelle çağrı (model override yok). */
    GeminiCallSpec(String requestId, int stepOrder, String endpoint, String action, String userInput, String prompt) {
      this(requestId, stepOrder, endpoint, action, userInput, prompt, null);
    }
  }

  private record GeminiCallResult(String text, AiUsageLog logEntry) {}

  private AiUsageLog newLogEntry(GeminiCallSpec spec, String model) {
    return AiUsageLog.builder()
        .requestId(spec.requestId())
        .stepOrder(spec.stepOrder())
        .endpoint(spec.endpoint())
        .action(spec.action())
        .model(model)
        .username(resolveCurrentUsername())
        .tenantId(TenantContext.getTenantId())
        .userInput(spec.userInput())
        .promptText(logText(spec.action(), spec.prompt()))
        .promptChars(spec.prompt() != null ? spec.prompt().length() : 0)
        .responseChars(0)
        .inputTokens(0)
        .outputTokens(0)
        .thoughtTokens(0)
        .cachedTokens(0)
        .totalTokens(0)
        .durationMs(0L)
        .status("ERROR")
        .build();
  }

  /** Kota + API anahtarı kontrolü; başarısızsa log yazar ve fırlatır. */
  private void preflight(GeminiCallSpec spec, AiUsageLog entry, long startNanos) {
    ensureWithinQuota(spec, entry, startNanos);

    if (apiKey.isBlank()) {
      recordError(
          entry,
          startNanos,
          null,
          "API_KEY_MISSING",
          "Gemini API anahtarı yapılandırılmamış. Lütfen sistem yöneticisiyle iletişime geçin.");
      throw new AiServiceException(
          "Gemini API anahtarı yapılandırılmamış. Lütfen sistem yöneticisiyle iletişime geçin.");
    }
  }

  private GeminiCallResult callGemini(GeminiCallSpec spec) {
    long startNanos = System.nanoTime();
    // Override boş/blank ise global modele düş
    String model = spec.model() == null || spec.model().isBlank() ? modelName : spec.model().strip();
    AiUsageLog entry = newLogEntry(spec, model);
    preflight(spec, entry, startNanos);

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("model", model);
    body.put("input", spec.prompt());
    body.put("store", false);

    try {
      String rawResponse = restClient.post()
          .uri(INTERACTIONS_URL)
          .header("x-goog-api-key", apiKey)
          .contentType(MediaType.APPLICATION_JSON)
          .accept(MediaType.APPLICATION_JSON)
          .body(body)
          .retrieve()
          .body(String.class);

      long elapsedMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();
      entry.setDurationMs(elapsedMs);
      entry.setHttpStatus(200);

      if (rawResponse == null || rawResponse.isBlank()) {
        recordError(entry, startNanos, 200, "EMPTY_RESPONSE", "AI servisinden boş yanıt döndü.");
        throw new AiServiceException("AI servisinden boş yanıt döndü.");
      }

      JsonNode root = objectMapper.readTree(rawResponse);
      populateTokenUsage(entry, root);

      String extracted = extractTextFromInteraction(root);
      if (extracted == null || extracted.isBlank()) {
        recordError(entry, startNanos, 200, "EMPTY_TEXT", "AI servisinden metin çıktısı alınamadı.");
        throw new AiServiceException("AI servisinden metin çıktısı alınamadı.");
      }

      entry.setResponseText(logText(entry.getAction(), extracted));
      entry.setResponseChars(extracted.length());
      entry.setStatus("SUCCESS");
      return new GeminiCallResult(extracted, entry);

    } catch (BaseException e) {
      throw e;
    } catch (Exception e) {
      throw mapFailure(e, entry, startNanos);
    }
  }

  /** Upstream/bağlantı/beklenmeyen hatayı loglar ve istemciye dönecek 422 istisnasına çevirir. */
  private AiServiceException mapFailure(Exception ex, AiUsageLog entry, long startNanos) {
    if (ex instanceof RestClientResponseException e) {
      int status = e.getStatusCode().value();
      String rawErrorBody = sanitizeErrorText(e.getResponseBodyAsString());
      if (rawErrorBody != null && !rawErrorBody.isBlank()) {
        entry.setResponseText(rawErrorBody);
        entry.setResponseChars(rawErrorBody.length());
      }
      String upstreamDetail = extractUpstreamErrorMessage(rawErrorBody);
      log.error("[AiService] Gemini API HTTP hatası: status={}, detail={}", status, upstreamDetail);

      if (status == 402) {
        String msg =
            "Gemini API ön ödemeli (prepay) kredisi tükenmiş (HTTP 402). Lütfen Google AI Studio (https://ai.studio/projects) üzerinden kredi yükleyin veya faturalandırmasız (Free Tier) bir proje API anahtarı kullanın.";
        recordError(
            entry,
            startNanos,
            status,
            "PREPAY_CREDITS_DEPLETED",
            upstreamDetail != null ? msg + " (" + upstreamDetail + ")" : msg);
        return new AiServiceException(msg);
      }
      if (status == 400 || status == 401 || status == 403) {
        if (rawErrorBody != null
            && (rawErrorBody.contains("API_KEY")
                || rawErrorBody.toLowerCase().contains("api key")
                || status == 401
                || status == 403)) {
          String msg = "Gemini API anahtarı geçersiz veya yetkisiz. Lütfen sistem yöneticisiyle iletişime geçin.";
          recordError(
              entry,
              startNanos,
              status,
              "INVALID_API_KEY",
              upstreamDetail != null ? msg + " (" + upstreamDetail + ")" : msg);
          return new AiServiceException(msg);
        }
      }
      if (status == 429) {
        String msg = "AI istek kotası aşıldı. Lütfen biraz bekleyip tekrar deneyin.";
        recordError(
            entry,
            startNanos,
            status,
            "RATE_LIMIT",
            upstreamDetail != null ? msg + " (" + upstreamDetail + ")" : msg);
        return new AiServiceException(msg);
      }
      String msg =
          upstreamDetail != null
              ? "AI üretimi sırasında hata oluştu (HTTP " + status + "): " + upstreamDetail
              : "AI üretimi sırasında bir hata oluştu (HTTP " + status + ").";
      recordError(entry, startNanos, status, "HTTP_" + status, msg);
      return new AiServiceException(msg);
    }
    if (ex instanceof RestClientException) {
      log.error("[AiService] Gemini API bağlantı hatası: {}", ex.getClass().getSimpleName());
      String msg = "AI servisine şu anda ulaşılamıyor. Lütfen tekrar deneyin.";
      recordError(entry, startNanos, null, "NETWORK_ERROR", msg);
      return new AiServiceException(msg);
    }
    log.error("[AiService] Beklenmeyen AI hatası: {}", ex.getClass().getSimpleName());
    String msg = "Üretim sırasında beklenmeyen bir hata oluştu.";
    recordError(entry, startNanos, null, "UNEXPECTED_ERROR", msg);
    return new AiServiceException(msg);
  }

  private void recordSuccess(AiUsageLog entry, String parsedOutput) {
    if (aiUsageLogWriter == null || entry == null) {
      return;
    }
    entry.setStatus("SUCCESS");
    entry.setParsedOutput(logText(entry.getAction(), parsedOutput));
    aiUsageLogWriter.save(entry);
  }

  /** RAG kayıtlarında log metnini kısaltır; diğer action'larda olduğu gibi bırakır. */
  static String logText(String action, String text) {
    if (text == null || action == null || !action.startsWith("rag-")) {
      return text;
    }
    return truncate(text, MAX_LOGGED_PROMPT_CHARS);
  }

  private void recordParseFailure(AiUsageLog entry, String errorCode, String errorMessage) {
    if (aiUsageLogWriter == null || entry == null) {
      return;
    }
    entry.setStatus("ERROR");
    entry.setErrorCode(errorCode);
    entry.setErrorMessage(errorMessage);
    aiUsageLogWriter.save(entry);
  }

  private void recordError(
      AiUsageLog entry, long startNanos, Integer httpStatus, String errorCode, String errorMessage) {
    if (aiUsageLogWriter == null || entry == null) {
      return;
    }
    entry.setDurationMs(Duration.ofNanos(System.nanoTime() - startNanos).toMillis());
    entry.setHttpStatus(httpStatus);
    entry.setStatus("ERROR");
    entry.setErrorCode(errorCode);
    entry.setErrorMessage(errorMessage);
    aiUsageLogWriter.save(entry);
  }

  static void populateTokenUsage(AiUsageLog entry, JsonNode root) {
    if (entry == null || root == null) {
      return;
    }
    JsonNode usage = root.path("usage");
    if (usage.isMissingNode() || usage.isNull()) {
      return;
    }
    int input = usage.path("total_input_tokens").asInt(usage.path("promptTokenCount").asInt(0));
    int output = usage.path("total_output_tokens").asInt(usage.path("candidatesTokenCount").asInt(0));
    int thought = usage.path("total_thought_tokens").asInt(usage.path("thoughtsTokenCount").asInt(0));
    int cached = usage.path("total_cached_tokens").asInt(usage.path("cachedContentTokenCount").asInt(0));
    int total = usage.path("total_tokens").asInt(usage.path("totalTokenCount").asInt(input + output + thought));

    entry.setInputTokens(input);
    entry.setOutputTokens(output);
    entry.setThoughtTokens(thought);
    entry.setCachedTokens(cached);
    entry.setTotalTokens(total);
  }

  static String extractTextFromInteraction(JsonNode root) {
    if (root == null) {
      return null;
    }
    if (root.hasNonNull("output_text") && !root.path("output_text").asString("").isBlank()) {
      return root.path("output_text").asString("");
    }
    JsonNode steps = root.path("steps");
    if (steps.isArray()) {
      StringBuilder sb = new StringBuilder();
      for (JsonNode step : steps) {
        if ("model_output".equals(step.path("type").asString(""))) {
          JsonNode contents = step.path("content");
          if (contents.isArray()) {
            for (JsonNode item : contents) {
              if ("text".equals(item.path("type").asString("")) || item.hasNonNull("text")) {
                sb.append(item.path("text").asString(""));
              }
            }
          }
        }
      }
      if (!sb.isEmpty()) {
        return sb.toString();
      }
    }
    // Fallback for legacy candidates structure if ever returned
    JsonNode candidates = root.path("candidates");
    if (candidates.isArray() && !candidates.isEmpty()) {
      JsonNode parts = candidates.get(0).path("content").path("parts");
      if (parts.isArray() && !parts.isEmpty()) {
        return parts.get(0).path("text").asString(null);
      }
    }
    return null;
  }

  private static DtoAiUsageLog toDto(AiUsageLog entity) {
    return DtoAiUsageLog.builder()
        .id(entity.getId())
        .createdAt(entity.getCreatedAt())
        .requestId(entity.getRequestId())
        .stepOrder(entity.getStepOrder())
        .endpoint(entity.getEndpoint())
        .action(entity.getAction())
        .model(entity.getModel())
        .username(entity.getUsername())
        .tenantId(entity.getTenantId())
        .userInput(entity.getUserInput())
        .promptText(entity.getPromptText())
        .responseText(entity.getResponseText())
        .parsedOutput(entity.getParsedOutput())
        .promptChars(entity.getPromptChars())
        .responseChars(entity.getResponseChars())
        .inputTokens(entity.getInputTokens())
        .outputTokens(entity.getOutputTokens())
        .thoughtTokens(entity.getThoughtTokens())
        .cachedTokens(entity.getCachedTokens())
        .totalTokens(entity.getTotalTokens())
        .durationMs(entity.getDurationMs())
        .status(entity.getStatus())
        .httpStatus(entity.getHttpStatus())
        .errorCode(entity.getErrorCode())
        .errorMessage(entity.getErrorMessage())
        .build();
  }

  private static String resolveCurrentUsername() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth == null || !auth.isAuthenticated() || "anonymousUser".equals(auth.getPrincipal())) {
      return null;
    }
    return auth.getName();
  }

  private String toJsonSafe(Object obj) {
    try {
      return objectMapper.writeValueAsString(obj);
    } catch (Exception e) {
      return obj != null ? obj.toString() : null;
    }
  }

  private static String newRequestId() {
    return UUID.randomUUID().toString();
  }

  private static String trimToNull(String value) {
    if (value == null || value.trim().isEmpty()) {
      return null;
    }
    return value.trim();
  }

  private static String truncate(String text, int maxLen) {
    if (text == null || text.length() <= maxLen) {
      return text;
    }
    return text.substring(0, maxLen) + "...";
  }

  private static long toLong(Object[] row, int idx) {
    if (row == null || idx >= row.length || row[idx] == null) {
      return 0L;
    }
    if (row[idx] instanceof Number n) {
      return n.longValue();
    }
    return Long.parseLong(row[idx].toString());
  }

  private static double toDouble(Object[] row, int idx) {
    if (row == null || idx >= row.length || row[idx] == null) {
      return 0.0;
    }
    if (row[idx] instanceof Number n) {
      return n.doubleValue();
    }
    return Double.parseDouble(row[idx].toString());
  }

  private static String requireNonBlank(String value, String message) {
    if (value == null || value.trim().isEmpty()) {
      throw new BadRequestException(message);
    }
    return value.trim();
  }

  private static String stripHtmlForPrompt(String html, int maxLen) {
    if (html == null || html.isBlank()) {
      return "";
    }
    String text = Jsoup.parse(html).text().replaceAll("\\s+", " ").trim();
    if (text.length() > maxLen) {
      return text.substring(0, maxLen);
    }
    return text;
  }

  static String stripCodeFences(String input) {
    if (input == null) {
      return "";
    }
    return input.trim()
        .replaceFirst("(?i)^```(?:json|html)?\\s*", "")
        .replaceFirst("(?i)\\s*```$", "")
        .trim();
  }

  static String sanitizeArticleHtml(String html, String fallbackAlt) {
    if (html == null || html.isBlank()) {
      return "";
    }
    Safelist safelist =
        Safelist.none()
            .addTags("h1", "h2", "h3", "p", "ul", "ol", "li", "strong", "em", "blockquote", "img")
            .addAttributes("img", "src", "alt", "width", "height", "loading")
            .addProtocols("img", "src", "http", "https");

    String cleaned = Jsoup.clean(html, "", safelist, new Document.OutputSettings().prettyPrint(false));
    Document doc = Jsoup.parseBodyFragment(cleaned);
    doc.outputSettings().prettyPrint(false);

    int imgCount = 0;
    for (Element img : doc.select("img")) {
      String src = img.attr("src").trim();
      if (!src.startsWith("https://image.pollinations.ai/prompt/") || imgCount >= 3) {
        Element parent = img.parent();
        img.remove();
        if (parent != null && "p".equalsIgnoreCase(parent.tagName()) && parent.text().isBlank() && parent.children().isEmpty()) {
          parent.remove();
        }
        continue;
      }
      imgCount++;
      if (img.attr("alt").isBlank()) {
        img.attr("alt", fallbackAlt != null && !fallbackAlt.isBlank() ? fallbackAlt : "Makale görseli");
      }
      if (img.attr("width").isBlank()) {
        img.attr("width", "1200");
      }
      if (img.attr("height").isBlank()) {
        img.attr("height", "675");
      }
      if (img.attr("loading").isBlank()) {
        img.attr("loading", "lazy");
      }
      Element parent = img.parent();
      if (parent == null || !"p".equalsIgnoreCase(parent.tagName())) {
        img.wrap("<p></p>");
      }
    }

    for (Element el : doc.select("h1, h2, h3, p, ul, ol, li, strong, em, blockquote")) {
      if (el.text().isBlank() && el.select("img").isEmpty()) {
        el.remove();
      }
    }

    return doc.body().html().replaceAll("(\\r?\\n){3,}", "\n\n").trim();
  }

  private String sanitizeErrorText(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    String cleaned = raw.trim();
    if (!apiKey.isBlank()) {
      cleaned = cleaned.replace(apiKey, "[REDACTED_API_KEY]");
    }
    cleaned = cleaned.replaceAll("AIza[0-9A-Za-z_\\-]{20,}", "[REDACTED_API_KEY]");
    cleaned = cleaned.replaceAll("AQ\\.[0-9A-Za-z_\\-]{20,}", "[REDACTED_API_KEY]");
    return cleaned;
  }

  private String extractUpstreamErrorMessage(String sanitizedBody) {
    if (sanitizedBody == null || sanitizedBody.isBlank()) {
      return null;
    }
    try {
      JsonNode root = objectMapper.readTree(sanitizedBody);
      JsonNode errNode = root.isArray() && !root.isEmpty() ? root.get(0).path("error") : root.path("error");
      if (!errNode.isMissingNode() && errNode.hasNonNull("message")) {
        return truncate(errNode.path("message").asString("").trim(), 400);
      }
    } catch (Exception ignored) {
      // ignore non-json error body
    }
    return null;
  }

  public static class AiServiceException extends BaseException {
    public AiServiceException(String message) {
      super(message, HttpStatus.UNPROCESSABLE_ENTITY, "AI_GENERATION_FAILED");
    }
  }
}
