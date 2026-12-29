package com.cms.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Optional;

import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.nimbusds.jose.CompressionAlgorithm;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

class JwtUtilSecurityTest {

  private static final String TEST_KEY = "test-anahtari-test-anahtari-1234"; // 32 bytes

  private JwtUtil jwtUtil;

  @BeforeEach
  void setUp() {
    jwtUtil = new JwtUtil();
    ReflectionTestUtils.setField(jwtUtil, "encryptionSecret", TEST_KEY);
    ReflectionTestUtils.setField(jwtUtil, "expiration", 60_000L);
    ReflectionTestUtils.setField(jwtUtil, "refreshExpiration", 120_000L);
    ReflectionTestUtils.setField(jwtUtil, "mfaExpiration", 30_000L);
    ReflectionTestUtils.setField(jwtUtil, "guestExpiration", 3_600_000L);
  }

  @Test
  void accessToken_roundTrip_andValidation() {
    String token = jwtUtil.generateToken(42L, "alice", 3L, "tenant1", "panel");

    assertEquals("alice", jwtUtil.extractUsername(token));
    assertEquals(42L, jwtUtil.extractUserId(token));
    assertEquals(3L, jwtUtil.extractTokenVersion(token));
    assertEquals("tenant1", jwtUtil.extractTenantId(token));
    assertEquals("panel", jwtUtil.extractLoginSource(token));
    assertNotNull(jwtUtil.extractExpiration(token));
    assertTrue(jwtUtil.validateToken(token, "alice", 3L));
    assertFalse(jwtUtil.validateToken(token, "alice", 4L));
    assertFalse(jwtUtil.validateToken(token, "bob", 3L));
    assertFalse(jwtUtil.validateRefreshToken(token));
    assertFalse(jwtUtil.validateMfaToken(token));
    assertFalse(jwtUtil.validateGuestToken(token));
  }

  @Test
  void refreshToken_roundTrip_andValidation() {
    String token = jwtUtil.generateRefreshToken(42L, "alice", "tenant1", "panel");

    assertTrue(jwtUtil.validateRefreshToken(token));
    assertEquals(42L, jwtUtil.extractUserId(token));
    assertEquals("alice", jwtUtil.extractUsername(token));
    assertEquals("tenant1", jwtUtil.extractTenantIdFromTenantToken(token));
    assertFalse(jwtUtil.validateToken(token, "alice", 0L));
  }

  @Test
  void mfaToken_roundTrip_andValidation() {
    String token = jwtUtil.generateMfaToken(99L, "tenant", "tenant2");

    assertTrue(jwtUtil.validateMfaToken(token));
    assertEquals(99L, jwtUtil.extractUserId(token));
    assertEquals("tenant", jwtUtil.extractLoginSource(token));
    assertEquals("tenant2", jwtUtil.extractTenantId(token));
    assertFalse(jwtUtil.validateRefreshToken(token));
  }

  @Test
  void passwordResetToken_roundTrip_andTypeIsolation() {
    String token = jwtUtil.generatePasswordResetToken(7L, 2L, "tenant4");
    Optional<JwtUtil.PasswordReset> parsed = jwtUtil.readPasswordResetToken(token);

    assertTrue(parsed.isPresent());
    assertEquals(7L, parsed.get().userId());
    assertEquals(2L, parsed.get().tokenVersion());
    assertEquals("tenant4", parsed.get().tenantId());
    assertFalse(jwtUtil.validateToken(token, "7", 2L));
    assertFalse(jwtUtil.validateRefreshToken(token));
  }

  @Test
  void guestToken_roundTrip_andValidation() {
    String token = jwtUtil.generateGuestToken("Ziyaretçi", "sess-123", "tenant1");

    assertTrue(jwtUtil.validateGuestToken(token));
    assertEquals("sess-123", jwtUtil.extractSessionId(token));
    assertEquals("Ziyaretçi", jwtUtil.extractDisplayName(token));
    assertEquals("tenant1", jwtUtil.extractTenantId(token));
    assertEquals("website", jwtUtil.extractLoginSource(token));
    assertEquals(3600L, jwtUtil.getGuestExpirationSeconds());
  }

  @Test
  void expiredToken_isRejected() {
    ReflectionTestUtils.setField(jwtUtil, "expiration", -1_000L);
    String expiredToken = jwtUtil.generateToken(1L, "alice", 0L, "tenant1", "panel");

    assertFalse(jwtUtil.validateToken(expiredToken, "alice", 0L));
    assertThrows(IllegalArgumentException.class, () -> jwtUtil.extractUsername(expiredToken));
  }

  @Test
  void compressedJweWithDefHeader_isRejected() throws Exception {
    JWEHeader compressedHeader = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
        .compressionAlgorithm(CompressionAlgorithm.DEF)
        .build();
    JWTClaimsSet claims = new JWTClaimsSet.Builder()
        .subject("alice")
        .claim("userId", 1L)
        .claim("tokenVersion", 0L)
        .expirationTime(new Date(System.currentTimeMillis() + 60_000L))
        .build();
    EncryptedJWT compressedJwt = new EncryptedJWT(compressedHeader, claims);
    compressedJwt.encrypt(new DirectEncrypter(new SecretKeySpec(TEST_KEY.getBytes(StandardCharsets.UTF_8), "AES")));
    String serialized = compressedJwt.serialize();

    assertFalse(jwtUtil.validateToken(serialized, "alice", 0L));
    IllegalArgumentException ex = assertThrows(
        IllegalArgumentException.class,
        () -> jwtUtil.extractUsername(serialized));
    assertTrue(ex.getMessage().contains("Compressed JWE"));
  }
}
