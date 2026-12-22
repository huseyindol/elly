package com.cms.config;

import com.cms.dto.CachedUserDetails;
import tools.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Kullanıcı auth cache yönetimi.
 * Circular dependency sorununu önlemek için JwtAuthenticationFilter'dan ayrı tutulur.
 * Hem filter hem service'ler bu servisi kullanır.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class UserAuthCacheService {

  private final RedisTemplate<String, Object> redisTemplate;
  private final ObjectMapper objectMapper;

  public static final String USER_CACHE_PREFIX = "auth:user:";
  public static final long USER_CACHE_TTL_MINUTES = 30;
  public static final String MFA_ATTEMPT_PREFIX = "auth:mfa:attempts:";
  public static final int MAX_MFA_VERIFY_ATTEMPTS = 5;
  public static final long MFA_ATTEMPT_TTL_MINUTES = 5;

  // Login brute-force koruması (S3): tenant+username ve IP bazlı başarısız deneme sayaçları.
  public static final String LOGIN_ATTEMPT_PREFIX_USER = "auth:login:user:";
  public static final String LOGIN_ATTEMPT_PREFIX_IP = "auth:login:ip:";
  public static final int MAX_LOGIN_FAILURES_PER_USER = 5;
  public static final int MAX_LOGIN_FAILURES_PER_IP = 30;
  public static final long LOGIN_ATTEMPT_TTL_MINUTES = 15;
  /**
   * Redis down iken kullanılan local fallback haritası için üst sınır — saldırgan
   * kontrollü anahtarlarla (rastgele username/IP spray'i) sınırsız bellek büyümesini önler.
   * Sınır aşılırsa süresi dolmuş girdiler süpürülür.
   */
  public static final int MAX_LOCAL_ATTEMPT_ENTRIES = 50_000;

  private final Map<String, MfaAttemptEntry> localMfaAttempts = new ConcurrentHashMap<>();
  private final Map<String, MfaAttemptEntry> localLoginAttempts = new ConcurrentHashMap<>();

  private record MfaAttemptEntry(int count, long expiresAtMillis) {}

  /**
   * Auth cache anahtarı — TENANT İÇERİR (S7): Redis tek, DB'ler tenant başına olduğundan
   * tenant'sız {@code auth:user:{username}} anahtarı iki tenant'taki aynı username'in
   * (örn. "admin") yetkilerinin karışmasına yol açıyordu. Anahtar artık
   * {@code auth:user:{tenantId}:{username}}.
   */
  public static String userCacheKey(String tenantId, String username) {
    return USER_CACHE_PREFIX + (tenantId != null && !tenantId.isBlank() ? tenantId : "default")
        + ":" + username;
  }

  /**
   * Kullanıcının auth cache'ini temizle.
   * Password değişikliği, rol değişikliği, token version güncelleme gibi durumlarda çağrılır.
   */
  public void evictUserCache(String tenantId, String username) {
    try {
      redisTemplate.delete(userCacheKey(tenantId, username));
      log.debug("User auth cache evicted: {}@{}", username, tenantId);
    } catch (Exception e) {
      log.debug("User auth cache evict hatası (user: {}): {}", username, e.getMessage());
    }
  }

  /**
   * Tenant'sız kısayol — tenant, ÇAĞRI ANINDAKİ {@link TenantContext}'ten okunur.
   * (Şifre/rol/tokenVersion değişiklikleri yapan tüm servis akışları ilgili tenant
   * context'i zaten kurmuş durumdadır; bu sayede 14 çağrı noktası tek tek değişilmez.)
   */
  public void evictUserCache(String username) {
    evictUserCache(TenantContext.getTenantId(), username);
  }

  /**
   * Cache'i COMMIT SONRASI temizler (transaction yoksa hemen). Commit'ten önce silinirse araya giren
   * bir istek eski tokenVersion'ı yeniden cache'leyebilir. Tenant çağrı anında yakalanır.
   */
  public void evictUserCacheAfterCommit(String username) {
    String tenantId = TenantContext.getTenantId();
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      evictUserCache(tenantId, username);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override
      public void afterCommit() {
        evictUserCache(tenantId, username);
      }
    });
  }

  /**
   * Redis'ten CachedUserDetails oku.
   * Cache miss veya Redis down ise null döner (fail-open).
   */
  public CachedUserDetails getUserFromCache(String tenantId, String username) {
    try {
      Object cached = redisTemplate.opsForValue().get(userCacheKey(tenantId, username));
      if (cached instanceof CachedUserDetails details) {
        return details;
      }
      if (cached != null) {
        return objectMapper.convertValue(cached, CachedUserDetails.class);
      }
    } catch (Exception e) {
      log.debug("Redis cache okunamadı (user: {}): {}", username, e.getMessage());
    }
    return null;
  }

  public boolean isMfaLockedOut(String tenantId, Long userId) {
    return getMfaAttempts(tenantId, userId) >= MAX_MFA_VERIFY_ATTEMPTS;
  }

  public int getMfaAttempts(String tenantId, Long userId) {
    String key = mfaKey(tenantId, userId);
    try {
      if (redisTemplate != null && redisTemplate.opsForValue() != null) {
        Object val = redisTemplate.opsForValue().get(key);
        if (val instanceof Number n) {
          return n.intValue();
        }
        if (val != null) {
          return Integer.parseInt(val.toString());
        }
      }
    } catch (Exception e) {
      log.debug("Redis MFA attempt read fallback (key={}): {}", key, e.getMessage());
    }
    MfaAttemptEntry entry = localMfaAttempts.get(key);
    if (entry == null) return 0;
    if (System.currentTimeMillis() > entry.expiresAtMillis()) {
      localMfaAttempts.remove(key);
      return 0;
    }
    return entry.count();
  }

  public int recordFailedMfaAttempt(String tenantId, Long userId) {
    String key = mfaKey(tenantId, userId);
    int next = getMfaAttempts(tenantId, userId) + 1;
    long expiresAt = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(MFA_ATTEMPT_TTL_MINUTES);
    localMfaAttempts.put(key, new MfaAttemptEntry(next, expiresAt));
    try {
      if (redisTemplate != null && redisTemplate.opsForValue() != null) {
        redisTemplate.opsForValue().set(key, next, MFA_ATTEMPT_TTL_MINUTES, TimeUnit.MINUTES);
      }
    } catch (Exception e) {
      log.debug("Redis MFA attempt write fallback (key={}): {}", key, e.getMessage());
    }
    return next;
  }

  public void clearMfaAttempts(String tenantId, Long userId) {
    String key = mfaKey(tenantId, userId);
    localMfaAttempts.remove(key);
    try {
      if (redisTemplate != null) {
        redisTemplate.delete(key);
      }
    } catch (Exception e) {
      log.debug("Redis MFA attempt delete fallback (key={}): {}", key, e.getMessage());
    }
  }

  private String mfaKey(String tenantId, Long userId) {
    return MFA_ATTEMPT_PREFIX + (tenantId != null ? tenantId : "default") + ":" + userId;
  }

  // ==========================================================================
  // Login brute-force koruması (MFA attempt deseniyle aynı: Redis + local fallback)
  // ==========================================================================

  /** Kullanıcı bazlı sayaç (tenant+username) VEYA IP bazlı sayaç limite ulaştıysa kilitli. */
  public boolean isLoginLockedOut(String tenantId, String usernameOrEmail, String clientIp) {
    return getAttemptCount(loginUserKey(tenantId, usernameOrEmail)) >= MAX_LOGIN_FAILURES_PER_USER
        || getAttemptCount(loginIpKey(clientIp)) >= MAX_LOGIN_FAILURES_PER_IP;
  }

  /** Başarısız credential denemesini her iki sayaca da işler. */
  public void recordFailedLoginAttempt(String tenantId, String usernameOrEmail, String clientIp) {
    recordAttempt(loginUserKey(tenantId, usernameOrEmail));
    recordAttempt(loginIpKey(clientIp));
  }

  /** Başarılı girişte sayaçları temizler (MFA'ya düşen adımda da şifre doğrulanmıştır). */
  public void clearLoginAttempts(String tenantId, String usernameOrEmail, String clientIp) {
    clearAttempt(loginUserKey(tenantId, usernameOrEmail));
    clearAttempt(loginIpKey(clientIp));
  }

  // ==========================================================================
  // E-posta gönderten herkese açık uçlar (kayıt, doğrulama tekrarı, şifre sıfırlama)
  // ==========================================================================

  public static final String MAIL_REQUEST_PREFIX = "auth:mail:";
  public static final int MAX_MAIL_REQUESTS_PER_ADDRESS = 5;
  public static final int MAX_MAIL_REQUESTS_PER_IP = 60;
  public static final long MAIL_REQUEST_WINDOW_MINUTES = 60;

  /**
   * İsteği sayar; adres başına saatte 5, IP başına saatte 60 aşılırsa false. IP sınırı bilerek geniştir:
   * tenant siteleri Elly'yi kendi sunucularından çağırır, o sitenin bütün ziyaretçileri aynı IP'den görünür.
   */
  public boolean allowMailRequest(String tenantId, String email, String clientIp) {
    String address = email != null ? email.trim().toLowerCase(java.util.Locale.ROOT) : "unknown";
    boolean addressOk = countWithin(MAIL_REQUEST_PREFIX + "to:" + (tenantId != null ? tenantId : "default")
        + ":" + address) <= MAX_MAIL_REQUESTS_PER_ADDRESS;
    boolean ipOk = countWithin(MAIL_REQUEST_PREFIX + "ip:"
        + (clientIp != null && !clientIp.isBlank() ? clientIp : "unknown")) <= MAX_MAIL_REQUESTS_PER_IP;
    return addressOk && ipOk;
  }

  /** Sabit pencereli sayaç: süre ilk istekte başlar, sonraki istekler uzatmaz. Redis yoksa yerel harita. */
  private long countWithin(String key) {
    try {
      if (redisTemplate != null) {
        Long n = redisTemplate.opsForValue().increment(key);
        if (n != null) {
          if (n == 1) {
            redisTemplate.expire(key, MAIL_REQUEST_WINDOW_MINUTES, TimeUnit.MINUTES);
          }
          return n;
        }
      }
    } catch (Exception e) {
      log.debug("Redis mail sayaci fallback (key={}): {}", key, e.getMessage());
    }
    long now = System.currentTimeMillis();
    if (localLoginAttempts.size() >= MAX_LOCAL_ATTEMPT_ENTRIES) {
      localLoginAttempts.entrySet().removeIf(e -> e.getValue().expiresAtMillis() <= now);
    }
    return localLoginAttempts.compute(key, (k, v) -> v == null || v.expiresAtMillis() <= now
        ? new MfaAttemptEntry(1, now + TimeUnit.MINUTES.toMillis(MAIL_REQUEST_WINDOW_MINUTES))
        : new MfaAttemptEntry(v.count() + 1, v.expiresAtMillis())).count();
  }

  private String loginUserKey(String tenantId, String usernameOrEmail) {
    String user = usernameOrEmail != null
        ? usernameOrEmail.trim().toLowerCase(java.util.Locale.ROOT)
        : "unknown";
    return LOGIN_ATTEMPT_PREFIX_USER + (tenantId != null ? tenantId : "default") + ":" + user;
  }

  private String loginIpKey(String clientIp) {
    return LOGIN_ATTEMPT_PREFIX_IP + (clientIp != null && !clientIp.isBlank() ? clientIp : "unknown");
  }

  private int getAttemptCount(String key) {
    try {
      if (redisTemplate != null && redisTemplate.opsForValue() != null) {
        Object val = redisTemplate.opsForValue().get(key);
        if (val instanceof Number n) {
          return n.intValue();
        }
        if (val != null) {
          return Integer.parseInt(val.toString());
        }
      }
    } catch (Exception e) {
      log.debug("Redis login attempt read fallback (key={}): {}", key, e.getMessage());
    }
    MfaAttemptEntry entry = localLoginAttempts.get(key);
    if (entry == null) return 0;
    if (System.currentTimeMillis() > entry.expiresAtMillis()) {
      localLoginAttempts.remove(key);
      return 0;
    }
    return entry.count();
  }

  private void recordAttempt(String key) {
    int next = getAttemptCount(key) + 1;
    long expiresAt = System.currentTimeMillis()
        + TimeUnit.MINUTES.toMillis(LOGIN_ATTEMPT_TTL_MINUTES);
    // T1: local fallback haritasının sınırsız büyümesini önle (saldırgan kontrollü anahtarlar)
    if (localLoginAttempts.size() >= MAX_LOCAL_ATTEMPT_ENTRIES) {
      long now = System.currentTimeMillis();
      localLoginAttempts.entrySet().removeIf(e -> e.getValue().expiresAtMillis() <= now);
    }
    localLoginAttempts.put(key, new MfaAttemptEntry(next, expiresAt));
    try {
      if (redisTemplate != null && redisTemplate.opsForValue() != null) {
        redisTemplate.opsForValue().set(key, next, LOGIN_ATTEMPT_TTL_MINUTES, TimeUnit.MINUTES);
      }
    } catch (Exception e) {
      log.debug("Redis login attempt write fallback (key={}): {}", key, e.getMessage());
    }
  }

  private void clearAttempt(String key) {
    localLoginAttempts.remove(key);
    try {
      if (redisTemplate != null) {
        redisTemplate.delete(key);
      }
    } catch (Exception e) {
      log.debug("Redis login attempt delete fallback (key={}): {}", key, e.getMessage());
    }
  }
}
