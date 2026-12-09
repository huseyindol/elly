package com.cms.repository;

import java.sql.Timestamp;
import java.util.Date;
import java.util.List;

import javax.sql.DataSource;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Repository;

import com.cms.dto.DtoAiRagChunk;
import com.cms.dto.DtoAiRagChunkHit;

/**
 * post_embeddings (pgvector) erişimi.
 *
 * <p>Bilinçli olarak JPA entity'si YOK: {@code vector} tipinin Hibernate karşılığı yok ve
 * prod {@code ddl-auto=validate} bir entity'yi şemada arardı — pgvector imajı + migration
 * uygulanmadan backend açılmazdı. JDBC ile tablo yoksa yalnız RAG özelliği devre dışı kalır
 * ({@link #isReady()}), uygulama ayağa kalkar. Routing DataSource kullanıldığı için sorgular
 * aktif {@code TenantContext} DB'sine gider.
 */
@Repository
public class PostEmbeddingRepository {

  private final NamedParameterJdbcTemplate jdbc;

  public PostEmbeddingRepository(DataSource dataSource) {
    this.jdbc = new NamedParameterJdbcTemplate(dataSource);
  }

  /** Tablo bu tenant DB'sinde var mı (migration uygulanmış mı). */
  public boolean isReady() {
    Boolean ready = jdbc.queryForObject(
        "SELECT to_regclass('post_embeddings') IS NOT NULL", new MapSqlParameterSource(), Boolean.class);
    return Boolean.TRUE.equals(ready);
  }

  /** Yazının mevcut parça hash'leri (chunk_index sırasıyla). */
  public List<String> findContentHashes(long postId) {
    return jdbc.queryForList(
        "SELECT content_hash FROM post_embeddings WHERE post_id = :postId ORDER BY chunk_index",
        new MapSqlParameterSource("postId", postId),
        String.class);
  }

  public int deleteByPostId(long postId) {
    return jdbc.update(
        "DELETE FROM post_embeddings WHERE post_id = :postId", new MapSqlParameterSource("postId", postId));
  }

  /** Yazının tüm parçalarını siler ve yenilerini ekler — çağıran transaction içinde çalıştırmalı. */
  public void replaceChunks(long postId, String model, List<DtoAiRagChunk> chunks) {
    deleteByPostId(postId);
    if (chunks == null || chunks.isEmpty()) {
      return;
    }
    SqlParameterSource[] batch = chunks.stream()
        .map(c -> new MapSqlParameterSource()
            .addValue("postId", postId)
            .addValue("chunkIndex", c.getChunkIndex())
            .addValue("content", c.getContent())
            .addValue("contentHash", c.getContentHash())
            .addValue("model", model)
            .addValue("embedding", toVectorLiteral(c.getEmbedding())))
        .toArray(SqlParameterSource[]::new);
    jdbc.batchUpdate(
        """
        INSERT INTO post_embeddings
          (created_at, updated_at, post_id, chunk_index, content, content_hash, model, embedding)
        VALUES
          (now(), now(), :postId, :chunkIndex, :content, :contentHash, :model, CAST(:embedding AS vector))
        """,
        batch);
  }

  /**
   * Kosinüs mesafesine göre en yakın parçalar (HNSW, vector_cosine_ops).
   * score = 1 - kosinüs mesafesi.
   */
  public List<DtoAiRagChunkHit> searchNearest(float[] queryEmbedding, String model, int limit) {
    MapSqlParameterSource params = new MapSqlParameterSource()
        .addValue("q", toVectorLiteral(queryEmbedding))
        .addValue("model", model)
        .addValue("limit", limit);
    return jdbc.query(
        """
        SELECT e.post_id, e.chunk_index, e.content, p.title, p.slug,
               1 - (e.embedding <=> CAST(:q AS vector)) AS score
        FROM post_embeddings e
        JOIN posts p ON p.id = e.post_id
        WHERE e.model = :model
        ORDER BY e.embedding <=> CAST(:q AS vector)
        LIMIT :limit
        """,
        params,
        (rs, i) -> DtoAiRagChunkHit.builder()
            .postId(rs.getLong("post_id"))
            .chunkIndex(rs.getInt("chunk_index"))
            .content(rs.getString("content"))
            .title(rs.getString("title"))
            .slug(rs.getString("slug"))
            .score(rs.getDouble("score"))
            .build());
  }

  public long countChunks(String model) {
    Long n = jdbc.queryForObject(
        "SELECT COUNT(*) FROM post_embeddings WHERE model = :model",
        new MapSqlParameterSource("model", model),
        Long.class);
    return n != null ? n : 0L;
  }

  public long countIndexedPosts(String model) {
    Long n = jdbc.queryForObject(
        "SELECT COUNT(DISTINCT post_id) FROM post_embeddings WHERE model = :model",
        new MapSqlParameterSource("model", model),
        Long.class);
    return n != null ? n : 0L;
  }

  public Date findLastIndexedAt() {
    Timestamp ts = jdbc.queryForObject(
        "SELECT MAX(created_at) FROM post_embeddings", new MapSqlParameterSource(), Timestamp.class);
    return ts != null ? new Date(ts.getTime()) : null;
  }

  /** pgvector metin gösterimi: [0.1,0.2,...] */
  static String toVectorLiteral(float[] v) {
    if (v == null || v.length == 0) {
      throw new IllegalArgumentException("Boş embedding");
    }
    StringBuilder sb = new StringBuilder(v.length * 10).append('[');
    for (int i = 0; i < v.length; i++) {
      if (i > 0) {
        sb.append(',');
      }
      if (!Float.isFinite(v[i])) {
        throw new IllegalArgumentException("Geçersiz embedding değeri");
      }
      sb.append(v[i]);
    }
    return sb.append(']').toString();
  }
}
