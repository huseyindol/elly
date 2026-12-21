package com.cms.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.cms.config.DataSourceConfig;
import com.cms.config.TenantContext;
import com.cms.service.OAuthProviderClient.GoogleClient;

import tools.jackson.databind.ObjectMapper;

/** Google istemcisi: tenant'ın kendi kaydı varsa o, eksikse ortak kayıt. */
class OAuthProviderClientTenantTest {

  @AfterEach
  void clear() {
    TenantContext.clear();
  }

  @Test
  void tenantClientOnlyWhenBothValuesAreSet() {
    var tenants = new DataSourceConfig.TenantDataSourceProperties();
    var own = new DataSourceConfig.TenantDataSourceConfig();
    own.setGoogleClientId("own-id");
    own.setGoogleClientSecret("own-secret");
    var half = new DataSourceConfig.TenantDataSourceConfig();
    half.setGoogleClientId("half-id");
    half.setGoogleClientSecret(" ");
    tenants.getDatasources().put("tenant4", own);
    tenants.getDatasources().put("tenant3", half);
    tenants.getDatasources().put("tenant1", new DataSourceConfig.TenantDataSourceConfig());

    var client = new OAuthProviderClient(new ObjectMapper(), tenants);
    ReflectionTestUtils.setField(client, "googleClientId", "global-id");
    ReflectionTestUtils.setField(client, "googleClientSecret", "global-secret");
    var global = new GoogleClient("global-id", "global-secret");

    TenantContext.setTenantId("tenant4");
    assertEquals(new GoogleClient("own-id", "own-secret"), client.googleClient());
    TenantContext.setTenantId("tenant3");
    assertEquals(global, client.googleClient());
    TenantContext.setTenantId("tenant1");
    assertEquals(global, client.googleClient());
    TenantContext.clear();
    assertEquals(global, client.googleClient());
  }
}
