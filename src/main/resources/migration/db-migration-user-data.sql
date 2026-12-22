-- Site kullanıcısının kendi kaydı (ör. takip listesi): GET/PUT /api/v1/users/me/data
--
-- YALNIZ kullanan tenant DB'sinde çalıştır (şu an: tenant4). JPA entity'si yoktur;
-- tablo olmayan tenant'ta uygulama normal açılır, yalnız bu uç "etkin değil" döner.
-- Hesap silinince kayıt da silinir (ON DELETE CASCADE).
CREATE TABLE IF NOT EXISTS user_data (
  user_id    BIGINT PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
  data       JSONB        NOT NULL,
  updated_at TIMESTAMP(6) NOT NULL DEFAULT now()
);

-- Bildirim postalarındaki "kapat" bağlantısının kişiye özel anahtarı (POST /user-data/opt-out).
ALTER TABLE user_data ADD COLUMN IF NOT EXISTS mail_token UUID NOT NULL DEFAULT gen_random_uuid();
CREATE UNIQUE INDEX IF NOT EXISTS uq_user_data_mail_token ON user_data (mail_token);
