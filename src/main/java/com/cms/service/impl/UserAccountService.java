package com.cms.service.impl;

import java.nio.charset.StandardCharsets;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.cms.config.UserAuthCacheService;
import com.cms.entity.User;
import com.cms.exception.BadRequestException;
import com.cms.exception.ForbiddenException;
import com.cms.repository.RefreshTokenRepository;
import com.cms.repository.UserDataRepository;
import com.cms.repository.UserRepository;
import com.cms.service.IUserAccountService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserAccountService implements IUserAccountService {

  static final int MAX_DATA_BYTES = 16 * 1024;

  private final UserRepository userRepository;
  private final RefreshTokenRepository refreshTokenRepository;
  private final UserDataRepository userDataRepository;
  private final UserAuthCacheService userAuthCacheService;
  private final ObjectMapper objectMapper;

  @Override
  @Transactional(readOnly = true)
  public JsonNode getMyData(String username) {
    User user = siteUser(username);
    requireTable();
    return userDataRepository.find(user.getId())
        .map(objectMapper::readTree)
        .orElseGet(objectMapper::createObjectNode);
  }

  @Override
  @Transactional
  public JsonNode saveMyData(String username, JsonNode data) {
    User user = siteUser(username);
    if (data == null || !data.isObject()) {
      throw new BadRequestException("Kayıt bir JSON nesnesi olmalı");
    }
    String json = objectMapper.writeValueAsString(data);
    if (json.getBytes(StandardCharsets.UTF_8).length > MAX_DATA_BYTES) {
      throw new BadRequestException("Kayıt çok büyük (en çok 16 KB)");
    }
    requireTable();
    userDataRepository.save(user.getId(), json);
    return data;
  }

  @Override
  @Transactional
  public void optOutOfMail(java.util.UUID mailToken) {
    requireTable();
    if (userDataRepository.optOut(mailToken) == 0) {
      throw new BadRequestException("Bağlantı geçersiz ya da hesap silinmiş");
    }
  }

  @Override
  @Transactional
  public void deleteMyAccount(String username) {
    User user = siteUser(username);
    userDataRepository.deleteNotificationsOf(user.getId());
    userDataRepository.deleteMailLogsOf(user.getEmail());
    refreshTokenRepository.deleteByUserId(user.getId());
    userRepository.delete(user); // user_data satırı ON DELETE CASCADE ile gider
    userAuthCacheService.evictUserCacheAfterCommit(username);
    log.info("Kullanici kendi hesabini sildi: id={}", user.getId());
  }

  /** Yalnız TENANT rollü (site) hesap; panel hesapları bu uçları kullanamaz. */
  private User siteUser(String username) {
    User user = userRepository.findByUsername(username)
        .orElseThrow(() -> new BadRequestException("User not found"));
    boolean siteOnly = user.getRoles() != null && !user.getRoles().isEmpty()
        && user.getRoles().stream().allMatch(r -> "TENANT".equals(r.getName()));
    if (!siteOnly) {
      throw new ForbiddenException("Bu işlem yalnız site hesapları içindir");
    }
    return user;
  }

  private void requireTable() {
    if (!userDataRepository.isReady()) {
      throw new BadRequestException("Kullanıcı kaydı bu sitede etkin değil");
    }
  }
}
