package com.cms.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.cms.config.DataSourceConfig;
import com.cms.config.TenantContext;
import com.cms.config.UserAuthCacheService;
import com.cms.dto.EmailRequest;
import com.cms.entity.MailAccount;
import com.cms.entity.Role;
import com.cms.entity.User;
import com.cms.exception.BadRequestException;
import com.cms.exception.TooManyRequestsException;
import com.cms.repository.MailAccountRepository;
import com.cms.repository.RefreshTokenRepository;
import com.cms.repository.UserRepository;
import com.cms.service.IAuthService;
import com.cms.service.IEmailService;
import com.cms.util.JwtUtil;

import tools.jackson.databind.ObjectMapper;

/** Şifre sıfırlama ve doğrulama tekrarı: bağlantı tek kullanımlık, panel hesapları kapalı, istekler sınırlı. */
class AccountRecoveryServiceTest {

  private static final String MAIL = "ali@example.com";

  private final JwtUtil jwt = new JwtUtil();
  private UserRepository users;
  private RefreshTokenRepository refreshTokens;
  private IEmailService mail;
  private IAuthService auth;
  private AccountRecoveryService service;

  @BeforeEach
  void setUp() {
    TenantContext.setTenantId("tenant4");
    ReflectionTestUtils.setField(jwt, "encryptionSecret", "test-anahtari-test-anahtari-1234");
    users = mock(UserRepository.class);
    refreshTokens = mock(RefreshTokenRepository.class);
    mail = mock(IEmailService.class);
    auth = mock(IAuthService.class);
    MailAccount account = new MailAccount();
    ReflectionTestUtils.setField(account, "id", 3L);
    var accounts = mock(MailAccountRepository.class);
    when(accounts.findSystemSender("tenant4")).thenReturn(Optional.of(account));
    PasswordEncoder encoder = mock(PasswordEncoder.class);
    when(encoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));
    var tenants = new DataSourceConfig.TenantDataSourceProperties();
    var tenant = new DataSourceConfig.TenantDataSourceConfig();
    tenant.setFrontendUrl("https://site.example");
    tenants.getDatasources().put("tenant4", tenant);
    service = new AccountRecoveryService(users, refreshTokens, accounts, mail, auth, encoder, jwt,
        new UserAuthCacheService(null, new ObjectMapper()), tenants);
  }

  @AfterEach
  void tearDown() {
    TenantContext.clear();
  }

  private User account(String roleName, boolean verified) {
    Role role = new Role();
    role.setName(roleName);
    User u = new User();
    ReflectionTestUtils.setField(u, "id", 7L);
    u.setUsername("ali");
    u.setEmail(MAIL);
    u.setPassword("eski");
    u.setIsActive(true);
    u.setEmailVerified(verified);
    u.getRoles().add(role);
    when(users.findByEmail(MAIL)).thenReturn(Optional.of(u));
    when(users.findById(7L)).thenReturn(Optional.of(u));
    return u;
  }

  private String mailedToken() {
    service.requestPasswordReset(MAIL);
    ArgumentCaptor<EmailRequest> request = ArgumentCaptor.forClass(EmailRequest.class);
    verify(mail).sendEmail(request.capture());
    String url = (String) request.getValue().getDynamicData().get("resetUrl");
    assertTrue(url.startsWith("https://site.example/reset-password?token="));
    return url.substring(url.indexOf('=') + 1);
  }

  @Test
  void resetLink_setsPasswordOnce_verifiesEmail_andDropsSessions() {
    User u = account("TENANT", false);
    String token = mailedToken();

    service.resetPassword(token, "YeniSifre1");

    assertEquals("hash:YeniSifre1", u.getPassword());
    assertTrue(u.getEmailVerified());
    assertEquals(1L, u.getTokenVersion());
    verify(refreshTokens).deleteByUserId(7L);
    assertThrows(BadRequestException.class, () -> service.resetPassword(token, "Baskasi123"));
    assertEquals("hash:YeniSifre1", u.getPassword());
  }

  @Test
  void resetLink_isRejectedInAnotherTenant_andWhenTampered() {
    User u = account("TENANT", true);
    String token = mailedToken();
    TenantContext.setTenantId("tenant2");
    assertThrows(BadRequestException.class, () -> service.resetPassword(token, "YeniSifre1"));
    TenantContext.setTenantId("tenant4");
    assertThrows(BadRequestException.class, () -> service.resetPassword(token + "x", "YeniSifre1"));
    assertEquals("eski", u.getPassword());
  }

  @Test
  void sessionTokenIsNotAResetToken_andViceVersa() {
    ReflectionTestUtils.setField(jwt, "expiration", 60_000L);
    assertTrue(jwt.readPasswordResetToken(jwt.generateToken(7L, "ali", 0L, "tenant4", "tenant")).isEmpty());
    String reset = jwt.generatePasswordResetToken(7L, 0L, "tenant4");
    assertFalse(jwt.validateToken(reset, "ali", 0L));
    assertFalse(jwt.validateRefreshToken(reset));
  }

  @Test
  void unknownAndPanelAccounts_getNoMail() {
    account("SUPER_ADMIN", true);
    service.requestPasswordReset(MAIL);
    service.resendVerification(MAIL);
    service.requestPasswordReset("yok@example.com");
    verify(mail, never()).sendEmail(any());
    verify(auth, never()).sendVerificationEmail(any(), any(), any(), any());
  }

  @Test
  void resendVerification_onlyForUnverified() {
    User u = account("TENANT", false);
    service.resendVerification(MAIL);
    verify(auth).sendVerificationEmail(eq(u), eq("tenant4"), eq(u.getEmailVerificationToken()), eq("https://site.example"));
    u.setEmailVerified(true);
    service.resendVerification(MAIL);
    verify(auth).sendVerificationEmail(any(), any(), any(), any());
  }

  @Test
  void systemSender_fallsBackToAnActiveAccount_whenNoneIsPrimary() {
    MailAccount first = new MailAccount();
    ReflectionTestUtils.setField(first, "id", 1L);
    MailAccount second = new MailAccount();
    ReflectionTestUtils.setField(second, "id", 2L);
    var accounts = mock(MailAccountRepository.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    org.mockito.Mockito.doReturn(Optional.empty()).when(accounts).findByTenantIdAndIsPrimaryTrueAndActiveTrue("tenant4");
    org.mockito.Mockito.doReturn(java.util.List.of(second, first)).when(accounts).findAllByTenantIdAndActiveTrue("tenant4");
    assertEquals(1L, accounts.findSystemSender("tenant4").orElseThrow().getId());
  }

  @Test
  void mailRequests_areLimitedPerAddress() {
    for (int i = 0; i < UserAuthCacheService.MAX_MAIL_REQUESTS_PER_ADDRESS; i++) {
      service.checkMailLimit(i % 2 == 0 ? MAIL : " ALI@example.com ", "10.0.0." + i);
    }
    assertThrows(TooManyRequestsException.class, () -> service.checkMailLimit(MAIL, "10.0.0.99"));
    service.checkMailLimit("veli@example.com", "10.0.0.99");
  }
}
