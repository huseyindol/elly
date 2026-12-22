package com.cms.controller.impl;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.cms.config.JwtAuthenticationFilter;
import com.cms.config.TenantContext;
import com.cms.controller.IAuthController;
import com.cms.dto.DtoAuthResponse;
import com.cms.dto.DtoEmailOnly;
import com.cms.dto.DtoLogin;
import com.cms.dto.DtoPasswordReset;
import com.cms.dto.DtoRefreshToken;
import com.cms.dto.DtoRegister;
import com.cms.dto.DtoSocialLogin;
import com.cms.dto.DtoGuestTokenRequest;
import com.cms.dto.DtoGuestTokenResponse;
import com.cms.entity.RootEntityResponse;
import com.cms.service.IAccountRecoveryService;
import com.cms.service.IAuthService;
import com.cms.util.AuthCookieWriter;
import com.cms.util.ClientIpResolver;
import com.cms.util.JwtUtil;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController extends BaseController implements IAuthController {

  private static final ObjectMapper LOGOUT_MAPPER = new ObjectMapper();
  private static final int MAX_LOGOUT_BODY_BYTES = 8192;

  private final IAuthService authService;
  private final IAccountRecoveryService accountRecoveryService;
  private final JwtUtil jwtUtil;
  private final AuthCookieWriter authCookieWriter;

  /**
   * Anonim website ziyaretçisi için guest chat token'ı.
   * Kayıt/giriş gerektirmez — sadece displayName + tenantId. /api/v1/auth/** zaten permitAll.
   */
  @PostMapping("/guest-token")
  public RootEntityResponse<DtoGuestTokenResponse> getGuestToken(
      @Valid @RequestBody DtoGuestTokenRequest request) {
    return ok(authService.getGuestToken(request));
  }

  @GetMapping("/decode")
  public RootEntityResponse<Map<String, Object>> decodeToken(
      @RequestHeader("Authorization") String authHeader) {
    if (authHeader == null || !authHeader.startsWith("Bearer ")) {
      return error("Missing or invalid Authorization header");
    }
    String jwt = authHeader.substring(7);
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("username", jwtUtil.extractUsername(jwt));
    claims.put("loginSource", jwtUtil.extractLoginSource(jwt));
    claims.put("userId", jwtUtil.extractUserId(jwt));
    claims.put("tenantId", jwtUtil.extractTenantId(jwt));
    claims.put("tokenVersion", jwtUtil.extractTokenVersion(jwt));
    claims.put("expiration", jwtUtil.extractExpiration(jwt));
    claims.put("currentTenantContext", TenantContext.getTenantId());
    return ok(claims);
  }

  @Override
  @PostMapping("/register")
  public RootEntityResponse<DtoAuthResponse> register(@Valid @RequestBody DtoRegister dtoRegister,
      HttpServletRequest httpRequest) {
    // Tenant context'i @Transactional servis çağrısından ÖNCE kur (login/refresh ile aynı sebep).
    // Body'deki tenantId zorunlu (DtoRegister.@NotBlank); blank gelirse zaten validasyon reddeder.
    // Public URL altındaki çağrılarda (/api/v1/public/{tid}/auth/register) PublicApiFilter
    // tenant context'i URL'den kurmuş olur ve body'deki tenantId aynısı olmalı.
    if (dtoRegister.getTenantId() != null && !dtoRegister.getTenantId().isBlank()) {
      TenantContext.setTenantId(dtoRegister.getTenantId());
    }
    accountRecoveryService.checkMailLimit(dtoRegister.getEmail(), resolveClientIp(httpRequest));
    DtoAuthResponse response = authService.register(dtoRegister);
    return ok(response);
  }

  @Override
  @PostMapping("/login")
  public RootEntityResponse<DtoAuthResponse> login(@Valid @RequestBody DtoLogin dtoLogin,
      HttpServletResponse httpResponse,
      jakarta.servlet.http.HttpServletRequest httpRequest) {
    // Tenant context'i @Transactional servis çağrısından ÖNCE kur. Aksi halde transaction
    // begin'inde context null olur, routing default (yanlış) tenant'a düşer (HikariPool hatası).
    // Panel admin login'de tenant body'de gelir; tenant-site'ta PublicApiFilter zaten kurmuştur
    // (o durumda body tenantId null → context'i ezmeyiz).
    if (dtoLogin.getTenantId() != null && !dtoLogin.getTenantId().isBlank()) {
      TenantContext.setTenantId(dtoLogin.getTenantId());
    }
    // Brute-force sayaçları için istemci adresi (proxy zincirinin arkasındaki gerçek istemci — ClientIpResolver).
    DtoAuthResponse response = authService.login(dtoLogin, resolveClientIp(httpRequest));

    // 2FA gerekiyorsa tam token henüz yok (sadece mfaToken) — oturum cookie'leri YAZMA.
    // Kullanıcı /api/v1/auth/mfa/verify'i tamamlayınca cookie'ler orada set edilir.
    if (!Boolean.TRUE.equals(response.getMfaRequired())) {
      authCookieWriter.writeAuthCookies(httpResponse, response);
    }

    return ok(response);
  }

  /** Brute-force sayaç anahtarı için istemci adresi — bkz. {@link ClientIpResolver}. */
  private String resolveClientIp(jakarta.servlet.http.HttpServletRequest request) {
    return ClientIpResolver.resolve(request);
  }

  /**
   * Sosyal giriş (Google/GitHub) — yalnız tenant-site akışı; code takası backend'de.
   * Public URL ile çağrılır: {@code POST /api/v1/public/{tid}/auth/social/{provider}}
   * (PublicApiFilter tenant context'i URL'den kurar; body tenantId fallback'tir).
   */
  @PostMapping("/social/{provider}")
  public RootEntityResponse<DtoAuthResponse> socialLogin(
      @org.springframework.web.bind.annotation.PathVariable String provider,
      @Valid @RequestBody DtoSocialLogin dtoSocialLogin,
      HttpServletResponse httpResponse) {
    // Tenant context'i @Transactional servis çağrısından ÖNCE kur (login/register ile aynı kural).
    if (dtoSocialLogin.getTenantId() != null && !dtoSocialLogin.getTenantId().isBlank()) {
      TenantContext.setTenantId(dtoSocialLogin.getTenantId());
    }
    DtoAuthResponse response = authService.socialLogin(provider, dtoSocialLogin);

    // MFA'lı tenant kullanıcısı: cookie yazılmaz, mfaToken döner (normal login ile aynı).
    if (!Boolean.TRUE.equals(response.getMfaRequired())) {
      authCookieWriter.writeAuthCookies(httpResponse, response);
    }
    return ok(response);
  }

  @Override
  @GetMapping("/verify")
  public RootEntityResponse<Boolean> verifyEmail(@RequestParam String token, @RequestParam String tenantId) {
    // Tenant context'i @Transactional servis çağrısından ÖNCE kur (login/register/refresh ile
    // aynı sebep — strict routing'de transaction begin'inde context dolu olmalı).
    if (tenantId != null && !tenantId.isBlank()) {
      TenantContext.setTenantId(tenantId);
    }
    authService.verifyEmail(token, tenantId);
    return ok(true);
  }

  /** Yanıt her durumda aynıdır: adresin kayıtlı olup olmadığı anlaşılmaz. Tenant, public URL'den gelir. */
  @Override
  @PostMapping("/verify/resend")
  public RootEntityResponse<Boolean> resendVerification(@Valid @RequestBody DtoEmailOnly dto,
      HttpServletRequest httpRequest) {
    accountRecoveryService.checkMailLimit(dto.getEmail(), resolveClientIp(httpRequest));
    accountRecoveryService.resendVerification(dto.getEmail());
    return ok(true);
  }

  /** Yanıt her durumda aynıdır: adresin kayıtlı olup olmadığı anlaşılmaz. */
  @Override
  @PostMapping("/password/forgot")
  public RootEntityResponse<Boolean> forgotPassword(@Valid @RequestBody DtoEmailOnly dto,
      HttpServletRequest httpRequest) {
    accountRecoveryService.checkMailLimit(dto.getEmail(), resolveClientIp(httpRequest));
    accountRecoveryService.requestPasswordReset(dto.getEmail());
    return ok(true);
  }

  @Override
  @PostMapping("/password/reset")
  public RootEntityResponse<Boolean> resetPassword(@Valid @RequestBody DtoPasswordReset dto) {
    accountRecoveryService.resetPassword(dto.getToken(), dto.getPassword());
    return ok(true);
  }

  @Override
  @PostMapping("/refresh")
  public RootEntityResponse<DtoAuthResponse> refreshToken(@Valid @RequestBody DtoRefreshToken dtoRefreshToken,
      HttpServletResponse httpResponse) {
    // Tenant'ı refresh token'ın claim'inden çöz ve @Transactional çağrıdan ÖNCE context'e kur
    // (login ile aynı sebep — transaction begin'inde context dolu olmalı).
    String refreshTenantId = jwtUtil.extractTenantId(dtoRefreshToken.getRefreshToken());
    if (refreshTenantId != null && !refreshTenantId.isBlank()) {
      TenantContext.setTenantId(refreshTenantId);
    }
    DtoAuthResponse response = authService.refreshToken(dtoRefreshToken);
    authCookieWriter.writeAuthCookies(httpResponse, response);
    return ok(response);
  }

  /**
   * S4: Oturumu kapatır — Bearer access token ZORUNLU (permitAll path altında
   * olmasına rağmen principal yoksa 401 döner). {@code ?allDevices=true} verilmedikçe
   * body/cookie'den {@code refreshToken} gelirse yalnız o cihazın oturumu kapatılır;
   * aksi halde tüm cihazların oturumları iptal edilir ve {@code tokenVersion} artırılır.
   */
  @Override
  @PostMapping("/logout")
  public RootEntityResponse<Boolean> logout(HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    Object principal = org.springframework.security.core.context.SecurityContextHolder
        .getContext().getAuthentication() != null
        ? org.springframework.security.core.context.SecurityContextHolder.getContext()
            .getAuthentication().getPrincipal()
        : null;

    if (!(principal instanceof JwtAuthenticationFilter.CachedUserPrincipal userPrincipal)) {
      throw new com.cms.exception.UnauthorizedException("Authentication required");
    }

    boolean allDevices = "true".equalsIgnoreCase(httpRequest.getParameter("allDevices"));
    String refreshToken = allDevices ? null : resolveLogoutRefreshToken(httpRequest);
    authService.logout(userPrincipal.getUsername(), TenantContext.getTenantId(), refreshToken);
    authCookieWriter.clearAuthCookies(httpResponse);
    return ok(true);
  }

  private String resolveLogoutRefreshToken(HttpServletRequest request) {
    String contentType = request.getContentType();
    if (contentType != null && contentType.toLowerCase().contains("application/json")) {
      try {
        byte[] buf = request.getInputStream().readNBytes(MAX_LOGOUT_BODY_BYTES);
        if (buf.length > 0) {
          JsonNode node = LOGOUT_MAPPER.readTree(new String(buf, StandardCharsets.UTF_8));
          JsonNode rt = node.get("refreshToken");
          if (rt != null && rt.isString() && !rt.asString("").isBlank()) {
            return rt.asString("");
          }
        }
      } catch (Exception ignored) {
        // Geçersiz/eksik gövdede cookie veya all-devices yoluna düş
      }
    }
    Cookie[] cookies = request.getCookies();
    if (cookies != null) {
      for (Cookie c : cookies) {
        if ("refreshToken".equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
          return c.getValue();
        }
      }
    }
    return null;
  }
}
