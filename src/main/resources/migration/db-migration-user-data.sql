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
