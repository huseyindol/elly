package com.cms.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.lang.NonNull;

import com.cms.dto.DtoPostSummary;
import com.cms.entity.Post;

public interface PostRepository extends JpaRepository<Post, Long> {
  @Override
  @EntityGraph(attributePaths = { "seoInfo" })
  @NonNull
  Optional<Post> findById(@NonNull Long id);

  @Query("SELECT p FROM Post p")
  @EntityGraph(attributePaths = { "seoInfo" })
  List<Post> findAllWithRelations();

  @Query("SELECT new com.cms.dto.DtoPostSummary(p.id, p.title, p.slug, p.status, p.orderIndex, p.description, p.category, p.coverImage, p.publishedAt, p.author, p.readingTime) FROM Post p")
  List<DtoPostSummary> findAllWithSummary();

  @EntityGraph(attributePaths = { "seoInfo" })
  Optional<Post> findBySlug(String slug);

  /** RAG yeniden indeksleme için tüm yazı kimlikleri (içerik yüklemeden). */
  @Query("SELECT p.id FROM Post p ORDER BY p.id")
  List<Long> findAllIds();

  // Paginated methods
  @Query("SELECT p FROM Post p")
  @EntityGraph(attributePaths = { "seoInfo" })
  Page<Post> findAllWithRelationsPaged(Pageable pageable);

  @Query(value = "SELECT new com.cms.dto.DtoPostSummary(p.id, p.title, p.slug, p.status, p.orderIndex, p.description, p.category, p.coverImage, p.publishedAt, p.author, p.readingTime) FROM Post p", countQuery = "SELECT count(p) FROM Post p")
  Page<DtoPostSummary> findAllWithSummaryPaged(Pageable pageable);
}
