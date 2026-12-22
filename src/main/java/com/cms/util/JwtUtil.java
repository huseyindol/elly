package com.cms.util;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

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

  private SecretKey getSigningKey() {
    return Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
  }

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

  public String extractUsername(String token) {
    return extractClaim(token, Claims::getSubject);
  }

  public Long extractUserId(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("userId", Long.class);
  }

  public Long extractTokenVersion(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("tokenVersion", Long.class);
  }

  /**
   * JWT token'dan tenantId claim'ini çıkarır.
   *
   * @param token JWE encrypted token
   * @return tenant identifier veya null
   */
  public String extractTenantId(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("tenantId", String.class);
  }

  public String extractLoginSource(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("loginSource", String.class);
  }

  /** Guest token'daki anonim oturum kimliği (sessionId claim). */
  public String extractSessionId(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("sessionId", String.class);
  }

  /** Guest token'daki ekran adı (displayName claim). */
  public String extractDisplayName(String token) {
    Claims claims = extractAllClaims(token);
    return claims.get("displayName", String.class);
  }

  public Date extractExpiration(String token) {
    return extractClaim(token, Claims::getExpiration);
  }

  public <T> T extractClaim(String token, Function<Claims, T> claimsResolver) {
    final Claims claims = extractAllClaims(token);
    return claimsResolver.apply(claims);
  }

  private Claims extractAllClaims(String token) {
    // JWE (encrypted) token'ı decrypt et
    return Jwts.parser()
        .decryptWith(getEncryptionKey())
        .build()
        .parseEncryptedClaims(token)
        .getPayload();
  }

  private Boolean isTokenExpired(String token) {
    return extractExpiration(token).before(new Date());
  }

  public String generateToken(Long userId, String username, Long tokenVersion, String tenantId, String loginSource) {
    Map<String, Object> claims = new HashMap<>();
    claims.put("userId", userId);
    claims.put("tokenVersion", tokenVersion);
    claims.put("tenantId", tenantId);
    claims.put("loginSource", loginSource);
    return createToken(claims, username);
  }

  private String createToken(Map<String, Object> claims, String subject) {
    // JWE (JSON Web Encryption) ile token oluştur
    // AES-256-GCM authenticated encryption kullanılıyor - hem gizlilik hem bütünlük
    // sağlar
    // signWith JJWT'de encryptWith ile birlikte kullanılamaz
    return Jwts.builder()
        .claims(claims)
        .id(java.util.UUID.randomUUID().toString())
        .subject(subject)
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + expiration))
        .encryptWith(getEncryptionKey(), Jwts.ENC.A256GCM)
        .compact();
  }

  public Boolean validateToken(String token, String username, Long currentTokenVersion) {
    try {
      final String extractedUsername = extractUsername(token);
      final Long tokenVersion = extractTokenVersion(token);
      return (extractedUsername.equals(username)
          && !isTokenExpired(token)
          && tokenVersion != null
          && tokenVersion.equals(currentTokenVersion));
    } catch (Exception e) {
      return false;
    }
  }

  public String generateRefreshToken(Long userId, String username, String tenantId, String loginSource) {
    Map<String, Object> claims = new HashMap<>();
    claims.put("userId", userId);
    claims.put("type", "refresh");
    claims.put("tenantId", tenantId);
    claims.put("loginSource", loginSource);
    return createRefreshToken(claims, username);
  }

  private String createRefreshToken(Map<String, Object> claims, String subject) {
    // JWE (JSON Web Encryption) ile refresh token oluştur
    // AES-256-GCM authenticated encryption kullanılıyor - hem gizlilik hem bütünlük
    // sağlar
    // signWith JJWT'de encryptWith ile birlikte kullanılamaz
    return Jwts.builder()
        .claims(claims)
        .id(java.util.UUID.randomUUID().toString())
        .subject(subject)
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + refreshExpiration))
        .encryptWith(getEncryptionKey(), Jwts.ENC.A256GCM)
        .compact();
  }

  public Boolean validateRefreshToken(String token) {
    try {
      Claims claims = extractAllClaims(token);
      String type = claims.get("type", String.class);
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
    Map<String, Object> claims = new HashMap<>();
    claims.put("userId", userId);
    claims.put("loginSource", loginSource);
    claims.put("tenantId", tenantId);
    claims.put("type", "mfa");
    return Jwts.builder()
        .claims(claims)
        .subject(String.valueOf(userId))
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + mfaExpiration))
        .encryptWith(getEncryptionKey(), Jwts.ENC.A256GCM)
        .compact();
  }

  /**
   * MFA token'ının geçerli ve tip kontrolü için.
   * @return true eğer token type=mfa, süresi dolmamış ve parse edilebilir ise
   */
  public Boolean validateMfaToken(String token) {
    try {
      Claims claims = extractAllClaims(token);
      String type = claims.get("type", String.class);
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
    Map<String, Object> claims = new HashMap<>();
    claims.put("userId", userId);
    claims.put("resetVersion", tokenVersion);
    claims.put("tenantId", tenantId);
    claims.put("type", "password-reset");
    return Jwts.builder()
        .claims(claims)
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + PASSWORD_RESET_MINUTES * 60_000))
        .encryptWith(getEncryptionKey(), Jwts.ENC.A256GCM)
        .compact();
  }

  public record PasswordReset(Long userId, Long tokenVersion, String tenantId) {}

  /** Geçerli bir sıfırlama anahtarının içeriği; bozuk, süresi dolmuş ya da başka türdeyse boş. */
  public java.util.Optional<PasswordReset> readPasswordResetToken(String token) {
    try {
      Claims claims = extractAllClaims(token); // süresi dolmuşsa hata fırlatır
      if (!"password-reset".equals(claims.get("type", String.class))) {
        return java.util.Optional.empty();
      }
      return java.util.Optional.of(new PasswordReset(claims.get("userId", Long.class),
          claims.get("resetVersion", Long.class), claims.get("tenantId", String.class)));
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
    Map<String, Object> claims = new HashMap<>();
    claims.put("sessionId", sessionId);
    claims.put("displayName", displayName);
    claims.put("tenantId", tenantId);
    claims.put("loginSource", "website");
    claims.put("type", "guest");
    return Jwts.builder()
        .claims(claims)
        .subject(sessionId)
        .issuedAt(new Date(System.currentTimeMillis()))
        .expiration(new Date(System.currentTimeMillis() + guestExpiration))
        .encryptWith(getEncryptionKey(), Jwts.ENC.A256GCM)
        .compact();
  }

  /**
   * Guest token'ının geçerli ve tip kontrolü.
   * @return true eğer token type=guest, süresi dolmamış ve parse edilebilir ise
   */
  public Boolean validateGuestToken(String token) {
    try {
      Claims claims = extractAllClaims(token);
      String type = claims.get("type", String.class);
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
    Claims claims = extractAllClaims(tenantToken);
    return claims.get("tenantId", String.class);
  }
}
