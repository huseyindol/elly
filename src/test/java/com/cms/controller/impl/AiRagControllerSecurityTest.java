package com.cms.controller.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;

import java.util.Arrays;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import com.cms.controller.IAiRagController;
import com.cms.dto.DtoAiRagAskRequest;
import com.cms.service.IAiRagService;

/**
 * AiRagController @PreAuthorize kuralları — gerçek method-security proxy'si ile (DB/HTTP yok).
 * Panel rol → yetki eşlemesi DataInitializer'daki varsayılanlarla aynı tutulur.
 */
class AiRagControllerSecurityTest {

  // Bilinçli olarak @Configuration YOK: uygulamanın @ComponentScan("com.cms")'i test sınıflarını da
  // tarar; stereotipsiz sınıf yalnız bu testte elle kaydedilir (lite mode).
  @EnableMethodSecurity
  static class Cfg {
    @Bean
    IAiRagService aiRagService() {
      return mock(IAiRagService.class);
    }

    @Bean
    AiRagController aiRagController(IAiRagService aiRagService) {
      return new AiRagController(aiRagService);
    }
  }

  private static AnnotationConfigApplicationContext ctx;
  private static IAiRagController controller;

  @BeforeAll
  static void start() {
    ctx = new AnnotationConfigApplicationContext(Cfg.class);
    controller = ctx.getBean(IAiRagController.class);
  }

  @AfterAll
  static void stop() {
    ctx.close();
  }

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  private static void loginAs(String... authorities) {
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
        "u", "n/a", Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
  }

  private static final DtoAiRagAskRequest Q = new DtoAiRagAskRequest("Soru nedir?");

  @Test
  void viewerCannotAsk() {
    loginAs("ROLE_VIEWER", "posts:read");
    assertThrows(AccessDeniedException.class, () -> controller.ask(Q));
  }

  @Test
  void editorCanAskButCannotReindexOrSeeStatus() {
    loginAs("ROLE_EDITOR", "posts:read", "posts:create", "posts:update");
    assertDoesNotThrow(() -> controller.ask(Q));
    assertThrows(AccessDeniedException.class, () -> controller.reindex(false));
    assertThrows(AccessDeniedException.class, () -> controller.getStatus());
  }

  @Test
  void adminCanReindexAndSeeStatus() {
    loginAs("ROLE_ADMIN", "posts:create", "posts:update");
    assertDoesNotThrow(() -> controller.reindex(true));
    assertDoesNotThrow(() -> controller.getStatus());
  }

  @Test
  void tenantSiteUserCannotUseAnyRagEndpoint() {
    loginAs("ROLE_TENANT");
    assertThrows(AccessDeniedException.class, () -> controller.ask(Q));
    assertThrows(AccessDeniedException.class, () -> controller.reindex(false));
  }
}
