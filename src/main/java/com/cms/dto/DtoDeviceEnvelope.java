package com.cms.dto;

import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Server → client cihaz kontrol zarfı: {@code /topic/tenant/{tenantId}/user/{userId}/device}.
 * Gönderen kimliği ({@code senderUserId}, {@code senderUsername}) sunucu tarafından WS oturumundan doldurulur.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class DtoDeviceEnvelope {
  private Long senderUserId;
  private String senderUsername;
  private String action;
  private String requestId;
  private Map<String, Object> payload;
  private long timestamp;
}
