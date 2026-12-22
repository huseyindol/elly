package com.cms.service;

import tools.jackson.databind.JsonNode;

/** Site kullanıcısının (TENANT rolü) kendi hesabı üzerindeki işlemleri. */
public interface IUserAccountService {

  /** Kullanıcının kendi kaydı; hiç yazılmadıysa boş nesne. */
  JsonNode getMyData(String username);

  /** Kaydın tamamını değiştirir. JSON nesnesi olmalı, en çok 16 KB. */
  JsonNode saveMyData(String username, JsonNode data);

  /**
   * E-postadaki "bildirimleri kapat" bağlantısı: oturum gerekmez, anahtar kişiye özeldir. Kayda
   * {@code mailOptOut: true} yazar; e-posta gönderen işler buna uymalıdır.
   */
  void optOutOfMail(java.util.UUID mailToken);

  /** Hesabı ve ona bağlı verileri kalıcı siler. Panel hesapları bu yolla silinemez. */
  void deleteMyAccount(String username);
}
