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
   soru → embed ("task: question answering | query: …")
   → HNSW kosinüs top-K (varsayılan 6) → eşik (varsayılan 0.55) altı atılır
   → hiç kaynak yoksa LLM'e GİDİLMEZ: "bilgi yok"
   → numaralı <kaynak id=postId> blokları + "yalnız kaynaklardan cevapla" prompt'u (gemini-3.8-flash)
   → JSON {answer, citations} → guardrail: yalnız getirilen postId'ler kalır, metindeki izinsiz [id]'ler silinir
   → geçerli atıf kalmazsa cevap "bilgi yok" olur
```

- **Kota + log:** Her embedding ve cevap çağrısı mevcut `AiService` üzerinden gider → `ai_quota`
  (aylık token / günlük istek) kontrolü ve `ai_usage_logs` kaydı. Yeni `action` değerleri:
  `rag-embed-query`, `rag-embed-post`, `rag-answer`. Bir soru = aynı `request_id` altında 2 satır
  (adım 1 embed, adım 2 cevap). Yeniden indeksleme = tek `request_id`, her yazı bir adım (günlük
  istek kotası yalnız 1. adımda kontrol edilir; aylık token kotası her adımda).
- **Embedding token'ı:** Gemini `usageMetadata.promptTokenCount` dönmezse ~4 karakter/token tahmini
  yazılır. `/ai/quota`'daki USD tahmini tüm token'lara flash tarifesini uygular (embedding için
  gerçek maliyetten yüksek gösterir).
- **Tenant izolasyonu:** DB-per-tenant; arama ve indeksleme aktif `TenantContext` DB'sinde çalışır.
  Async işe tenant + kullanıcı kimliği taşınır, iş bitince temizlenir.
- **Entity yok (bilinçli):** `post_embeddings` JDBC ile yönetilir (`PostEmbeddingRepository`).
  Böylece prod `ddl-auto=validate` tabloyu aramaz; pgvector imajı / migration uygulanmadan backend
  yine açılır, yalnız RAG uçları `422 RAG_INDEX_UNAVAILABLE` döner.
- **Kapsam:** Tüm yazılar (taslak dahil) indekslenir — özellik yalnız panelde. İçeriği boş yazılar
  indekslenmez. Yazı başına en fazla 200 parça (~240 bin karakter).

## Yapılandırma (`application.properties` / env)

| Anahtar | Env | Varsayılan | Not |
|---|---|---|---|
| `app.ai.gemini.embedding-model` | `GEMINI_EMBEDDING_MODEL` | `gemini-embedding-2` | Değişirse `reindex?force=true` (vektör uzayları uyumsuz) |
| `app.ai.rag.auto-index` | `AI_RAG_AUTO_INDEX` | `true` | Yazı kaydında otomatik indeksleme |
| `app.ai.rag.top-k` | `AI_RAG_TOP_K` | `6` | 1–20 |
| `app.ai.rag.min-score` | `AI_RAG_MIN_SCORE` | `0.55` | Kosinüs benzerlik eşiği — canlı veriyle kalibre edin (cevaptaki `sources[].score`) |

Boyut **768** sabittir (`AiRagService.DIMENSIONS` = migration'daki `vector(768)`); değiştirmek migration ister.

## Rollout (sıra önemli DEĞİL ama önerilen sıra bu)

Backend, tablo yokken de açılır; bu yüzden backend push'u ile DB adımları birbirini bloklamaz.

1. **İmajı üret:** `docker/postgres-pgvector/**` main'e girince veya elle
   *Actions → "Postgres pgvector Image" → Run workflow*. İş, imajı derler, duman testi
   (musl, `CREATE EXTENSION vector`, HNSW kosinüs sorgusu) yapar ve
   `ghcr.io/huseyindol/elly-postgres-pgvector:16-alpine-pgvector0.8.7` olarak iter.
   GHCR paketi özel ise `ghcr-secret`'in okuma yetkisi olduğundan emin olun (elly-app ile aynı secret).
2. **Ön kontrol + yedek** (sunucuda):
   ```bash
   kubectl exec postgres-tenant1-0 -n elly -- postgres --version      # 16.x olmalı
   kubectl exec postgres-tenant1-0 -n elly -- sh -c 'psql -U "$POSTGRES_USER" -d elly_tenant1 -Atc "SELECT datcollate, datlocprovider FROM pg_database WHERE datname = current_database()"'
   kubectl create job --from=cronjob/postgres-backup pre-pgvector-$(date +%s) -n elly
   ```
   `datlocprovider = c` (libc) beklenir: Alpine→Alpine geçişte musl collation davranışı aynıdır.
   `i` (ICU) çıkarsa, açılışta "collation version mismatch" uyarısı görülürse ilgili DB'de
   `REINDEX DATABASE` + `ALTER DATABASE … REFRESH COLLATION VERSION` planlayın.
3. **İmajı uygula** (her StatefulSet bir kez yeniden başlar — birkaç saniye DB kesintisi):
   ```bash
   kubectl apply -f k8s/2c-postgres.yaml
   kubectl rollout status statefulset/postgres-tenant1 -n elly
   kubectl rollout status statefulset/postgres-tenant2 -n elly
   ```
   PVC aynı kalır; PG major sürümü (16) aynı olduğundan veri dizini olduğu gibi açılır.
4. **Migration** (her tenant DB'si; `CREATE EXTENSION vector` süperkullanıcı ister — pgvector
   "trusted" değil; bu imajlarda `POSTGRES_USER` süperkullanıcıdır ve uygulama da aynı kullanıcıyı kullanır):
   ```bash
   for t in 1 2; do
     kubectl exec -i postgres-tenant$t-0 -n elly -- sh -c "psql -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d elly_tenant$t" \
       < src/main/resources/migration/db-migration-rag-post-embeddings.sql
   done
   ```
   Yeni tenant eklenince aynı dosya o DB'ye de uygulanmalı (idempotent).
5. **Backend deploy** (normal akış: main push → deploy.yml).
6. **İlk indeksleme:** panelden ya da `POST /api/v1/ai/rag/reindex` (ADMIN+) → `GET /api/v1/ai/rag/status`
   ile `indexedPosts/totalPosts` izlenir.

Yedekleme (`k8s/7-backup-cronjob.yaml`) değişmez: `pg_dump` istemcisi vektörleri metin olarak döker;
geri yükleme hedefinde pgvector'lü imaj olmalıdır.

## Geri dönüş (rollback)

Eski imajda `vector` kütüphanesi yoktur; uzantı DB'de kalırsa tabloya dokunan her şey (pg_dump dahil)
hata verir. Bu yüzden **önce veriyi kaldır, sonra imajı geri al**:

```bash
for t in 1 2; do
  kubectl exec -i postgres-tenant$t-0 -n elly -- sh -c "psql -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d elly_tenant$t" <<'SQL'
DROP TABLE IF EXISTS post_embeddings;
DROP EXTENSION IF EXISTS vector;
SQL
done
# k8s/2c-postgres.yaml'da image'ı postgres:16-alpine'a döndür (imagePullSecrets kalabilir)
kubectl apply -f k8s/2c-postgres.yaml
```

Backend geri alınmak zorunda değildir: tablo yoksa RAG uçları `422 RAG_INDEX_UNAVAILABLE` döner,
otomatik indeksleme sessizce atlanır, diğer her şey çalışır.

## Doğrulama

- Birim: `RagTextChunkerTest`, `AiRagServiceTest`, `AiServiceTest` (embedding/üretim).
- Gerçek pgvector ile SQL + migration (varsayılan atlanır, atılabilir DB ister):
  `RAG_PG_TEST_URL=jdbc:postgresql://127.0.0.1:55432/rag_it ./mvnw test -Dtest=PostEmbeddingRepositoryPgTest`
