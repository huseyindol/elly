package com.cms.dto;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DtoAiRagAskResponse {
  /** ai_usage_logs.request_id — aynı sorunun embedding + cevap kayıtlarını gruplar. */
  private String requestId;
  private String answer;
  /** false: kaynaklarda bilgi bulunamadı (answer sabit "bilgi yok" metnidir). */
  private boolean answered;
  /** Getirilen (eşik üstü) yazılar, skora göre azalan; cited=true olanlara atıf yapıldı. */
  private List<DtoAiRagSource> sources;
}
