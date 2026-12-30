package com.cms.controller.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.cms.dto.DtoDeviceEnvelope;
import com.cms.dto.DtoDeviceRelayRequest;

class DeviceControlControllerTest {

  private SimpMessagingTemplate messaging;
  private DeviceControlController controller;

  @BeforeEach
  void setUp() {
    messaging = mock(SimpMessagingTemplate.class);
    controller = new DeviceControlController(messaging);
  }

  private SimpMessageHeaderAccessor accessor(Long userId, String username, String tenantId, String loginSource) {
    SimpMessageHeaderAccessor acc = SimpMessageHeaderAccessor.create();
    Map<String, Object> attrs = new HashMap<>();
    if (userId != null) attrs.put("userId", userId);
    if (username != null) attrs.put("username", username);
    if (tenantId != null) attrs.put("tenantId", tenantId);
    if (loginSource != null) attrs.put("loginSource", loginSource);
    acc.setSessionAttributes(attrs);
    return acc;
  }

  @Test
  void relaysEnvelopeToTargetTenantDeviceTopicWithStampedSender() {
    DtoDeviceRelayRequest req = new DtoDeviceRelayRequest(
        21L, "SET_BRIGHTNESS", "req-1", Map.of("level", 0.5));
    controller.relay(req, accessor(4L, "huseyindol", "tenant1", "admin"));

    ArgumentCaptor<DtoDeviceEnvelope> captor = ArgumentCaptor.forClass(DtoDeviceEnvelope.class);
    verify(messaging).convertAndSend(eq("/topic/tenant/tenant1/user/21/device"), captor.capture());
    DtoDeviceEnvelope env = captor.getValue();
    assertEquals(4L, env.getSenderUserId());
    assertEquals("huseyindol", env.getSenderUsername());
    assertEquals("SET_BRIGHTNESS", env.getAction());
    assertEquals("req-1", env.getRequestId());
    assertEquals(0.5, env.getPayload().get("level"));
    assertTrue(env.getTimestamp() > 0);
  }

  @Test
  void rejectsNonAdminSessions() {
    DtoDeviceRelayRequest req = new DtoDeviceRelayRequest(21L, "LOCK_SCREEN", null, null);
    controller.relay(req, accessor(5L, "visitor", "tenant1", "tenant"));
    controller.relay(req, accessor(null, "guest", "tenant1", "website"));
    verifyNoInteractions(messaging);
  }

  @Test
  void rejectsInvalidPayloadOrMissingTenant() {
    controller.relay(new DtoDeviceRelayRequest(null, "STATUS_REQ", null, null),
        accessor(4L, "huseyindol", "tenant1", "admin"));
    controller.relay(new DtoDeviceRelayRequest(21L, " ", null, null),
        accessor(4L, "huseyindol", "tenant1", "admin"));
    controller.relay(new DtoDeviceRelayRequest(21L, "STATUS_REQ", null, null),
        accessor(4L, "huseyindol", "", "admin"));
    verifyNoInteractions(messaging);
  }
}
