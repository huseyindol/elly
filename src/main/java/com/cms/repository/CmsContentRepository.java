package com.cms.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.lang.NonNull;

import com.cms.entity.CmsContent;

public interface CmsContentRepository extends JpaRepository<CmsContent, UUID> {

  // basicInfo LAZY: yüklenmeden önbelleğe girerse Redis'ten null döner (aşağıdaki sorgular @Cacheable).
  @Override
  @EntityGraph(attributePaths = { "basicInfo" })
  @NonNull
  Optional<CmsContent> findById(@NonNull UUID id);

  @Override
  @EntityGraph(attributePaths = { "basicInfo" })
  @NonNull
  List<CmsContent> findAll();

  @Override
  @EntityGraph(attributePaths = { "basicInfo" })
  @NonNull
  Page<CmsContent> findAll(@NonNull Pageable pageable);

  @EntityGraph(attributePaths = { "basicInfo" })
  List<CmsContent> findByBasicInfo_SectionKeyOrderByBasicInfo_SortOrderAsc(String sectionKey);

  @EntityGraph(attributePaths = { "basicInfo" })
  List<CmsContent> findByBasicInfo_SectionKeyAndBasicInfo_IsActiveTrueOrderByBasicInfo_SortOrderAsc(String sectionKey);

  List<CmsContent> findByBasicInfo_IsActiveTrue();
}
