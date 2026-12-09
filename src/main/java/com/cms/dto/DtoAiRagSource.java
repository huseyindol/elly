package com.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagSource {
  private Long postId;
  private String title;
  private String slug;
  /** Kosinüs benzerliği (0–1, yüksek = daha ilgili); yazının en iyi parçasının skoru. */
  private double score;
  /** Cevapta bu kaynağa atıf yapıldı mı (guardrail sonrası). */
  private boolean cited;
}
