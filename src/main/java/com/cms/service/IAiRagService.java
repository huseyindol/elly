package com.cms.service;

import java.util.Collection;

import com.cms.dto.DtoAiRagAskRequest;
import com.cms.dto.DtoAiRagAskResponse;
import com.cms.dto.DtoAiRagStatus;

/** Admin "İçeriğe Sor": yazı (Post) embedding indeksi + kaynaklı soru-cevap (RAG). */
public interface IAiRagService {

  DtoAiRagAskResponse ask(DtoAiRagAskRequest request);

  /** Tüm yazıları asenkron yeniden indeksler; {@code force=false} ise değişmeyenler atlanır. */
  DtoAiRagStatus reindexAll(boolean force);

  DtoAiRagStatus getStatus();

  /**
   * Yazı kaydı/güncellemesi sonrası çağrılır: aktif transaction commit edildikten SONRA
   * asenkron indeksleme kuyruğa alınır. Hiçbir koşulda çağıranı bozmaz (hata yutulur, loglanır).
   */
  void scheduleIndexAfterCommit(Collection<Long> postIds);
}
