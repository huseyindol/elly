package com.cms.service.impl;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import com.cms.config.DataSourceConfig;
import com.cms.config.TenantContext;
import com.cms.config.UserAuthCacheService;
import com.cms.dto.EmailRequest;
import com.cms.entity.User;
import com.cms.exception.BadRequestException;
import com.cms.exception.TenantRequiredException;
import com.cms.exception.TooManyRequestsException;
import com.cms.repository.MailAccountRepository;
import com.cms.repository.RefreshTokenRepository;
import com.cms.repository.UserRepository;
import com.cms.service.IAccountRecoveryService;
import com.cms.service.IAuthService;
import com.cms.service.IEmailService;
import com.cms.util.JwtUtil;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
public class AccountRecoveryService implements IAccountRecoveryService {

  private static final String BAD_LINK = "Bağlantı geçersiz ya da süresi dolmuş";

  private final UserRepository userRepository;
  private final RefreshTokenRepository refreshTokenRepository;
  private final MailAccountRepository mailAccountRepository;
  private final IEmailService emailService;
  private final IAuthService authService;
  private final PasswordEncoder passwordEncoder;
  private final JwtUtil jwtUtil;
  private final UserAuthCacheService userAuthCacheService;
  private final DataSourceConfig.TenantDataSourceProperties tenantProperties;

  @Value("${app.frontend-url.tenant:http://localhost:3000}")
  private String tenantFrontendUrl;

  @Override
  public void checkMailLimit(String email, String clientIp) {
    if (!userAuthCacheService.allowMailRequest(tenant(), email, clientIp)) {
      throw new TooManyRequestsException("Çok fazla istek. Lütfen bir saat sonra tekrar deneyin.");
    }
  }

  @Override
  @Transactional
  public void resendVerification(String email) {
    User user = userRepository.findByEmail(email).orElse(null);
    if (!isSiteUser(user) || Boolean.TRUE.equals(user.getEmailVerified())) {
      return;
    }
    user.setEmailVerificationToken(UUID.randomUUID().toString());
    user.setVerificationTokenExpiresAt(LocalDateTime.now().plusHours(24));
    userRepository.save(user);
    authService.sendVerificationEmail(user, tenant(), user.getEmailVerificationToken(), siteUrl());
  }

  @Override
  @Transactional
  public void requestPasswordReset(String email) {
    User user = userRepository.findByEmail(email).orElse(null);
    if (!isSiteUser(user)) {
      return;
    }
    String tenantId = tenant();
    var account = mailAccountRepository.findSystemSender(tenantId).orElse(null);
    if (account == null) {
      log.warn("Sifre sifirlama postasi gonderilemedi: '{}' tenant'inda aktif mail hesabi yok", tenantId);
      return;
    }
    String resetUrl = UriComponentsBuilder.fromUriString(siteUrl())
        .path("/reset-password")
        .queryParam("token", jwtUtil.generatePasswordResetToken(user.getId(), version(user), tenantId))
        .build().toUriString();
    EmailRequest request = new EmailRequest();
    request.setTo(user.getEmail());
    request.setSubject("Şifreni yenile");
    request.setTemplateName("password-reset");
    request.setMailAccountId(account.getId());
    request.setDynamicData(Map.of("resetUrl", resetUrl, "minutes", JwtUtil.PASSWORD_RESET_MINUTES));
    emailService.sendEmail(request);
  }

  @Override
  @Transactional
  public void resetPassword(String token, String newPassword) {
    var reset = jwtUtil.readPasswordResetToken(token).orElseThrow(() -> new BadRequestException(BAD_LINK));
    if (!tenant().equals(reset.tenantId())) {
      throw new BadRequestException(BAD_LINK);
    }
    User user = userRepository.findById(reset.userId()).orElse(null);
    if (!isSiteUser(user) || version(user) != reset.tokenVersion()) {
      throw new BadRequestException(BAD_LINK);
    }
    user.setPassword(passwordEncoder.encode(newPassword));
    user.setEmailVerified(true);
    user.setEmailVerificationToken(null);
    user.setVerificationTokenExpiresAt(null);
    user.setTokenVersion(version(user) + 1); // bağlantı ve açık oturumlar geçersizleşir
    userRepository.save(user);
    refreshTokenRepository.deleteByUserId(user.getId());
    userAuthCacheService.evictUserCacheAfterCommit(user.getUsername());
    userAuthCacheService.clearLoginAttempts(tenant(), user.getEmail(), null);
    log.info("Sifre e-posta baglantisiyla yenilendi: id={}", user.getId());
  }

  private static long version(User user) {
    return user.getTokenVersion() != null ? user.getTokenVersion() : 0L;
  }

  /** Etkin ve yalnız TENANT rollü hesap: panel hesaplarının şifresi site üzerinden sıfırlanamaz. */
  private static boolean isSiteUser(User user) {
    return user != null && Boolean.TRUE.equals(user.getIsActive()) && user.getRoles() != null
        && !user.getRoles().isEmpty() && user.getRoles().stream().allMatch(r -> "TENANT".equals(r.getName()));
  }

  private static String tenant() {
    String tenantId = TenantContext.getTenantId();
    if (tenantId == null || tenantId.isBlank()) {
      throw new TenantRequiredException("Bu işlem için tenant gerekli (/api/v1/public/{tid})");
    }
    return tenantId;
  }

  private String siteUrl() {
    var config = tenantProperties.getDatasources().get(tenant());
    String url = config != null ? config.getFrontendUrl() : null;
    return url != null && !url.isBlank() ? url : tenantFrontendUrl;
  }
}
