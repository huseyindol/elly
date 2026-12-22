package com.cms.controller;

import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import com.cms.dto.DtoAuthResponse;
import com.cms.dto.DtoEmailOnly;
import com.cms.dto.DtoLogin;
import com.cms.dto.DtoPasswordReset;
import com.cms.dto.DtoRefreshToken;
import com.cms.dto.DtoRegister;
import com.cms.entity.RootEntityResponse;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

public interface IAuthController {
  RootEntityResponse<DtoAuthResponse> register(@Valid @RequestBody DtoRegister dtoRegister,
      HttpServletRequest httpRequest);

  RootEntityResponse<DtoAuthResponse> login(@Valid @RequestBody DtoLogin dtoLogin,
      HttpServletResponse httpResponse,
      HttpServletRequest httpRequest);

  RootEntityResponse<DtoAuthResponse> refreshToken(@Valid @RequestBody DtoRefreshToken dtoRefreshToken,
      HttpServletResponse httpResponse);

  /** S4: Oturumu kapatır (Bearer zorunlu) — refresh revoke + tokenVersion++ + cookie temizleme. */
  RootEntityResponse<Boolean> logout(HttpServletRequest httpRequest, HttpServletResponse httpResponse);

  RootEntityResponse<Boolean> verifyEmail(@RequestParam String token, @RequestParam String tenantId);

  RootEntityResponse<Boolean> resendVerification(@Valid @RequestBody DtoEmailOnly dto,
      HttpServletRequest httpRequest);

  RootEntityResponse<Boolean> forgotPassword(@Valid @RequestBody DtoEmailOnly dto,
      HttpServletRequest httpRequest);

  RootEntityResponse<Boolean> resetPassword(@Valid @RequestBody DtoPasswordReset dto);
}
