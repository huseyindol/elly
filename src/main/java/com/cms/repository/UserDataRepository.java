package com.cms.repository;

import java.util.List;
import java.util.Optional;

import javax.sql.DataSource;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * user_data: site kullanıcısının kendi kaydı (ör. takip listesi), kullanıcı başına tek JSON.
 *
 * <p>Bilinçli olarak JPA entity'si YOK (bkz. {@link PostEmbeddingRepository}): prod
 * {@code ddl-auto=validate} tabloyu her tenant'ta arardı. Tablo yalnız kullanan tenant'ta açılır
 * ({@code migration/db-migration-user-data.sql}); olmayan tenant'ta yalnız bu özellik kapalıdır.
 */
@Repository
public class UserDataRepository {

  private final NamedParameterJdbcTemplate jdbc;

  public UserDataRepository(DataSource dataSource) {
    this.jdbc = new NamedParameterJdbcTemplate(dataSource);
  }

  /** Tablo bu tenant DB'sinde var mı (migration uygulanmış mı). */
  public boolean isReady() {
    return Boolean.TRUE.equals(jdbc.queryForObject(
        "SELECT to_regclass('user_data') IS NOT NULL", new MapSqlParameterSource(), Boolean.class));
  }

  public Optional<String> find(long userId) {
    List<String> rows = jdbc.queryForList("SELECT data::text FROM user_data WHERE user_id = :userId",
        new MapSqlParameterSource("userId", userId), String.class);
    return rows.stream().findFirst();
  }

  public void save(long userId, String json) {
    jdbc.update("""
        INSERT INTO user_data (user_id, data, updated_at) VALUES (:userId, CAST(:data AS jsonb), now())
        ON CONFLICT (user_id) DO UPDATE SET data = EXCLUDED.data, updated_at = now()
        """, new MapSqlParameterSource("userId", userId).addValue("data", json));
  }

  /** E-postadaki kişiye özel anahtarla bildirim izinlerini kapatır. Anahtar tanınmazsa 0 döner. */
  public int optOut(java.util.UUID mailToken) {
    return jdbc.update("""
        UPDATE user_data SET data = data || '{"mailOptOut": true}'::jsonb, updated_at = now()
        WHERE mail_token = :token
        """, new MapSqlParameterSource("token", mailToken));
  }

  /** Hesap silinirken: o adrese giden üyelik postalarının kayıtları (adres ve bağlantı içerirler). */
  public void deleteMailLogsOf(String email) {
    jdbc.update("DELETE FROM email_logs WHERE lower(recipient) = lower(:email)",
        new MapSqlParameterSource("email", email));
  }

  /** Hesap silinirken: kullanıcının bildirimleri ve yöneticilere giden, e-postasını içeren kayıt bildirimi. */
  public void deleteNotificationsOf(long userId) {
    jdbc.update("""
        DELETE FROM notifications
        WHERE user_id = :userId OR (type = 'USER_REGISTERED' AND metadata ->> 'userId' = :userIdText)
        """, new MapSqlParameterSource("userId", userId).addValue("userIdText", String.valueOf(userId)));
  }
}
