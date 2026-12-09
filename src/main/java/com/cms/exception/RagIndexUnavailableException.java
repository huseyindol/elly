package com.cms.exception;

import org.springframework.http.HttpStatus;

/**
 * RAG indeksi bu tenant DB'sinde hazır değil (pgvector / post_embeddings migration'ı uygulanmamış).
 * AI hatalarıyla aynı nedenle 422 döner: proxy 5xx gövdesini ezmesin, istemci errorCode'u okuyabilsin.
 */
public class RagIndexUnavailableException extends BaseException {

  public RagIndexUnavailableException(String message) {
    super(message, HttpStatus.UNPROCESSABLE_ENTITY, "RAG_INDEX_UNAVAILABLE");
  }
}
