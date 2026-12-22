package com.cms.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.test.util.ReflectionTestUtils;

import com.cms.entity.MailAccount;
import com.cms.util.AesEncryptor;

/** Tenant'lar ayri DB'de oldugundan mail hesabi id'leri cakisir; SMTP baglantisi paylasilmamali. */
class TenantMailSenderFactoryTest {

  private TenantMailSenderFactory factory;

  @BeforeEach
  void setUp() {
    AesEncryptor aes = mock(AesEncryptor.class);
    when(aes.decrypt(anyString())).thenReturn("x");
    factory = new TenantMailSenderFactory(aes);
  }

  @AfterEach
  void tearDown() {
    TenantContext.clear();
  }

  @Test
  void ayniIdliHesaplarTenantlarArasindaKarismaz() {
    assertThat(user(sender("tenant3", "a@example.com"))).isEqualTo("a@example.com");
    assertThat(user(sender("tenant4", "b@example.com"))).isEqualTo("b@example.com");
    assertThat(user(sender("tenant3", "a@example.com"))).isEqualTo("a@example.com");
  }

  @Test
  void evictYalnizAktifTenantinHesabiniSiler() {
    JavaMailSender t3 = sender("tenant3", "a@example.com");
    JavaMailSender t4 = sender("tenant4", "b@example.com");

    TenantContext.setTenantId("tenant4");
    factory.evict(1L);

    assertThat(sender("tenant3", "a@example.com")).isSameAs(t3);
    assertThat(sender("tenant4", "b@example.com")).isNotSameAs(t4);
  }

  private JavaMailSender sender(String tenant, String username) {
    TenantContext.setTenantId(tenant);
    MailAccount account = new MailAccount();
    ReflectionTestUtils.setField(account, "id", 1L);
    account.setSmtpHost("smtp.example.com");
    account.setSmtpPort(465);
    account.setSmtpUsername(username);
    account.setSmtpPassword("x");
    return factory.getMailSender(account);
  }

  private String user(JavaMailSender sender) {
    return ((JavaMailSenderImpl) sender).getUsername();
  }
}
