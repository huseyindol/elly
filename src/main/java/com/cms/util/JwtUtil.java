package com.cms.util;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.Date;
import java.util.UUID;
import java.util.function.Function;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

@Component
public class JwtUtil {

  @Value("${jwt.secret:mySecretKey123456789012345678901234567890}")
  private String secret;

  @Value("${jwt.encryption.secret:myEncryptionKey123456789012345678901234567890}")
  private String encryptionSecret;

  @Value("${jwt.expiration:86400000}")
  private Long expiration; // 24 saat (milisaniye cinsinden)

  @Value("${jwt.refresh.expiration:7776000000}")
  private Long refreshExpiration; // 90 gün (milisaniye cinsinden)

  @Value("${jwt.mfa.expiration:300000}")
  private Long mfaExpiration; // 5 dakika (milisaniye cinsinden)

  @Value("${jwt.guest.expiration:3600000}")
  private Long guestExpiration; // 1 saat (milisaniye cinsinden) — anonim guest chat token'ı

  private SecretKey getEncryptionKey() {
    // AES-256-GCM için 256-bit (32 byte) key gerekiyor
    // Eğer secret 32 byte'dan kısa ise, SHA-256 hash kullan
    byte[] keyBytes = encryptionSecret.getBytes(StandardCharsets.UTF_8);
    if (keyBytes.length < 32) {
      // Key'i 32 byte'a uzatmak için SHA-256 hash kullan
      try {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        keyBytes = digest.digest(keyBytes);
      } catch (java.security.NoSuchAlgorithmException e) {
        throw new RuntimeException("SHA-256 algorithm not found", e);
      }
    } else if (keyBytes.length > 32) {
      // Key'i 32 byte'a kısalt
      byte[] truncated = new byte[32];
      System.arraycopy(keyBytes, 0, truncated, 0, 32);
      keyBytes = truncated;
    }
    // AES için javax.crypto.spec.SecretKeySpec kullanılmalı
    return new javax.crypto.spec.SecretKeySpec(keyBytes, "AES");
  }

  private String getStringClaim(JWTClaimsSet claims, String name) {
    Object value = claims.getClaim(name);
    return value instanceof String str ? str : null;
  }

  private Long getLongClaim(JWTClaimsSet claims, String name) {
    Object value = claims.getClaim(name);
    if (value == null) {
      return null;
    }
    if (value instanceof Number number) {
      return number.longValue();
    }
    if (value instanceof String str) {
      try {
        return Long.parseLong(str);
      } catch (NumberFormatException e) {
        return null;
      }
    }
    return null;
  }

  private String encryptClaims(JWTClaimsSet claimsSet) {
    try {
      // RFC 7516 Direct JWE (alg=dir, enc=A256GCM), sıkıştırma (zip) kapalı
      JWEHeader header = new JWEHeader(JWEAlgorithm.DIR, EncryptionMethod.A256GCM);
      EncryptedJWT jwt = new EncryptedJWT(header, claimsSet);
      jwt.encrypt(new DirectEncrypter(getEncryptionKey()));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException("Failed to encrypt JWT token", e);
    }
  }

  public String extractUsername(String token) {
    return extractClaim(token, JWTClaimsSet::getSubject);
  }

  public Long extractUserId(String token) {
    return getLongClaim(extractAllClaims(token), "userId");
  }

  public Long extractTokenVersion(String token) {
    return getLongClaim(extractAllClaims(token), "tokenVersion");
  }

  /**
   * JWT token'dan tenantId claim'ini çıkarır.
   *
   * @param token JWE encrypted token
   * @return tenant identifier veya null
   */
  public String extractTenantId(String token) {
    return getStringClaim(extractAllClaims(token), "tenantId");
  }

  public String extractLoginSource(String token) {
    return getStringClaim(extractAllClaims(token), "loginSource");
  }

  /** Guest token'daki anonim oturum kimliği (sessionId claim). */
  public String extractSessionId(String token) {
    return getStringClaim(extractAllClaims(token), "sessionId");
  }

  /** Guest token'daki ekran adı (displayName claim). */
  public String extractDisplayName(String token) {
    return getStringClaim(extractAllClaims(token), "displayName");
  }

  public Date extractExpiration(String token) {
    return extractClaim(token, JWTClaimsSet::getExpirationTime);
  }

  public <T> T extractClaim(String token, Function<JWTClaimsSet, T> claimsResolver) {
    final JWTClaimsSet claims = extractAllClaims(token);
    return claimsResolver.apply(claims);
  }

  private JWTClaimsSet extractAllClaims(String token) {
    try {
      EncryptedJWT jwt = EncryptedJWT.parse(token);
      JWEHeader header = jwt.getHeader();
      if (!JWEAlgorithm.DIR.equals(header.getAlgorithm())
          || !EncryptionMethod.A256GCM.equals(header.getEncryptionMethod())) {
        throw new IllegalArgumentException("Unsupported JWE algorithm or encryption method");
      }
      // CVE-2026-142242: JWE sıkıştırma başlığını (zip) kesinlikle reddet
      if (header.getCompressionAlgorithm() != null) {
        throw new IllegalArgumentException("Compressed JWE tokens are not allowed");
      }
      jwt.decrypt(new DirectDecrypter(getEncryptionKey()));
      JWTClaimsSet claims = jwt.getJWTClaimsSet();
      Date exp = claims.getExpirationTime();
      if (exp == null || !exp.after(new Date())) {
        throw new IllegalArgumentException("JWT expired");
      }
      return claims;
    } catch (ParseException | JOSEException e) {
      throw new IllegalArgumentException("Invalid encrypted JWT token", e);
    }
  }

  private Boolean isTokenExpired(String token) {
    Date exp = extractExpiration(token);
    return exp == null || !exp.after(new Date());
  }

  public String generateToken(Long userId, String username, Long tokenVersion, String tenantId, String loginSource) {
    long now = System.currentTimeMillis();
    JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
        .jwtID(UUID.randomUUID().toString())
        .subject(username)
        .issueTime(new Date(now))
        .expirationTime(new Date(now + expiration))
        .claim("userId", userId)
        .claim("tokenVersion", tokenVersion)
        .claim("tenantId", tenantId)
        .claim("loginSource", loginSource)
        .build();
    return encryptClaims(claimsSet);
  }

  public Boolean validateToken(String token, String username, Long currentTokenVersion) {
    try {
      final String extractedUsername = extractUsername(token);
      final Long tokenVersion = extractTokenVersion(token);
      return (extractedUsername != null
          && extractedUsername.equals(username)
          && !isTokenExpired(token)
          && tokenVersion != null
          && tokenVersion.equals(currentTokenVersion));
    } catch (Exception e) {
      return false;
    }
  }

  public String generateRefreshToken(Long userId, String username, String tenantId, String loginSource) {
    long now = System.currentTimeMillis();
    JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
        .jwtID(UUID.randomUUID().toString())
        .subject(username)
        .issueTime(new Date(now))
        .expirationTime(new Date(now + refreshExpiration))
        .claim("userId", userId)
        .claim("type", "refresh")
        .claim("tenantId", tenantId)
        .claim("loginSource", loginSource)
        .build();
    return encryptClaims(claimsSet);
  }

  public Boolean validateRefreshToken(String token) {
    try {
      JWTClaimsSet claims = extractAllClaims(token);
      String type = getStringClaim(claims, "type");
      return "refresh".equals(type) && !isTokenExpired(token);
    } catch (Exception e) {
      return false;
    }
  }

  // ==========================================
  // MFA JWT Methods
  // ==========================================
  // NOT: Guest JWT (generateGuestToken) bu turda atlandı — main'in VisitorIdentity
  // yapısıyla guest chat birleşimi ayrı oturuma kaldı.

  /**
   * 2FA ikinci adımı için kısa ömürlü MFA token üretir.
   * TTL: jwt.mfa.expiration (default 5 dakika).
   * Bu token sadece /api/v1/auth/mfa/verify endpoint'ine gönderilebilir.
   */
  public String generateMfaToken(Long userId, String loginSource, String tenantId) {
    long now = System.currentTimeMillis();
    JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
        .subject(String.valueOf(userId))
        .issueTime(new Date(now))
        .expirationTime(new Date(now + mfaExpiration))
        .claim("userId", userId)
        .claim("loginSource", loginSource)
        .claim("tenantId", tenantId)
        .claim("type", "mfa")
        .build();
    return encryptClaims(claimsSet);
  }

  /**
   * MFA token'ının geçerli ve tip kontrolü için.
   * @return true eğer token type=mfa, süresi dolmamış ve parse edilebilir ise
   */
  public Boolean validateMfaToken(String token) {
    try {
      JWTClaimsSet claims = extractAllClaims(token);
      String type = getStringClaim(claims, "type");
      return "mfa".equals(type) && !isTokenExpired(token);
    } catch (Exception e) {
      return false;
    }
  }

  // ==========================================
  // Şifre sıfırlama
  // ==========================================

  public static final long PASSWORD_RESET_MINUTES = 60;

  /**
   * E-postayla giden şifre sıfırlama anahtarı. Veritabanında tutulmaz; hesabın o anki tokenVersion'ını
   * taşır. Şifre değişince version artar, bu yüzden bağlantı bir kez çalışır ve eskiler geçersizleşir.
   * Claim adı bilerek "tokenVersion" değil: bu anahtar oturum anahtarı yerine kullanılamaz.
   */
  public String generatePasswordResetToken(Long userId, Long tokenVersion, String tenantId) {
    long now = System.currentTimeMillis();
    JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
        .issueTime(new Date(now))
        .expirationTime(new Date(now + PASSWORD_RESET_MINUTES * 60_000))
        .claim("userId", userId)
        .claim("resetVersion", tokenVersion)
        .claim("tenantId", tenantId)
        .claim("type", "password-reset")
        .build();
    return encryptClaims(claimsSet);
  }

  public record PasswordReset(Long userId, Long tokenVersion, String tenantId) {}

  /** Geçerli bir sıfırlama anahtarının içeriği; bozuk, süresi dolmuş ya da başka türdeyse boş. */
  public java.util.Optional<PasswordReset> readPasswordResetToken(String token) {
    try {
      JWTClaimsSet claims = extractAllClaims(token); // süresi dolmuşsa hata fırlatır
      if (!"password-reset".equals(getStringClaim(claims, "type"))) {
        return java.util.Optional.empty();
      }
      return java.util.Optional.of(new PasswordReset(
          getLongClaim(claims, "userId"),
          getLongClaim(claims, "resetVersion"),
          getStringClaim(claims, "tenantId")));
    } catch (Exception e) {
      return java.util.Optional.empty();
    }
  }

  // ==========================================
  // Guest JWT Methods (anonim website ziyaretçi chat'i)
  // ==========================================

  /**
   * Website ziyaretçileri için kısa ömürlü guest token üretir.
   * loginSource=website, userId yok; sessionId + displayName + tenantId claim'leri var.
   * tenantId zorunlu — guest hangi tenant'ın chat grubuna bağlanacağını belirtir.
   * TTL: jwt.guest.expiration (default 1 saat).
   */
  public String generateGuestToken(String displayName, String sessionId, String tenantId) {
    long now = System.currentTimeMillis();
    JWTClaimsSet claimsSet = new JWTClaimsSet.Builder()
        .subject(sessionId)
        .issueTime(new Date(now))
        .expirationTime(new Date(now + guestExpiration))
        .claim("sessionId", sessionId)
        .claim("displayName", displayName)
        .claim("tenantId", tenantId)
        .claim("loginSource", "website")
        .claim("type", "guest")
        .build();
    return encryptClaims(claimsSet);
  }

  /**
   * Guest token'ının geçerli ve tip kontrolü.
   * @return true eğer token type=guest, süresi dolmamış ve parse edilebilir ise
   */
  public Boolean validateGuestToken(String token) {
    try {
      JWTClaimsSet claims = extractAllClaims(token);
      String type = getStringClaim(claims, "type");
      return "guest".equals(type) && !isTokenExpired(token);
    } catch (Exception e) {
      return false;
    }
  }

  /** Guest token TTL'i saniye cinsinden (response'ta expiresIn için). */
  public long getGuestExpirationSeconds() {
    return guestExpiration / 1000;
  }

  // ==========================================
  // Tenant JWT Methods
  // ==========================================

  /**
   * Tenant JWT token'ından tenantId'ı çıkarır.
   *
   * @param tenantToken encrypted tenant JWT
   * @return tenant identifier veya null
   */
  public String extractTenantIdFromTenantToken(String tenantToken) {
    return getStringClaim(extractAllClaims(tenantToken), "tenantId");
  }
}
