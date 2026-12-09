package com.cms.dto;

import java.util.Date;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagStatus {
  /** post_embeddings tablosu (pgvector migration'ı) bu tenant DB'sinde hazır mı. */
  private boolean ready;
  private long totalPosts;
  private long indexedPosts;
  private long chunkCount;
  private Date lastIndexedAt;
  private String embeddingModel;
  private int dimensions;
  /** Bu tenant için kuyrukta/çalışmakta olan indeksleme işi sayısı. */
  private int pendingTasks;
  private String lastError;
  private Date lastErrorAt;
}
