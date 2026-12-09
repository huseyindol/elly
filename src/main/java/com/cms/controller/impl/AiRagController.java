package com.cms.controller.impl;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.cms.controller.IAiRagController;
import com.cms.dto.DtoAiRagAskRequest;
import com.cms.dto.DtoAiRagAskResponse;
import com.cms.dto.DtoAiRagStatus;
import com.cms.entity.RootEntityResponse;
import com.cms.service.IAiRagService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * Admin "İçeriğe Sor" (RAG). Tenant, JWT tenantId claim'inden gelir (JwtTenantFilter);
 * her tenant yalnız kendi DB'sindeki yazılarda arar.
 */
@RestController
@RequestMapping("/api/v1/ai/rag")
@RequiredArgsConstructor
public class AiRagController extends BaseController implements IAiRagController {

  /** Diğer AI uçlarıyla aynı model: AI kotası yalnız içerik düzenleyebilen paneller (EDITOR+) tarafından harcanır. */
  private static final String CAN_ASK = "hasAnyAuthority('posts:create','posts:update')";
  private static final String ADMIN_ONLY = "hasAnyRole('ADMIN','SUPER_ADMIN')";

  private final IAiRagService aiRagService;

  @Override
  @PostMapping("/ask")
  @PreAuthorize(CAN_ASK)
  public RootEntityResponse<DtoAiRagAskResponse> ask(@Valid @RequestBody DtoAiRagAskRequest request) {
    return ok(aiRagService.ask(request));
  }

  @Override
  @PostMapping("/reindex")
  @PreAuthorize(ADMIN_ONLY)
  @ResponseStatus(HttpStatus.ACCEPTED)
  public RootEntityResponse<DtoAiRagStatus> reindex(
      @RequestParam(value = "force", defaultValue = "false") boolean force) {
    return ok(aiRagService.reindexAll(force));
  }

  @Override
  @GetMapping("/status")
  @PreAuthorize(ADMIN_ONLY)
  public RootEntityResponse<DtoAiRagStatus> getStatus() {
    return ok(aiRagService.getStatus());
  }
}
