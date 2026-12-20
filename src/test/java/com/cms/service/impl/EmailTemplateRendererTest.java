package com.cms.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.exceptions.TemplateProcessingException;

import com.cms.config.TenantContext;
import com.cms.entity.EmailTemplate;

/** DB şablonları gerçek Thymeleaf motoruyla işlenir (mock motor OGNL/SpEL eksikliğini gizler). */
class EmailTemplateRendererTest {

  private final EmailTemplateLookupService lookup = mock(EmailTemplateLookupService.class);
  private final EmailTemplateRenderer renderer =
      new EmailTemplateRenderer(lookup, mock(TemplateEngine.class));

  @AfterEach
  void tearDown() {
    TenantContext.clear();
  }

  private static EmailTemplate template(String subject, String html) {
    EmailTemplate t = new EmailTemplate();
    t.setTemplateKey("welcome");
    t.setSubject(subject);
    t.setHtmlBody(html);
    return t;
  }

  @Test
  void render_evaluatesExpressionsInDbTemplateHtmlAndSubject() {
    TenantContext.setTenantId("tenant1");
    when(lookup.loadTemplate("tenant1", "welcome")).thenReturn(template(
        "Yeni başvuru: [[${payload.sehir}]]",
        "<p th:text=\"${name}\">x</p><ul><li th:each=\"e : ${payload}\">[[${e.key}]]=[[${e.value}]]</li></ul>"
            + "<b th:if=\"${missing}\">yok</b>"));

    EmailTemplateRenderer.RenderedEmail out =
        renderer.render("welcome", Map.of("name", "Ayşe & Ali", "payload", Map.of("sehir", "İzmir")));

    assertEquals("<p>Ayşe &amp; Ali</p><ul><li>sehir=İzmir</li></ul>", out.html());
    assertEquals("Yeni başvuru: İzmir", out.subject());
  }

  /** Şablonu panel kullanıcısı yazar: ifade dili sunucuda komut çalıştırma yoluna dönüşmemeli. */
  @Test
  void render_rejectsDangerousExpressions() {
    for (String expr : List.of(
        "${T(java.lang.Runtime).getRuntime()}",
        "${T(java.lang.System).getenv()}",
        "${new java.lang.ProcessBuilder('id')}",
        "${name.getClass().forName('java.lang.Runtime')}",
        "${@jwtUtil}")) {
      EmailTemplate t = template("x", "<p th:text=\"" + expr + "\">x</p>");
      assertThrows(TemplateProcessingException.class,
          () -> renderer.renderFromEntity(t, Map.of("name", "a")), expr);
    }
  }
}
