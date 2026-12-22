package com.cms.service;

/** Şifreli tenant hesapları: doğrulama postasını yeniden gönderme ve şifre sıfırlama. */
public interface IAccountRecoveryService {

  /** E-posta gönderten uçların sınırı; aşılırsa 429. Tenant context'i kurulu olmalı. */
  void checkMailLimit(String email, String clientIp);

  /** Doğrulanmamış hesaba yeni bağlantı gönderir. Hesap yoksa ya da doğrulanmışsa sessizce geçer. */
  void resendVerification(String email);

  /** Hesap varsa sıfırlama bağlantısı gönderir; yoksa ya da panel hesabıysa sessizce geçer. */
  void requestPasswordReset(String email);

  /**
   * Yeni şifreyi yazar, bütün oturumları düşürür ve e-postayı doğrulanmış sayar (bağlantı o adrese gitti).
   */
  void resetPassword(String token, String newPassword);
}
