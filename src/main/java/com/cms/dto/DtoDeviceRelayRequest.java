package com.cms.dto;

import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Cihaz uzaktan kumanda / durum aktarım isteği: {@code /app/device/relay}. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class DtoDeviceRelayRequest {
  /** Hedef panel/cihaz kullanıcısının id'si (gönderenle aynı tenant DB'sinde). */
  private Long targetUserId;

  /** Komut veya yanıt tipi (ör. STATUS_REQ, SET_BRIGHTNESS, SCREENSHOT_RES, SOUND_ALERT). */
  private String action;

  /** İstek-yanıt eşleştirme kimliği (opsiyonel). */
  private String requestId;

  /** Komut veya yanıt verisi (opsiyonel JSON nesnesi). */
  private Map<String, Object> payload;
}
