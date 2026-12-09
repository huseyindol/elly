package com.cms.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagChunk {
  private int chunkIndex;
  private String content;
  private String contentHash;
  private float[] embedding;
}
