package com.cms.controller.impl;

import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Controller;

import com.cms.dto.DtoDeviceEnvelope;
import com.cms.dto.DtoDeviceRelayRequest;
import com.cms.util.ChatTopics;
import com.cms.util.WsSessionUtils;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Mac ajanı ↔ mobil/panel arasında tenant-izole cihaz kumanda ve durum sinyali rölesi.
 * Yalnız {@code loginSource=admin} oturumları arasında çalışır; gönderen kimliği
 * oturumdan zorla damgalanır (istemci taklit edemez).
 */
@Controller
@RequiredArgsConstructor
@Slf4j
public class DeviceControlController {

  private final SimpMessagingTemplate messagingTemplate;

  @MessageMapping("/device/relay")
  public void relay(@Payload DtoDeviceRelayRequest payload, SimpMessageHeaderAccessor accessor) {
    String loginSource = WsSessionUtils.loginSource(accessor);
    if (!"admin".equals(loginSource)) {
      log.warn("[device] Röle reddedildi (loginSource!=admin): loginSource={}", loginSource);
      return;
    }

    String sessionTenant = WsSessionUtils.optionalTenant(accessor);
    if (sessionTenant == null || sessionTenant.isBlank()) {
      log.warn("[device] Röle reddedildi: tenant context yok");
      return;
    }

    if (payload == null
        || payload.getTargetUserId() == null
        || payload.getAction() == null
        || payload.getAction().isBlank()
        || payload.getAction().length() > 64) {
      log.warn("[device] Geçersiz röle isteği reddedildi (tenant={})", sessionTenant);
      return;
    }

    Long senderUserId = WsSessionUtils.requireUserId(accessor);
    String senderUsername = WsSessionUtils.username(accessor);

    DtoDeviceEnvelope envelope = DtoDeviceEnvelope.builder()
        .senderUserId(senderUserId)
        .senderUsername(senderUsername)
        .action(payload.getAction().trim())
        .requestId(payload.getRequestId())
        .payload(payload.getPayload())
        .timestamp(System.currentTimeMillis())
        .build();

    messagingTemplate.convertAndSend(
        ChatTopics.userDeviceTopic(sessionTenant, payload.getTargetUserId()),
        envelope);
  }
}
