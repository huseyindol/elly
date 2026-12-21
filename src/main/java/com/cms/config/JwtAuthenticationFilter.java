package com.cms.config;

import com.cms.dto.CachedUserDetails;
import com.cms.entity.Permission;
import com.cms.entity.Role;
import com.cms.entity.User;
import com.cms.repository.UserRepository;
import com.cms.util.JwtUtil;
import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;

@Component
@RequiredArgsConstructor
@Slf4j
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  private final JwtUtil jwtUtil;
  private final UserRepository userRepository;
  private final ObjectMapper objectMapper;
  private final RedisTemplate<String, Object> redisTemplate;
  private final UserAuthCacheService userAuthCacheService;

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return Boolean.TRUE.equals(request.getAttribute(PublicApiFilter.PUBLIC_API_ATTRIBUTE));
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {

    final String authorizationHeader = request.getHeader("Authorization");

    // Auth YALNIZCA Authorization: Bearer ile taşınır; cookie ile token OKUNMAZ
    // (her tenant kendi domain'inde → cookie api'ye ulaşmaz; BFF SSR'da Bearer ekler).
    // Header yoksa anonim devam.
    if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
      chain.doFilter(request, response);
      return;
    }

    // Authorization header gönderilmişse token MUTLAKA geçerli olmalı
    final String jwt = authorizationHeader.substring(7);
    final String username;
    final String loginSource;

    try {
      username = jwtUtil.extractUsername(jwt);
      loginSource = jwtUtil.extractLoginSource(jwt);
    } catch (Exception e) {
      // Token geçersiz veya decrypt edilemiyor
      sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid or expired token");
      return;
    }

    // Tenant zorunlu: JWT'de tenantId claim'i yoksa hangi DB'ye bakılacağı belirsiz →
    // sessiz fallback yerine net hata (basedb yok). JwtTenantFilter context'i zaten bu
    // claim'den set eder; burada açıkça doğruluyoruz.
    String tokenTenantId;
    try {
      tokenTenantId = jwtUtil.extractTenantId(jwt);
    } catch (Exception e) {
      tokenTenantId = null;
    }
    if (tokenTenantId == null || tokenTenantId.isBlank()) {
      sendErrorResponse(response, HttpStatus.BAD_REQUEST, "TENANT_REQUIRED",
          "Token tenant bilgisi icermiyor");
      return;
    }

    // Username çıkarıldıysa ve henüz authentication yapılmadıysa
    if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
      try {
        // Önce Redis cache'ten dene (anahtar tenant'lidir — S7: aynı username farklı
        // tenant'larda karışmasın)
        CachedUserDetails cachedUser = getUserFromCache(tokenTenantId, username);

        if (cachedUser == null) {
          // Cache'te yok — DB'den al ve cache'e yaz
          cachedUser = loadUserFromDbAndCache(tokenTenantId, username, loginSource);
        }

        // Token'ı validate et (tokenVersion kontrolü ile)
        Long currentTokenVersion = cachedUser.getTokenVersion() != null ? cachedUser.getTokenVersion() : 0L;
        if (!jwtUtil.validateToken(jwt, cachedUser.getUsername(), currentTokenVersion)) {
          sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid or expired token");
          return;
        }

        // Silinen hesabın kullanıcı adı yeniden alınabilir; eski token yeni hesabı açmamalı.
        Long tokenUserId = jwtUtil.extractUserId(jwt);
        if (tokenUserId != null && !tokenUserId.equals(cachedUser.getId())) {
          sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid or expired token");
          return;
        }

        // Y2 (denetim 2026-11-17): pasifleştirilmiş hesap anında kilitlenir — token süresi
        // (30 dk) beklemeden. Cache 30dk TTL'li olduğundan setUserStatus evict'i ile burası
        // tazelenir; DB'den gelen isActive=false da burada yakalanır.
        if (!Boolean.TRUE.equals(cachedUser.getIsActive())) {
          sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "ACCOUNT_DEACTIVATED",
              "User account is deactivated");
          return;
        }

        // Cache'teki authorities'den Spring Security authority'leri oluştur
        List<GrantedAuthority> authorities = cachedUser.getAuthorities().stream()
            .map(SimpleGrantedAuthority::new)
            .collect(Collectors.toList());

        // CachedUserPrincipal oluştur
        CachedUserPrincipal principal = new CachedUserPrincipal(cachedUser, authorities);

        // Token geçerli, authentication set et
        UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
            principal, null, authorities);
        authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authToken);

      } catch (org.springframework.security.core.userdetails.UsernameNotFoundException e) {
        sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid token or user not found");
        return;
      } catch (Exception e) {
        log.error("Authentication error for user {}: {}", username, e.getMessage());
        sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Invalid token or user not found");
        return;
      }
    }

    chain.doFilter(request, response);
  }

  /**
   * Redis'ten CachedUserDetails oku (tenant'lı anahtar — S7).
   */
  private CachedUserDetails getUserFromCache(String tenantId, String username) {
    try {
      Object cached = redisTemplate.opsForValue()
          .get(UserAuthCacheService.userCacheKey(tenantId, username));
      if (cached instanceof CachedUserDetails) {
        return (CachedUserDetails) cached;
      }
      // Jackson deserialize etmiş olabilir — map'ten dönüştür
      if (cached != null) {
        return objectMapper.convertValue(cached, CachedUserDetails.class);
      }
    } catch (Exception e) {
      log.debug("Redis cache okunamadı (user: {}): {}", username, e.getMessage());
    }
    return null;
  }

  /**
   * DB'den User'ı yükle, CachedUserDetails'a dönüştür ve Redis'e yaz (tenant'lı anahtar — S7).
   * TenantContext JwtTenantFilter tarafından zaten set edilmiş olur:
   * JWT tenantId claim'i → ilgili tenant DB'si (admin dahil herkes kendi tenant DB'sinde).
   */
  private CachedUserDetails loadUserFromDbAndCache(String tenantId, String username, String loginSource) {
    // User, MEVCUT tenant context'inde (JWT tenantId claim'inden — JwtTenantFilter set eder)
    // yüklenir. basedb forcing YOK; her kullanıcı kendi tenant DB'sinde.
    User user = userRepository.findByUsername(username)
        .orElseThrow(() -> new org.springframework.security.core.userdetails.UsernameNotFoundException(
            "User not found: " + username));

    Set<String> authorities = new HashSet<>();
    if (user.getRoles() != null) {
      for (Role role : user.getRoles()) {
        authorities.add("ROLE_" + role.getName());
        if (role.getPermissions() != null) {
          for (Permission permission : role.getPermissions()) {
            authorities.add(permission.getName());
          }
        }
      }
    }

    CachedUserDetails cached = CachedUserDetails.builder()
        .id(user.getId())
        .username(user.getUsername())
        .password(user.getPassword())
        .email(user.getEmail())
        .isActive(user.getIsActive())
        .tokenVersion(user.getTokenVersion())
        .authorities(authorities)
        .mfaEnabled(user.getMfaEnabled())
        .build();

    try {
      redisTemplate.opsForValue().set(UserAuthCacheService.userCacheKey(tenantId, username),
          cached, UserAuthCacheService.USER_CACHE_TTL_MINUTES, TimeUnit.MINUTES);
    } catch (Exception e) {
      log.debug("Redis cache yazılamadı (user: {}): {}", username, e.getMessage());
    }

    return cached;
  }

  /**
   * Kullanıcının cache'ini invalidate et.
   * @deprecated UserAuthCacheService.evictUserCache(tenantId, username) kullanın
   */
  @Deprecated
  public void evictUserCache(String tenantId, String username) {
    userAuthCacheService.evictUserCache(tenantId, username);
  }

  private void sendErrorResponse(HttpServletResponse response, HttpStatus status, String errorCode, String message)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding("UTF-8");

    Map<String, Object> errorResponse = new HashMap<>();
    errorResponse.put("result", false);
    errorResponse.put("status", status.value());
    errorResponse.put("error", status.getReasonPhrase());
    errorResponse.put("errorCode", errorCode);
    errorResponse.put("message", message);

    objectMapper.writeValue(response.getWriter(), errorResponse);
  }

  /**
   * Cache'ten okunan kullanıcı bilgilerini Spring Security ile uyumlu hale getiren UserDetails implementasyonu.
   */
  public static class CachedUserPrincipal implements UserDetails {
    private final CachedUserDetails cachedUser;
    private final List<GrantedAuthority> authorities;

    public CachedUserPrincipal(CachedUserDetails cachedUser, List<GrantedAuthority> authorities) {
      this.cachedUser = cachedUser;
      this.authorities = authorities;
    }

    public CachedUserDetails getCachedUser() {
      return cachedUser;
    }

    public Long getUserId() {
      return cachedUser.getId();
    }

    @Override
    public java.util.Collection<? extends GrantedAuthority> getAuthorities() {
      return authorities;
    }

    @Override
    public String getPassword() {
      return cachedUser.getPassword() != null ? cachedUser.getPassword() : "";
    }

    @Override
    public String getUsername() {
      return cachedUser.getUsername();
    }

    @Override
    public boolean isAccountNonExpired() { return true; }

    @Override
    public boolean isAccountNonLocked() { return true; }

    @Override
    public boolean isCredentialsNonExpired() { return true; }

    @Override
    public boolean isEnabled() {
      return cachedUser.getIsActive() != null && cachedUser.getIsActive();
    }
  }
}
