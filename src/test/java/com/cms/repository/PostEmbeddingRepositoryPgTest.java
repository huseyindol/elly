package com.cms.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import com.cms.dto.DtoAiRagChunk;
import com.cms.dto.DtoAiRagChunkHit;

/**
 * Gerçek pgvector'lü Postgres'e karşı migration + SQL doğrulaması. Varsayılan olarak ATLANIR.
 * Çalıştırmak için ATILABİLİR bir DB verin (tabloları siler/yeniden kurar, süperkullanıcı gerekir):
 *
 * <pre>
 * RAG_PG_TEST_URL=jdbc:postgresql://127.0.0.1:55432/rag_it RAG_PG_TEST_USER=postgres \
 *   ./mvnw test -Dtest=PostEmbeddingRepositoryPgTest
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "RAG_PG_TEST_URL", matches = ".+")
class PostEmbeddingRepositoryPgTest {

  private static final int DIM = 768;
  private PostEmbeddingRepository repo;
  private JdbcTemplate jdbc;

  @BeforeEach
  void setUp() throws Exception {
    DriverManagerDataSource ds = new DriverManagerDataSource(
        System.getenv("RAG_PG_TEST_URL"),
        System.getenv().getOrDefault("RAG_PG_TEST_USER", "postgres"),
        System.getenv().getOrDefault("RAG_PG_TEST_PASSWORD", ""));
    jdbc = new JdbcTemplate(ds);
    jdbc.execute("DROP TABLE IF EXISTS post_embeddings");
    jdbc.execute("DROP TABLE IF EXISTS posts");
    repo = new PostEmbeddingRepository(ds);
    assertFalse(repo.isReady());
    jdbc.execute("CREATE TABLE posts (id BIGSERIAL PRIMARY KEY, title VARCHAR(255), slug VARCHAR(255) NOT NULL)");
    jdbc.execute("INSERT INTO posts (id, title, slug) VALUES (1, 'Bir', 'bir'), (2, 'İki', 'iki')");
    String migration = new ClassPathResource("migration/db-migration-rag-post-embeddings.sql")
        .getContentAsString(StandardCharsets.UTF_8);
    jdbc.execute(migration);
    jdbc.execute(migration); // idempotent
  }

  private static float[] unit(int hot) {
    float[] v = new float[DIM];
    v[hot] = 1f;
    return v;
  }

  private static DtoAiRagChunk chunk(int idx, String content, float[] emb) {
    return DtoAiRagChunk.builder().chunkIndex(idx).content(content).contentHash("h" + idx).embedding(emb).build();
  }

  @Test
  void replaceSearchCountAndCascade() {
    assertTrue(repo.isReady());
    repo.replaceChunks(1L, "m", List.of(chunk(0, "a0", unit(0)), chunk(1, "a1", unit(1))));
    repo.replaceChunks(2L, "m", List.of(chunk(0, "b0", unit(2))));
    repo.replaceChunks(2L, "eski-model", List.of()); // yalnız siler
    repo.replaceChunks(2L, "m", List.of(chunk(0, "b0", unit(2))));

    assertEquals(List.of("h0", "h1"), repo.findContentHashes(1L));
    assertEquals(3, repo.countChunks("m"));
    assertEquals(2, repo.countIndexedPosts("m"));
    assertNotNull(repo.findLastIndexedAt());

    float[] q = unit(1);
    q[0] = 0.5f;
    List<DtoAiRagChunkHit> hits = repo.searchNearest(q, "m", 2);
    assertEquals(2, hits.size());
    assertEquals(1L, hits.get(0).getPostId());
    assertEquals(1, hits.get(0).getChunkIndex());
    assertEquals("bir", hits.get(0).getSlug());
    assertTrue(hits.get(0).getScore() > hits.get(1).getScore());
    assertEquals(0, repo.searchNearest(q, "baska-model", 5).size());

    jdbc.update("DELETE FROM posts WHERE id = 1");
    assertEquals(1, repo.countChunks("m")); // ON DELETE CASCADE
  }
}
