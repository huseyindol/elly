package com.cms.service.impl;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.AmqpConnectException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import com.cms.config.RabbitMQConfig;
import com.cms.config.TenantContext;
import com.cms.dto.EmailMessage;
import com.cms.dto.EmailRequest;
import com.cms.entity.EmailLog;
import com.cms.entity.MailAccount;
import com.cms.enums.EmailStatus;
import com.cms.repository.EmailLogRepository;
import com.cms.service.IMailAccountService;

import tools.jackson.databind.ObjectMapper;

/** Kuyruk tüketicisi kaydı ancak commit'ten sonra görebilir: yayın commit'i beklemeli. */
class EmailServicePublishAfterCommitTest {

  private final EmailLogRepository logRepo = mock(EmailLogRepository.class);
  private final RabbitTemplate rabbit = mock(RabbitTemplate.class);
  private final IMailAccountService accounts = mock(IMailAccountService.class);
  private final EmailService service = new EmailService(logRepo, rabbit, new ObjectMapper(), accounts);
  private final TransactionTemplate tx = new TransactionTemplate(new NoOpTransactionManager());
  private final MailAccount account = new MailAccount();

  @BeforeEach
  void setUp() {
    ReflectionTestUtils.setField(account, "id", 3L);
    account.setActive(true);
    when(accounts.getEntityById(3L)).thenReturn(account);
    when(logRepo.save(any(EmailLog.class))).thenAnswer(inv -> {
      EmailLog saved = inv.getArgument(0);
      ReflectionTestUtils.setField(saved, "id", 55L);
      return saved;
    });
    TenantContext.setTenantId("tenant2");
  }

  @AfterEach
  void tearDown() {
    TenantContext.clear();
  }

  private static EmailRequest request() {
    return new EmailRequest("to@example.com", null, null, "Konu", "form-notification", Map.of("k", "v"), 3L);
  }

  private void verifyNotPublished() {
    verify(rabbit, never()).convertAndSend(anyString(), anyString(), any(Object.class));
  }

  private void verifyPublishedOnce() {
    ArgumentCaptor<EmailMessage> msg = ArgumentCaptor.forClass(EmailMessage.class);
    verify(rabbit).convertAndSend(eq(RabbitMQConfig.EMAIL_EXCHANGE),
        eq(RabbitMQConfig.EMAIL_ROUTING_KEY), msg.capture());
    assertEquals("tenant2", msg.getValue().getTenantId());
    assertEquals(55L, msg.getValue().getEmailLogId());
  }

  @Test
  void sendEmail_insideTransaction_publishesOnlyAfterCommit() {
    tx.executeWithoutResult(s -> {
      service.sendEmail(request());
      verifyNotPublished();
      TenantContext.setTenantId("baska"); // AuthService context'i commit'ten önce geri alır
    });
    verifyPublishedOnce();
  }

  @Test
  void sendEmail_rolledBack_neverPublishes() {
    tx.executeWithoutResult(s -> {
      service.sendEmail(request());
      s.setRollbackOnly();
    });
    verifyNotPublished();
  }

  /** Commit olmuş işlem, broker kapalı diye çağırana hata dönmemeli; kaydı EmailRescueJob kurtarır. */
  @Test
  void sendEmail_brokerDownAfterCommit_doesNotFailCaller() {
    doThrow(new AmqpConnectException(new java.net.ConnectException("kapalı")))
        .when(rabbit).convertAndSend(anyString(), anyString(), any(Object.class));
    assertDoesNotThrow(() -> tx.executeWithoutResult(s -> service.sendEmail(request())));
  }

  @Test
  void sendEmail_withoutTransaction_publishesImmediatelyAndReportsBrokerError() {
    service.sendEmail(request());
    verifyPublishedOnce();

    doThrow(new AmqpConnectException(new java.net.ConnectException("kapalı")))
        .when(rabbit).convertAndSend(anyString(), anyString(), any(Object.class));
    assertThrows(AmqpConnectException.class, () -> service.sendEmail(request()));
  }

  /** Tüketici commit'ten önce okursa kaydı hâlâ FAILED görür ve "zaten işlenmiş" deyip bırakır. */
  @Test
  void retry_publishesOnlyAfterCommit() {
    EmailLog failed = new EmailLog();
    ReflectionTestUtils.setField(failed, "id", 55L);
    failed.setStatus(EmailStatus.FAILED);
    failed.setMailAccount(account);
    when(logRepo.findByIdWithMailAccount(55L)).thenReturn(Optional.of(failed));

    tx.executeWithoutResult(s -> {
      service.retry(55L);
      verifyNotPublished();
    });
    verifyPublishedOnce();
  }

  private static class NoOpTransactionManager extends AbstractPlatformTransactionManager {
    @Override
    protected Object doGetTransaction() {
      return new Object();
    }

    @Override
    protected void doBegin(Object transaction, TransactionDefinition definition) {
    }

    @Override
    protected void doCommit(DefaultTransactionStatus status) {
    }

    @Override
    protected void doRollback(DefaultTransactionStatus status) {
    }
  }
}
