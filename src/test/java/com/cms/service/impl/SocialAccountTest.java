package com.cms.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import com.cms.config.DataSourceConfig;
import com.cms.config.TenantContext;
import com.cms.config.UserAuthCacheService;
import com.cms.dto.DtoSocialLogin;
import com.cms.dto.DtoUserUpdate;
import com.cms.entity.Role;
import com.cms.entity.User;
import com.cms.exception.BadRequestException;
import com.cms.exception.ForbiddenException;
import com.cms.mapper.UserMapper;
import com.cms.repository.MailAccountRepository;
import com.cms.repository.RefreshTokenRepository;
import com.cms.repository.RoleRepository;
import com.cms.repository.UserDataRepository;
import com.cms.repository.UserRepository;
import com.cms.service.IAuthService;
import com.cms.service.IEmailService;
import com.cms.service.INotificationService;
import com.cms.service.OAuthProviderClient;
import com.cms.service.OAuthProviderClient.SocialProfile;
import com.cms.service.TotpService;
import com.cms.util.AesEncryptor;
import com.cms.util.JwtUtil;
import com.cms.util.UserUtil;

import tools.jackson.databind.ObjectMapper;

/** Sosyal girişte hesap bağlama güvenliği ve site kullanıcısının kendi hesabı (kayıt, silme). */
class SocialAccountTest {

  private static final String TENANT = "tenant4";

  private final ObjectMapper mapper = new ObjectMapper();
  private UserRepository users;
  private RefreshTokenRepository refreshTokens;
  private UserDataRepository userData;
  private OAuthProviderClient provider;
  private IAuthService mailer;
  private UserMapper userMapper;
  private AuthService authService;
  private UserService userService;
  private UserAccountService accountService;

  @BeforeEach
  void setUp() {
    TenantContext.setTenantId(TENANT);
    users = mock(UserRepository.class);
    refreshTokens = mock(RefreshTokenRepository.class);
    userData = mock(UserDataRepository.class);
    provider = mock(OAuthProviderClient.class);
    mailer = mock(IAuthService.class);
    userMapper = mock(UserMapper.class);
    var tenants = new DataSourceConfig.TenantDataSourceProperties();
    var tenant = new DataSourceConfig.TenantDataSourceConfig();
    tenant.setFrontendUrl("https://site.example");
    tenants.getDatasources().put(TENANT, tenant);
    var cache = new UserAuthCacheService(null, mapper);
    JwtUtil jwt = mock(JwtUtil.class);
    when(jwt.generateRefreshToken(any(), any(), any(), any())).thenReturn("refresh");
    when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

    authService = new AuthService(users, mock(PasswordEncoder.class), jwt, mock(UserUtil.class),
        mock(AuthenticationManager.class), refreshTokens, tenants, cache, mock(RoleRepository.class),
        mock(MailAccountRepository.class), mock(IEmailService.class), mock(INotificationService.class),
        mock(TotpService.class), mock(AesEncryptor.class), provider);
    ReflectionTestUtils.setField(authService, "accessTokenExpiration", 1_800_000L);
    ReflectionTestUtils.setField(authService, "refreshTokenExpiration", 7_776_000_000L);
    userService = new UserService(users, refreshTokens, mock(RoleRepository.class), mock(PasswordEncoder.class),
        userMapper, cache, mailer, tenants);
    accountService = new UserAccountService(users, refreshTokens, userData, cache, mapper);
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
    u.setEmail("ali@example.com");
    u.setPassword("hash");
    u.setProvider("local");
    u.setEmailVerified(verified);
    u.getRoles().add(role);
    when(users.findByEmail("ali@example.com")).thenReturn(Optional.of(u));
    when(users.findByUsername("ali")).thenReturn(Optional.of(u));
    return u;
  }

  private void socialLogin() {
    when(provider.fetchProfile(eq("google"), anyString(), anyString()))
        .thenReturn(new SocialProfile("google", "g-1", "ali@example.com", "Ali", "Y", "ali"));
    authService.socialLogin("google", new DtoSocialLogin("code", "https://site.example/cb", null));
  }

  @Test
  void linkingUnverifiedAccount_dropsPasswordMfaAndSessions() {
    User u = account("TENANT", false);
    u.setMfaEnabled(true);
    u.setMfaSetupVerified(true);
    u.setMfaSecret("saldirganin-sirri");
    u.setTokenVersion(3L);

    socialLogin();

    assertNull(u.getPassword());
    assertNull(u.getMfaSecret());
    assertFalse(u.getMfaEnabled());
    assertEquals(4L, u.getTokenVersion());
    assertTrue(u.getEmailVerified());
    assertEquals("g-1", u.getProviderId());
    verify(refreshTokens).deleteByUserId(7L);
  }

  @Test
  void linkingVerifiedAccount_keepsPassword() {
    User u = account("TENANT", true);

    socialLogin();

    assertEquals("hash", u.getPassword());
    verify(refreshTokens, never()).deleteByUserId(anyLong());
  }

  @Test
  void changingOwnEmail_makesItUnverifiedAndSendsNewLink() {
    User u = account("TENANT", true);
    DtoUserUpdate dto = new DtoUserUpdate(null, "baskasi@example.com", null, null);
    doAnswer(i -> {
      u.setEmail("baskasi@example.com");
      return null;
    }).when(userMapper).updateUserFromDto(dto, u);

    userService.updateMe("ali", dto);

    assertFalse(u.getEmailVerified());
    verify(mailer).sendVerificationEmail(u, TENANT, u.getEmailVerificationToken(), "https://site.example");
  }

  @Test
  void updatingOtherFields_keepsEmailVerified() {
    User u = account("TENANT", true);

    userService.updateMe("ali", new DtoUserUpdate(null, "ali@example.com", "Ali", null));

    assertTrue(u.getEmailVerified());
    verify(mailer, never()).sendVerificationEmail(any(), any(), any(), any());
  }

  @Test
  void deleteMyAccount_removesSessionsNotificationsAndUser() {
    User u = account("TENANT", true);

    accountService.deleteMyAccount("ali");

    verify(userData).deleteNotificationsOf(7L);
    verify(userData).deleteMailLogsOf("ali@example.com");
    verify(refreshTokens).deleteByUserId(7L);
    verify(users).delete(u);
  }

  @Test
  void panelAccount_cannotUseSiteAccountEndpoints() {
    account("SUPER_ADMIN", true);

    assertThrows(ForbiddenException.class, () -> accountService.deleteMyAccount("ali"));
    assertThrows(ForbiddenException.class, () -> accountService.getMyData("ali"));
    verify(users, never()).delete(any(User.class));
  }

  @Test
  void myData_limits() {
    account("TENANT", true);
    var small = mapper.readTree("{\"liste\":[{\"slug\":\"kia-ev3\"}]}");

    assertThrows(BadRequestException.class, () -> accountService.saveMyData("ali", small)); // tablo yok

    when(userData.isReady()).thenReturn(true);
    assertEquals(small, accountService.saveMyData("ali", small));
    verify(userData).save(7L, small.toString());
    assertThrows(BadRequestException.class, () -> accountService.saveMyData("ali", mapper.readTree("[1]")));
    var big = mapper.createObjectNode().put("x", "ş".repeat(9000));
    assertThrows(BadRequestException.class, () -> accountService.saveMyData("ali", big));
  }
}
