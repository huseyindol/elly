package com.cms.controller.impl;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.cms.config.JwtAuthenticationFilter;
import com.cms.controller.IUserAccountController;
import com.cms.entity.RootEntityResponse;
import com.cms.exception.UnauthorizedException;
import com.cms.service.IUserAccountService;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;

/** Site kullanıcısının kendi hesabı: kişisel kayıt (ör. takip listesi) ve hesap silme. */
@RestController
@RequestMapping("/api/v1/users/me")
@RequiredArgsConstructor
public class UserAccountController extends BaseController implements IUserAccountController {

  private final IUserAccountService userAccountService;

  @Override
  @GetMapping("/data")
  public RootEntityResponse<JsonNode> getMyData() {
    return ok(userAccountService.getMyData(currentUsername()));
  }

  @Override
  @PutMapping("/data")
  public RootEntityResponse<JsonNode> saveMyData(@RequestBody JsonNode data) {
    return ok(userAccountService.saveMyData(currentUsername(), data));
  }

  @Override
  @DeleteMapping
  public RootEntityResponse<Boolean> deleteMyAccount() {
    userAccountService.deleteMyAccount(currentUsername());
    return ok(true);
  }

  /** Yalnız gerçek oturum: public URL'in anonim kimliği (String principal) bu uçlara giremez. */
  private String currentUsername() {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof JwtAuthenticationFilter.CachedUserPrincipal principal) {
      return principal.getUsername();
    }
    throw new UnauthorizedException("Authentication required");
  }
}
