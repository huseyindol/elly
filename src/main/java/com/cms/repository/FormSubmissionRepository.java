package com.cms.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.NonNull;

import com.cms.entity.FormSubmission;

public interface FormSubmissionRepository extends JpaRepository<FormSubmission, Long> {

  // formDefinition LAZY: yüklenmeden önbelleğe girerse Redis'ten null döner (findById, paged ve
  // findByFormIdOrderBySubmittedAtDesc @Cacheable).
  @Override
  @EntityGraph(attributePaths = { "formDefinition" })
  @NonNull
  Optional<FormSubmission> findById(@NonNull Long id);

  List<FormSubmission> findByFormDefinitionId(Long formDefinitionId);

  @EntityGraph(attributePaths = { "formDefinition" })
  Page<FormSubmission> findByFormDefinitionId(Long formDefinitionId, Pageable pageable);

  @Query("SELECT fs FROM FormSubmission fs WHERE fs.formDefinition.id = :formId ORDER BY fs.submittedAt DESC")
  @EntityGraph(attributePaths = { "formDefinition" })
  List<FormSubmission> findByFormIdOrderBySubmittedAtDesc(@Param("formId") Long formId);

  @Query("SELECT COUNT(fs) FROM FormSubmission fs WHERE fs.formDefinition.id = :formId")
  Long countByFormId(@Param("formId") Long formId);

  @Modifying
  @Query("DELETE FROM FormSubmission fs WHERE fs.formDefinition.id = :formId")
  void deleteByFormDefinitionId(@Param("formId") Long formId);

  @Query("SELECT fs FROM FormSubmission fs WHERE fs.submittedAt BETWEEN :startDate AND :endDate")
  List<FormSubmission> findBySubmittedAtBetween(
      @Param("startDate") LocalDateTime startDate,
      @Param("endDate") LocalDateTime endDate);

  @Query("SELECT fs FROM FormSubmission fs WHERE fs.formDefinition.id = :formId AND fs.submittedAt BETWEEN :startDate AND :endDate ORDER BY fs.submittedAt DESC")
  List<FormSubmission> findByFormIdAndSubmittedAtBetweenOrderBySubmittedAtDesc(
      @Param("formId") Long formId,
      @Param("startDate") LocalDateTime startDate,
      @Param("endDate") LocalDateTime endDate);

  @Modifying
  @Query("DELETE FROM FormSubmission fs WHERE fs.formDefinition.id = :formId AND fs.submittedAt < :cutoff")
  int deleteByFormIdAndSubmittedAtBefore(
      @Param("formId") Long formId,
      @Param("cutoff") LocalDateTime cutoff);

  @Modifying
  @Query("DELETE FROM FormSubmission fs WHERE fs.submittedAt < :cutoff")
  int deleteBySubmittedAtBefore(@Param("cutoff") LocalDateTime cutoff);
}
