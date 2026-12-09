-- =============================================================================
-- Migration: RAG — yazı (Post) embedding'leri (pgvector + HNSW)
-- Versiyon : 2026-12-09
-- Hedef    : HER tenant DB (elly_tenant1, elly_tenant2, ...)
-- Önkoşul  : Postgres imajında pgvector kurulu olmalı
--            (ghcr.io/huseyindol/elly-postgres-pgvector — docker/postgres-pgvector/Dockerfile)
-- Yetki    : CREATE EXTENSION vector SÜPERKULLANICI ister (pgvector "trusted" değildir).
--            postgres:*-alpine imajında POSTGRES_USER süperkullanıcıdır; bu kullanıcıyla çalıştırın.
-- İdempotent: tekrar çalıştırılabilir.
--
-- Uygulama (her tenant için):
--   kubectl exec -i postgres-tenant1-0 -n elly -- sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d elly_tenant1' \
--     < src/main/resources/migration/db-migration-rag-post-embeddings.sql
--   kubectl exec -i postgres-tenant2-0 -n elly -- sh -c 'psql -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d elly_tenant2' \
--     < src/main/resources/migration/db-migration-rag-post-embeddings.sql
--
-- Geri alma (yalnız RAG verisini siler; yazılara dokunmaz):
--   DROP TABLE IF EXISTS post_embeddings;  -- ardından isteğe bağlı: DROP EXTENSION IF EXISTS vector;
-- =============================================================================

BEGIN;

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS post_embeddings (
  id            BIGSERIAL    PRIMARY KEY,
  created_at    TIMESTAMP(6) NOT NULL DEFAULT now(),
  updated_at    TIMESTAMP(6) NOT NULL DEFAULT now(),
  post_id       BIGINT       NOT NULL REFERENCES posts (id) ON DELETE CASCADE,
  chunk_index   INTEGER      NOT NULL,
  content       TEXT         NOT NULL,
  -- sha256(model | boyut | başlık | parça) — değişmeyen içerik yeniden embed edilmez
  content_hash  VARCHAR(64)  NOT NULL,
  model         VARCHAR(60)  NOT NULL,
  -- Boyut AiRagService.DIMENSIONS (768) ile aynı olmalı
  embedding     vector(768)  NOT NULL,
  CONSTRAINT uk_post_embeddings_post_chunk UNIQUE (post_id, chunk_index)
);

-- Kosinüs benzerliği için HNSW (sorgu: ORDER BY embedding <=> :q LIMIT k).
-- Not: model kolonuna ayrı B-tree index KONMADI — planlayıcıyı HNSW yerine tam taramaya itiyor.
CREATE INDEX IF NOT EXISTS idx_post_embeddings_embedding_hnsw
  ON post_embeddings USING hnsw (embedding vector_cosine_ops);

COMMIT;
