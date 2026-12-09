package com.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagChunkHit {
  private Long postId;
  private int chunkIndex;
  private String content;
  private String title;
  private String slug;
  private double score;
}
