# RAG — Admin "İçeriğe Sor" (pgvector + Gemini embedding)

Admin panelinde sorulan soruya, tenant'ın **yazılarından (Post)** bulunan ilgili parçalarla, kaynak
linkli cevap üretir. API sözleşmesi: [`NEXTJS_API_GUIDE.md` → RAG](./NEXTJS_API_GUIDE.md#rag--içeriğe-sor-pgvector).

## Mimari özet

```
Post kaydet/güncelle ──(commit sonrası, async, tek iş parçacığı)──► indexPost
   HTML → Jsoup düz metin → ~1200 karakter, 200 örtüşmeli parçalar
   sha256(model|768|başlık|parça) değişmediyse atla
   Gemini batchEmbedContents (gemini-embedding-2, 768 boyut, "title: … | text: …")
   post_embeddings: sil + ekle (transaction)

POST /api/v1/ai/rag/ask
   indeks bu model için boşsa (yazı var, parça yok) → 422 RAG_INDEX_UNAVAILABLE
   soru → embed ("task: question answering | query: …")
   → HNSW kosinüs top-K (varsayılan 6) → eşik (varsayılan 0.55) altı atılır
   → hiç kaynak yoksa LLM'e GİDİLMEZ: "bilgi yok"
   → istek başına rastgele nonce'lu <kaynak-xxxxxxxx id=postId> blokları (veri içindeki < > nötrlenir)
     + "yalnız kaynaklardan cevapla" prompt'u (`app.ai.rag.answer-model`, varsayılan gemini-3.5-flash-lite)
   → JSON {answer, citations} → guardrail: yalnız getirilen postId'ler atıf sayılır; cevaptan HTML
     silinir, 2000 karakterle kesilir; geçerli atıf yoksa (veya cevap "bilgi yok" ise) answered=false
```

- **Kota + log:** Her embedding ve cevap çağrısı mevcut `AiService` üzerinden gider → `ai_quota`
  (aylık token / günlük istek) kontrolü ve `ai_usage_logs` kaydı. `action` değerleri:
  `rag-embed-query`, `rag-embed-post`, `rag-answer`.
  - Bir soru = aynı `request_id` altında 2 satır (adım 1 embed, adım 2 cevap) = **1 günlük istek**.
  - İndekslenen her yazı = ayrı `request_id`, adım 1 = **1 günlük istek** (otomatik indeksleme ve
    tam yeniden indeksleme aynı). Günlük istek veya aylık token kotası dolunca yeniden indeksleme
    **durur**, sebep `status.lastError`'a yazılır; kalan yazılar ertesi gün / limit artışı sonrası
    `reindex` ile tamamlanır (değişmeyenler atlanır).
  - RAG log satırlarında prompt/yanıt metni **2000 karaktere kısaltılır** (yazı içerikleri log
    tablosuna kopyalanmasın); `promptChars`/`responseChars` gerçek uzunluğu tutar. Diğer AI
    uçlarının logları değişmedi.
- **Embedding token'ı:** Gemini `usageMetadata.promptTokenCount` dönmezse ~4 karakter/token tahmini
  yazılır. `/ai/quota`'daki USD tahmini tüm token'lara flash tarifesini uygular (embedding için
  gerçek maliyetten yüksek gösterir).
- **Tenant izolasyonu:** DB-per-tenant; arama ve indeksleme aktif `TenantContext` DB'sinde çalışır.
  Async işe tenant + kullanıcı kimliği taşınır, iş bitince temizlenir.
- **Kapsam:** Tüm yazılar (**taslaklar dahil**) indekslenir — özellik yalnız panelde, panel
  kullanıcıları taslakları zaten görür. İçeriği boş yazılar indekslenmez. Yazı başına en fazla 200
  parça (~240 bin karakter).

### Neden JPA entity yok?

`post_embeddings` bilinçli olarak JDBC ile yönetilir (`PostEmbeddingRepository`, `com.cms.repository`):

1. `vector` tipinin Hibernate'te yerleşik karşılığı yok (ek `hibernate-vector` bağımlılığı gerekirdi).
2. Prod `ddl-auto=validate` her entity'nin tablosunu arar: entity olsaydı pgvector imajı + migration
   uygulanmadan backend **hiç açılmazdı**; main'e push doğrudan deploy tetiklediği için riskli.
   JDBC ile backend her durumda açılır, tablo yoksa yalnız RAG uçları `422 RAG_INDEX_UNAVAILABLE` döner.
3. Tüm sorgular zaten native (vektör cast'i ve `<=>` ile KNN); entity bir şey kazandırmıyordu.

### Pod-yerel durum (bilinen sınır)

İndeksleme kuyruğu (tek iş parçacığı, en fazla 500 iş), `pendingTasks`, `lastError` ve "yeniden
indeksleme sürüyor" kilidi **pod belleğindedir**:

- Pod yeniden başlarsa kuyruktaki işler ve `lastError` kaybolur. **Onarım:** `POST /api/v1/ai/rag/reindex`
  (değişmeyen yazılar atlandığı için ucuzdur).
- HPA'nın açtığı ek pod (en fazla 1) kendi kuyruğunu tutar; aynı yazı iki pod'da aynı anda
  indekslenirse biri tekillik ihlaliyle başarısız olur ve loglanır — sonraki kayıt/reindex düzeltir.
  (Pod'lar arası kilit ve upsert: backlog.)

## Yapılandırma (`application.properties` / env)

| Anahtar | Env | Varsayılan | Not |
|---|---|---|---|
| `app.ai.gemini.embedding-model` | `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-2` | Değişirse `reindex?force=true` (vektör uzayları uyumsuz; o zamana kadar `ask` 422 döner) |
| `app.ai.rag.auto-index` | `AI_RAG_AUTO_INDEX` | `true` | Yazı kaydında otomatik indeksleme |
| `app.ai.rag.top-k` | `AI_RAG_TOP_K` | `6` | 1–20 |
| `app.ai.rag.min-score` | `AI_RAG_MIN_SCORE` | `0.55` | Kosinüs benzerlik eşiği — canlı veriyle kalibre edin (cevaptaki `sources[].score`) |
| `app.ai.rag.answer-model` | `AI_RAG_ANSWER_MODEL` | `gemini-3.5-flash-lite` | Yalnız cevap üretimi; global `app.ai.gemini.model` (gemini-3.8-flash) 44–150+ sn sürüp 90 sn read-timeout / Cloudflare 100 sn sınırına takıldığı için ayrı hızlı model. Boşsa global modele düşer; `ai_usage_logs.model`'e kullanılan model yazılır |

Boyut **768** sabittir (`AiRagService.DIMENSIONS` = migration'daki `vector(768)`); değiştirmek migration ister.

## İmaj

`docker/postgres-pgvector/Dockerfile`: `postgres:16.16-alpine` (**digest ile sabit**) + pgvector 0.8.7
(SHA-256 doğrulamalı kaynak, `OPTFLAGS=""` → CPU'ya özel komut yok, `with_llvm=no`). Sürümler yalnız
Dockerfile ARG'larında tanımlıdır; CI etiketi bunlardan üretir: `16.16-alpine-pgvector0.8.7`.
Etiket **değişmez**: GHCR'da varsa CI üzerine yazmaz. Yeni sürüm = Dockerfile'da yeni değer = yeni
etiket → `k8s/2c-postgres.yaml` elle güncellenir.

Taban sürüm seçimi: prod'daki mevcut sürümle karşılaştırın (adım 2). **Major aynı (16) olmalı;**
minor'ın geriye gitmemesi önerilir (16.x içinde veri dizini uyumlu).

## Rollout

> Komutlar **repo checkout'u + prod kubeconfig'i olan makineden** çalıştırılır (SQL dosyası stdin ile
> pod'a aktarılır; sunucuda repo yoktur). Sunucuda çalışıyorsanız `kubectl` yerine `sudo kubectl`
> kullanın ve dosyayı önce sunucuya kopyalayın.
>
> Backend tablo yokken de açıldığı için backend push'u DB adımlarını beklemek zorunda değildir.

```bash
NS=elly
IMG=ghcr.io/huseyindol/elly-postgres-pgvector:16.16-alpine-pgvector0.8.7
MIG=src/main/resources/migration/db-migration-rag-post-embeddings.sql
```

**1. İmajı üret.** `docker/postgres-pgvector/**` main'e girince veya elle *Actions → "Postgres pgvector
Image" → Run workflow*. İş imajı bir kez derler, aynı imajı duman testinden geçirir (PG sürümü, musl,
`CREATE EXTENSION vector` + sürüm, HNSW kosinüs sorgusu) ve iter. Log'daki digest'i not edin.

**2. Ön kontroller — iki tenant için de:**
```bash
for t in 1 2; do
  kubectl exec postgres-tenant$t-0 -n $NS -- postgres --version
  kubectl exec postgres-tenant$t-0 -n $NS -- sh -c \
    "psql -U \"\$POSTGRES_USER\" -d elly_tenant$t -Atc \"SELECT datcollate, datlocprovider FROM pg_database WHERE datname = current_database()\""
done
```
- Sürüm 16.x olmalı ve imajdaki 16.16'dan büyük olmamalı.
- `datlocprovider = c` (libc) beklenir: Alpine→Alpine geçişte musl collation davranışı aynıdır.
  `i` (ICU) çıkarsa açılışta "collation version mismatch" uyarısına bakın; gerekirse
  `REINDEX DATABASE` + `ALTER DATABASE … REFRESH COLLATION VERSION` planlayın.

**3. İmajı node'a önceden çek ve pull secret'ını sına** (tek node K3s: çekilen imaj önbellekte kalır,
StatefulSet yeniden başlarken indirme beklenmez):
```bash
kubectl run pgvector-pull-test -n $NS --rm -i --restart=Never --image=$IMG \
  --overrides='{"spec":{"imagePullSecrets":[{"name":"ghcr-secret"}]}}' \
  --command -- sh -c 'postgres --version && ls /usr/local/lib/postgresql/vector.so && ls /lib/ld-musl-*'
```
`ErrImagePull`/`ImagePullBackOff` → `ghcr-secret`'in bu pakete okuma yetkisi yok (GHCR paket
ayarlarından repo erişimi verin veya token'ı yenileyin). **Bu adım geçmeden devam etmeyin.**

**4. Yedek al ve BİTMESİNİ bekle:**
```bash
JOB=pre-pgvector-$(date +%s)
kubectl create job --from=cronjob/postgres-backup $JOB -n $NS
kubectl wait --for=condition=complete job/$JOB -n $NS --timeout=300s
kubectl logs -n $NS job/$JOB | grep -E "OK:|BAŞARISIZ|Toplam"
```
Her iki tenant için `✅ … OK: … (boyut)` satırı görülmeli ve boyut önceki gecelik yedeklerle
(`ls -lh` çıktısı) aynı mertebede olmalı. **Yedek tamamlanmadan / boyut şüpheliyken devam etmeyin.**

**5. Tenant'ları BİRER BİRER güncelle — önce tenant2, doğrula, sonra tenant1** (her StatefulSet bir kez
yeniden başlar; o tenant için birkaç saniyelik DB kesintisi):
```bash
kubectl diff  -f k8s/2c-postgres.yaml -l tenant=tenant2
kubectl apply -f k8s/2c-postgres.yaml -l tenant=tenant2
kubectl rollout status statefulset/postgres-tenant2 -n $NS --timeout=300s
kubectl exec postgres-tenant2-0 -n $NS -- sh -c \
  'psql -U "$POSTGRES_USER" -d elly_tenant2 -Atc "SELECT version(); SELECT count(*) FROM posts;"'
kubectl logs postgres-tenant2-0 -n $NS --tail=50 | grep -iE "error|fatal|collation" || true
# tenant2 sağlıklıysa (site/panel çalışıyor) aynısı tenant1 için:
kubectl apply -f k8s/2c-postgres.yaml -l tenant=tenant1
kubectl rollout status statefulset/postgres-tenant1 -n $NS --timeout=300s
```
PVC aynı kalır; major (16) aynı olduğundan veri dizini olduğu gibi açılır. `startupProbe` (30×5 sn)
uzun kurtarmada liveness'ın pod'u öldürmesini engeller.

**6. Migration — yine önce tenant2, sonra tenant1:**
```bash
for t in 2 1; do
  kubectl exec -i postgres-tenant$t-0 -n $NS -- \
    sh -c "psql -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d elly_tenant$t" < $MIG
done
```
- `CREATE EXTENSION vector` **süperkullanıcı** ister (pgvector "trusted" değil). Bu imajlarda
  `POSTGRES_USER` süperkullanıcıdır ve uygulama da aynı kullanıcıyı kullanır (secret'ta aynı değer).
- **Ayrı bir uygulama rolü kullanılırsa** (ileride), migration'dan sonra her tenant'ta:
  ```sql
  GRANT SELECT, INSERT, UPDATE, DELETE ON post_embeddings TO <uygulama_rolu>;
  GRANT USAGE, SELECT ON SEQUENCE post_embeddings_id_seq TO <uygulama_rolu>;
  ```
- Yeni tenant eklenince aynı dosya o DB'ye de uygulanmalı (idempotent).

**7. Backend deploy** (normal akış: main push → deploy.yml).

**8. İlk indeksleme:** panelden ya da `POST /api/v1/ai/rag/reindex` (ADMIN+) → `GET /api/v1/ai/rag/status`
ile `indexedPosts/totalPosts` ve `lastError` izlenir. Günlük istek kotası (varsayılan 250) yazı sayısından
azsa indeksleme kotada durur; ertesi gün tekrar `reindex` (kaldığı yerden devam eder) veya
`PUT /api/v1/ai/quota/limit` ile limit artırılır.

**Kaynak izleme:** Postgres limiti 512Mi. İlk reindex ve HNSW index büyürken
`kubectl top pod -n $NS -l component=database` ile bellek izlenmeli; OOMKilled görülürse limit artırılmalı.

## Geri dönüş (rollback)

Eski imajda `vector` kütüphanesi yoktur; uzantı DB'de kalırsa tabloya dokunan her şey (**pg_dump
dahil — gece yedeği de**) hata verir. Bu yüzden **önce veriyi kaldır, sonra imajı geri al**, yine birer birer:

```bash
for t in 2 1; do
  kubectl exec -i postgres-tenant$t-0 -n $NS -- sh -c "psql -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d elly_tenant$t" <<'SQL'
DROP TABLE IF EXISTS post_embeddings;
DROP EXTENSION IF EXISTS vector;
SQL
done
# k8s/2c-postgres.yaml'da image'ı postgres:16-alpine'a döndür (imagePullSecrets/startupProbe kalabilir)
kubectl apply -f k8s/2c-postgres.yaml -l tenant=tenant2   # doğrula, sonra:
kubectl apply -f k8s/2c-postgres.yaml -l tenant=tenant1
```

- Embedding'ler türetilmiş veridir; silinmeleri yazıları etkilemez, tekrar `reindex` ile üretilir.
- Backend geri alınmak zorunda değildir: tablo yoksa RAG uçları `422 RAG_INDEX_UNAVAILABLE` döner,
  otomatik indeksleme sessizce atlanır, diğer her şey çalışır.
- **Yedekler:** RAG etkinken alınan dump'lar `CREATE EXTENSION vector` + `post_embeddings` içerir;
  geri yükleme hedefi **pgvector'lü imaj** olmalıdır. Düz `postgres:16-alpine`'a yüklenecekse o
  bölüm hata verir (diğer tablolar yüklenir; `ON_ERROR_STOP` kullanmayın ya da dump'tan çıkarın).

## Doğrulama

- Birim: `RagTextChunkerTest`, `AiRagServiceTest`, `AiServiceTest` (embedding/üretim/log kısaltma),
  `PostServiceRagHookTest`, `AiRagControllerSecurityTest` (`@PreAuthorize`).
- Gerçek pgvector ile SQL + migration (varsayılan atlanır, atılabilir DB ister):
  `RAG_PG_TEST_URL=jdbc:postgresql://127.0.0.1:55432/rag_it ./mvnw test -Dtest=PostEmbeddingRepositoryPgTest`
