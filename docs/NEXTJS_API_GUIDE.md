# Elly CMS API Endpoints

Base URL: `http://localhost:8080`

---

## Authentication

> **Kullanıcı Depolama Mimarisi (basedb KALDIRILDI — tamamen tenant-scoped):**
> - **Admin kullanıcılar** → kendi `tenantX` DB'sinde tutulur. `loginSource: "admin"` token ile tüm endpoint'ler JWT `tenantId` claim'indeki tenant DB'sine gider.
> - **Tenant kullanıcılar** → kendi `tenantX` DB'lerinde tutulur. `loginSource: "tenant"` token ile tüm endpoint'ler (auth dahil) tenantX'e gider.
>
> **JWT Claim'leri:** Her access token şu bilgileri içerir:
> - `loginSource`: `"admin"` veya `"tenant"` — hangi DB'de işlem yapılacağını belirler
> - `tenantId`: Kullanıcının hangi DB'ye yönlendirileceği (ör. `"tenant1"`)
>
> Panel'de admin işlemleri için `loginSource: "admin"` olan token gerekir.

---

### POST /api/v1/auth/register
Yeni kullanıcı kaydı.

> **Güvenlik notu (S9):** E-posta/kullanıcı adı çakışmasında dönen `409` mesajı NÖTRDÜR
> ("Registration could not be completed...") — kayıtlı e-posta adresleri ifşa edilmez
> (kullanıcı sayımı/enumarasyon kapalı).

**Body:**
```json
{
  "username": "string",           // zorunlu, min 3, max 50 karakter
  "email": "string",              // zorunlu, geçerli email
  "password": "string",           // zorunlu, min 6 karakter
  "firstName": "string",          // opsiyonel
  "lastName": "string",           // opsiyonel
  "managedTenants": ["tenant1"]   // opsiyonel, admin kullanıcılar için yönetilen tenant listesi
}
```

---

### POST /api/v1/auth/login
Kullanıcı girişi. İki farklı akış desteklenir:

#### Tenant Login (panel/uygulama kullanıcıları)
```json
{
  "usernameOrEmail": "string",  // zorunlu
  "password": "string",         // zorunlu
  "tenantId": "tenant1",        // zorunlu — hangi tenant DB'sine giriş yapılacak
  "loginType": "tenant"         // opsiyonel, default "tenant"
}
```
Token'da `loginSource: "tenant"` ve `tenantId: "tenant1"` bulunur.

#### Admin Login (tüm tenant'ları yöneten yönetici)
```json
{
  "usernameOrEmail": "string",  // zorunlu
  "password": "string",         // zorunlu
  "loginType": "admin"          // zorunlu — tenantId gönderme
}
```
Token'da `loginSource: "admin"` bulunur. Kullanıcı `managedTenants` listesinde yetkili olmalıdır.

**Response (her iki akış için):**
```json
{
  "result": true,
  "data": {
    "token": "string",           // JWE access token (30 dakika geçerli)
    "refreshToken": "string",    // JWE refresh token (90 gün geçerli, sliding)
    "type": "Bearer",
    "userId": 1,
    "username": "string",
    "email": "string",
    "userCode": "string",        // firstName + lastName baş harfleri
    "expiredDate": 1735516528560 // access token bitiş zamanı (ms)
  }
}
```

> **Brute-force koruması (login):** Aynı `tenantId + usernameOrEmail` için **5** başarısız
> deneme veya aynı IP için **30** başarısız deneme sonrası **15 dakika** boyunca
> `429 Too Many Requests` (`errorCode: TOO_MANY_REQUESTS`) döner. Başarılı girişte
> (MFA adımına düşen doğrulamada dahil) sayaç sıfırlanır.

---

### POST /api/v1/auth/refresh
Token yenileme. **Çoklu cihaz (multi-device) oturumları desteklenir**: aynı kullanıcı
hem web panelde hem mobilde aynı anda oturum tutabilir (kullanıcı başına en fazla 10
aktif cihaz). Yalnız kullanılan refresh token döndürülür (sliding 90 gün) ve eski
refresh token geçersiz olur; diğer cihazların erişim/yenileme anahtarları korunur.

**Body:**
```json
{
  "refreshToken": "string"  // zorunlu
}
```

**Response:** Login response ile aynı yapı — yeni `token` ve `refreshToken` döner.

> **Depolama notu (S5):** Refresh token'lar veritabanında **SHA-256 hash** olarak saklanır.
> `refresh_tokens.user_id` üzerindeki tekil kısıt kaldırılmıştır (bkz. `db-migration-multi-device-refresh-tokens.sql`).

---

### POST /api/v1/auth/logout
Oturumu kapatır (S4). `Authorization: Bearer` access token zorunludur (permitAll
path altındadır ama principal yoksa `401` döner).

**Body (opsiyonel) / Query:**
- Body'de `{"refreshToken": "..."}` veya `refreshToken` cookie'si gönderilirse **yalnız o
  cihazın** oturumu kapatılır (diğer cihazlar açık kalır).
- Gönderilmezse veya `?allDevices=true` verilirse kullanıcının **tüm cihazlardaki**
  refresh token'ları silinir ve `tokenVersion` artırılır (tüm access token'lar anında geçersiz).

**Etkisi:**
- İlgili (veya tüm) refresh token DB'den silinir; `?allDevices=true` / token'sız çağrıda `tokenVersion` artırılır.
- Oturum cookie'leri (`accessToken`, `refreshToken`, `userCode`, `expiredDate`) `Max-Age=0` ile temizlenir.
- Tüm cihaz kapatmada auth cache evict edilir.

**Response:**
```json
{ "result": true, "data": true }
```

**Hatalar:** `401` (`UNAUTHORIZED` — token yok/geçersiz).

> **changePassword etkisi (S10):** `PUT /api/v1/users/me/password` başarılı olduğunda da aynı
> oturum iptali uygulanır — şifresini değiştiren kullanıcının tüm oturumları düşer, diğer
> cihazlar `401` alıp login ekranına yönlendirilir.

---

### GET /api/v1/auth/decode
Mevcut token'ın claim'lerini çözer. Token geçerliliğini ve içeriğini kontrol etmek için kullanılır.

**Header:** `Authorization: Bearer <token>`

**Response:**
```json
{
  "result": true,
  "data": {
    "username": "string",
    "userId": 1,
    "tenantId": "tenant1",       // null olabilir (admin token'larında)
    "tokenVersion": 3,
    "expiration": 1735516528560  // ms
  }
}
```

---

### Sosyal Giriş (Google / GitHub)

Tenant sitede sosyal kayıt/giriş vardır (Tem 2026'da tenant-scoped olarak yeniden eklendi).
Akış: `/api/auth/social/start/{provider}` (Next route, state cookie + provider redirect) →
callback → backend `POST /api/v1/public/{tid}/auth/social/{provider}` `{ code, redirectUri }` —
code takası BACKEND'de yapılır, yanıt normal login ile aynıdır (httpOnly cookie zinciri).
Yalnız TENANT rolü; panelde sosyal giriş yoktur. Detay: backend `docs/OAUTH2_SETUP.md`.

---

### Şifreli üyelik: doğrulama ve şifre sıfırlama

| Uç (`/api/v1/public/{tid}` altında) | İş |
|---|---|
| `POST /auth/register` | Hesabı açar; posta `{frontendUrl}/verify-email?token=…&tenantId=…` bağlantısını taşır (24 saat) |
| `GET /auth/verify?token=&tenantId=` | E-postayı doğrular; doğrulanmadan şifreyle giriş `400` |
| `POST /auth/verify/resend` `{ email }` | Doğrulanmamış hesaba yeni bağlantı gönderir |
| `POST /auth/password/forgot` `{ email }` | `{frontendUrl}/reset-password?token=…` bağlantısını gönderir (60 dakika, tek kullanımlık) |
| `POST /auth/password/reset` `{ token, password }` | Şifreyi yazar, e-postayı doğrular, bütün oturumları düşürür. Kötü bağlantı → `400` |

- `resend` ve `forgot` hesap olsun olmasın aynı yanıtı verir. Panel hesaplarına posta gitmez.
- Kayıt, `resend` ve `forgot` birlikte sayılır: e-posta adresi başına saatte 5, IP başına saatte 60; aşılırsa `429`.
- Posta için tenant'ta **aktif** bir mail hesabı gerekir (birincil olan, yoksa ilk eklenen); hiç yoksa istek `200` döner ama posta gitmez (log'da uyarı).
- Şablonlar: `email-verification`, `password-reset`. Tenant'a özel görünüm için `email_templates` satırı eklenir.

---

### Site kullanıcısının kendi hesabı

Hepsi `Authorization: Bearer` ister ve yalnız **TENANT** rollü hesaplara açıktır (panel hesabı → `403`).

| Uç | İş |
|---|---|
| `GET /api/v1/users/me/data` | Kullanıcının kendi kaydı (serbest JSON nesnesi); hiç yazılmadıysa `{}` |
| `PUT /api/v1/users/me/data` | Kaydın **tamamını** değiştirir. Gövde JSON nesnesi olmalı, en çok 16 KB (`400`) |
| `DELETE /api/v1/users/me` | Hesabı kalıcı siler: kayıt, oturumlar, bildirimler, o adrese giden postaların kayıtları. Eski token'lar anında `401` alır |

| `POST /api/v1/public/{tid}/user-data/opt-out` `{ token }` | Oturumsuz: bildirim postasındaki kişiye özel anahtarla (`user_data.mail_token`) kayda `mailOptOut: true` yazar. Tanınmayan anahtar → `400` |

`user_data` tablosu yalnız kullanan tenant'ta açılır (`migration/db-migration-user-data.sql`; şu an
tenant4). Tablo yoksa `/data` uçları `400 — Kullanıcı kaydı bu sitede etkin değil` döner.

> `PUT /api/v1/users/me` ile **e-posta değişirse** yeni adres doğrulanmamış sayılır ve doğrulama maili
> gider; tenant kullanıcısı yeni adresini doğrulamadan şifreyle giriş yapamaz.

---

## Authorization (RBAC)

> **⚠️ ÖNEMLİ:** Tüm API endpoint'leri (auth hariç) artık **JWT authentication** ve **permission bazlı yetkilendirme** gerektirir.

### Yetkilendirme Mimarisi

Sistem iki katmanlı bir RBAC (Role-Based Access Control) yapısı kullanır:
- **User** → birden fazla **Role** atanabilir
- **Role** → birden fazla **Permission** içerir
- Her API endpoint'i belirli bir permission gerektirir (ör: `posts:create`, `pages:read`)

### Varsayılan Roller

| Rol | Açıklama | İzinler |
|-----|----------|----------|
| `SUPER_ADMIN` | Tam yetki | Tüm 40+ izin |
| `ADMIN` | Panel yönetimi | `roles:*` ve `users:manage` hariç tümü |
| `EDITOR` | İçerik yönetimi | İçerik modülleri (posts, pages, components, widgets, banners, assets, comments, forms, ratings, contents, basic_infos) |
| `VIEWER` | Sadece okuma | Tüm `*:read` izinleri |

### Permission Formatı

Permission'lar `modül:işlem` formatındadır:

| Modül | İzinler |
|-------|----------|
| posts | `posts:create`, `posts:read`, `posts:update`, `posts:delete` |
| pages | `pages:create`, `pages:read`, `pages:update`, `pages:delete` |
| components | `components:create`, `components:read`, `components:update`, `components:delete` |
| widgets | `widgets:create`, `widgets:read`, `widgets:update`, `widgets:delete` |
| banners | `banners:create`, `banners:read`, `banners:update`, `banners:delete` |
| assets | `assets:create`, `assets:read`, `assets:update`, `assets:delete` |
| comments | `comments:create`, `comments:read`, `comments:delete` |
| forms | `forms:create`, `forms:read`, `forms:update`, `forms:delete`, `forms:submissions:read` |
| ratings | `ratings:create`, `ratings:read` |
| contents | `contents:create`, `contents:read`, `contents:update`, `contents:delete` |
| basic_infos | `basic_infos:create`, `basic_infos:read`, `basic_infos:update`, `basic_infos:delete` |
| mail | `mail:create`, `mail:read`, `mail:update`, `mail:delete` |
| emails | `emails:send`, `emails:read` |
| cache | `cache:read`, `cache:manage` |
| tenants | `tenants:read`, `tenants:manage` |
| users | `users:read`, `users:update`, `users:manage` |
| roles | `roles:create`, `roles:read`, `roles:update`, `roles:delete` |

### Yetkilendirme Hataları

Yetkisiz erişimde aşağıdaki response döner:

**401 Unauthorized** (Token yok veya geçersiz):
```json
{
  "result": false,
  "status": 401,
  "error": "Unauthorized",
  "errorCode": "AUTHENTICATION_REQUIRED",
  "message": "Authentication required"
}
```

**403 Forbidden** (Token geçerli ama yetki yok):
```json
{
  "result": false,
  "status": 403,
  "error": "Forbidden",
  "errorCode": "ACCESS_DENIED",
  "message": "You do not have permission to access this resource"
}
```

### Next.js Entegrasyonu

```ts
// lib/api.ts — Yetkilendirilmiş API çağrısı
const response = await fetch(`${API_BASE}/api/v1/posts`, {
  method: 'POST',
  headers: {
    'Authorization': `Bearer ${accessToken}`,
    'Content-Type': 'application/json'
  },
  body: JSON.stringify(postData)
});

if (response.status === 403) {
  // Kullanıcının bu işlem için yetkisi yok
  throw new Error('Bu işlem için yetkiniz bulunmuyor');
}
```

### Authentication Gerektirmeyen Endpoint'ler

| Endpoint | Açıklama |
|----------|----------|
| `/api/v1/auth/**` | Login, register, token refresh |
| `/api/v1/public/{tid}/**` | Public tenant endpoint'leri (anonim GET/POST) |
| `/swagger-ui/**`, `/api-docs/**` | API dokümantasyonu |
| `/actuator/**` | Health check |

---

## Pages

### GET /api/v1/pages/{slug}
Sayfa getir (slug ile).

**Path Parameters:**
- `slug`: Sayfa slug'ı

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "title": "string",
    "description": "string",
    "slug": "string",
    "status": true,
    "seoInfo": { ... },
    "components": [ ... ]
  }
}
```

---

### GET /api/v1/pages/list
Tüm sayfaları listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "description": "string",
      "slug": "string",
      "status": true,
      "seoInfo": { ... },
      "components": [ ... ]
    }
  ]
}
```

---

### GET /api/v1/pages/list/summary
Sayfa özetlerini listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "slug": "string",
      "status": true
    }
  ]
}
```

---

### GET /api/v1/pages/list/paged
Sayfalı sayfa listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "description": "string",
        "slug": "string",
        "status": true,
        "seoInfo": { ... },
        "components": [ ... ]
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/pages/list/summary/paged
Sayfalı sayfa özet listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "slug": "string",
        "status": true
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/pages
Sayfa oluştur.

**Body:**
```json
{
  "title": "string",
  "description": "string",
  "slug": "string",
  "status": true,
  "componentIds": [1, 2],    // opsiyonel
  "seoInfo": {
    "title": "string",
    "description": "string",
    "keywords": "string",
    "canonicalUrl": "string",
    "noIndex": false,
    "noFollow": false
  }
}
```

---

### PUT /api/v1/pages/{id}
Sayfa güncelle.

**Path Parameters:**
- `id`: Sayfa ID

**Body:** (POST ile aynı)

---

### DELETE /api/v1/pages/{id}
Sayfa sil.

**Path Parameters:**
- `id`: Sayfa ID

---

## Posts

### GET /api/v1/posts/{id}
Post getir.

**Path Parameters:**
- `id`: Post ID

---

### GET /api/v1/posts/list
Tüm postları listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "content": "string",
      "slug": "string",
      "status": true,
      "orderIndex": 1,
      "seoInfo": { ... }
    }
  ]
}
```

---

### GET /api/v1/posts/list/summary
Post özetlerini listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "slug": "string",
      "status": true,
      "orderIndex": 1
    }
  ]
}
```

---

### GET /api/v1/posts/list/paged
Sayfalı post listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "content": "string",
        "slug": "string",
        "status": true,
        "orderIndex": 1,
        "seoInfo": { ... }
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/posts/list/summary/paged
Sayfalı post özet listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "slug": "string",
        "status": true,
        "orderIndex": 1
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/posts
Post oluştur.

**Body:**
```json
{
  "title": "string",
  "content": "string",
  "slug": "string",
  "status": true,
  "orderIndex": 1,
  "seoInfo": {
    "title": "string",
    "description": "string",
    "keywords": "string",
    "canonicalUrl": "string",
    "noIndex": false,
    "noFollow": false
  }
}
```

---

### PUT /api/v1/posts/{id}
Post güncelle.

**Path Parameters:**
- `id`: Post ID

**Body:** (POST ile aynı)

---

### DELETE /api/v1/posts/{id}
Post sil.

**Path Parameters:**
- `id`: Post ID

---

## Comments

### GET /api/v1/comments/{id}
Yorum getir.

**Path Parameters:**
- `id`: Yorum ID

---

### GET /api/v1/comments/post/{postId}
Post'a ait yorumları getir.

**Path Parameters:**
- `postId`: Post ID

---

### POST /api/v1/comments
Yorum ekle.

**Body:**
```json
{
  "name": "string",
  "email": "string",           // zorunlu, geçerli email
  "content": "string",
  "postId": 1,                 // zorunlu
  "status": true,
  "parentCommentId": null      // alt yorum için parent ID
}
```

---

### DELETE /api/v1/comments/{id}
Yorum sil.

**Path Parameters:**
- `id`: Yorum ID

---

## Ratings

### GET /api/v1/ratings/{id}
Rating getir.

**Path Parameters:**
- `id`: Rating ID

---

### GET /api/v1/ratings/post/{postId}
Post'a ait ratingleri getir.

**Path Parameters:**
- `postId`: Post ID

---

### GET /api/v1/ratings/stats/{postId}
Post rating istatistikleri.

**Path Parameters:**
- `postId`: Post ID

**Response:**
```json
{
  "postId": 1,
  "averageRating": 4.5,
  "totalRatings": 10
}
```

---

### POST /api/v1/ratings
Rating ekle.

**Body:**
```json
{
  "postId": 1,        // zorunlu
  "rating": 5,        // zorunlu, 1-5 arası
  "comment": "string" // opsiyonel
}
```

---

## Banners

### GET /api/v1/banners/{id}
Banner getir.

**Path Parameters:**
- `id`: Banner ID

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "title": "string",
    "altText": "string",
    "images": {
      "desktop": "string",
      "tablet": "string",
      "mobile": "string"
    },
    "link": "string",
    "target": "_blank",
    "type": "string",
    "orderIndex": 1,
    "status": true,
    "subFolder": "string"
  }
}
```

---

### GET /api/v1/banners/list
Tüm bannerları listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "altText": "string",
      "images": {
        "desktop": "string",
        "tablet": "string",
        "mobile": "string"
      },
      "link": "string",
      "target": "_blank",
      "type": "string",
      "orderIndex": 1,
      "status": true,
      "subFolder": "string"
    }
  ]
}
```

---

### GET /api/v1/banners/list/{subFolder}
Belirli bir subFolder'daki bannerları listele.

**Path Parameters:**
- `subFolder`: Alt klasör adı

**Response:** (list ile aynı format)

---

### GET /api/v1/banners/list/summary
Banner özetlerini listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "status": true,
      "orderIndex": 1
    }
  ]
}
```

---

### GET /api/v1/banners/list/summary/{subFolder}
Belirli bir subFolder'daki banner özetlerini listele.

**Path Parameters:**
- `subFolder`: Alt klasör adı

**Response:** (summary ile aynı format)

---

### GET /api/v1/banners/sub-folders
Tüm mevcut subFolder listesini döndürür.

**Response:**
```json
{
  "result": true,
  "data": ["promo", "hero", "sidebar"]
}
```

---

### GET /api/v1/banners/list/paged
Sayfalı banner listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "altText": "string",
        "images": { ... },
        "link": "string",
        "target": "_blank",
        "type": "string",
        "orderIndex": 1,
        "status": true,
        "subFolder": "string"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/banners/list/summary/paged
Sayfalı banner özet listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "status": true,
        "orderIndex": 1
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/banners
Banner oluştur.

**Content-Type:** `multipart/form-data`

**Form Fields:**
- `data`: JSON string (DtoBannerIU formatında, zorunlu)
- `desktop`: file (opsiyonel, desktop görsel)
- `tablet`: file (opsiyonel, tablet görsel)
- `mobile`: file (opsiyonel, mobil görsel)

**data JSON formatı:**
```json
{
  "title": "string",
  "altText": "string",
  "link": "string",
  "target": "_blank | _self",
  "type": "string",
  "orderIndex": 1,
  "status": true,
  "subFolder": "string",
  "images": {
    "desktop": "https://...",
    "tablet": "https://...",
    "mobile": "https://..."
  }
}
```

> **Not:** Dosya yüklemek istiyorsanız `desktop`, `tablet`, `mobile` form field'larını kullanın.
> Doğrudan URL göndermek istiyorsanız `data` JSON içindeki `images` objesini kullanın.

---

### PUT /api/v1/banners/{id}
Banner güncelle.

**Path Parameters:**
- `id`: Banner ID

**Content-Type:** `multipart/form-data`

**Form Fields:** (POST ile aynı)

---

### DELETE /api/v1/banners/{id}
Banner sil.

**Path Parameters:**
- `id`: Banner ID

---

## Components

### GET /api/v1/components/{id}
Component getir.

**Path Parameters:**
- `id`: Component ID

---

### GET /api/v1/components/list
Tüm componentleri listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "string",
      "description": "string",
      "type": "BANNER | WIDGET | FORM",
      "content": "string",
      "orderIndex": 1,
      "status": true,
      "pages": [ ... ],
      "banners": [ ... ],
      "widgets": [ ... ],
      "forms": [ ... ]
    }
  ]
}
```

---

### GET /api/v1/components/list/summary
Component özetlerini listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "string",
      "type": "BANNER | WIDGET | FORM",
      "status": true,
      "orderIndex": 1
    }
  ]
}
```

---

### GET /api/v1/components/list/paged
Sayfalı component listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "name": "string",
        "description": "string",
        "type": "BANNER | WIDGET | FORM",
        "content": "string",
        "orderIndex": 1,
        "status": true,
        "pages": [ ... ],
        "banners": [ ... ],
        "widgets": [ ... ],
        "forms": [ ... ]
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/components/list/summary/paged
Sayfalı component özet listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "name": "string",
        "type": "BANNER | WIDGET | FORM",
        "status": true,
        "orderIndex": 1
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/components
Component oluştur.

**Body:**
```json
{
  "name": "string",
  "description": "string",
  "type": "BANNER | WIDGET | FORM",
  "content": "string",
  "orderIndex": 1,
  "status": true,
  "pageIds": [1, 2],      // opsiyonel
  "bannerIds": [1],       // opsiyonel, sadece type=BANNER
  "widgetIds": [1],       // opsiyonel, sadece type=WIDGET
  "formIds": [1]          // opsiyonel, sadece type=FORM
}
```

> **Not:** `type` değerine göre sadece ilgili ID listesi gönderilebilir.
> BANNER → `bannerIds`, WIDGET → `widgetIds`, FORM → `formIds`.
> Yanlış tip kombinasyonu validation hatası döndürür.

---

### PUT /api/v1/components/{id}
Component güncelle.

**Path Parameters:**
- `id`: Component ID

**Body:** (POST ile aynı)

---

### DELETE /api/v1/components/{id}
Component sil.

**Path Parameters:**
- `id`: Component ID

---

## Widgets

### GET /api/v1/widgets/{id}
Widget getir.

**Path Parameters:**
- `id`: Widget ID

---

### GET /api/v1/widgets/list
Tüm widgetları listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "string",
      "description": "string",
      "type": "BANNER | POST",
      "content": "string",
      "orderIndex": 1,
      "status": true,
      "banners": [ ... ],
      "posts": [ ... ]
    }
  ]
}
```

---

### GET /api/v1/widgets/list/summary
Widget özetlerini listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "string",
      "type": "BANNER | POST",
      "status": true,
      "orderIndex": 1
    }
  ]
}
```

---

### GET /api/v1/widgets/list/paged
Sayfalı widget listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "name": "string",
        "description": "string",
        "type": "BANNER | POST",
        "content": "string",
        "orderIndex": 1,
        "status": true,
        "banners": [ ... ],
        "posts": [ ... ]
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/widgets/list/summary/paged
Sayfalı widget özet listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "name": "string",
        "type": "BANNER | POST",
        "status": true,
        "orderIndex": 1
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/widgets
Widget oluştur.

**Body:**
```json
{
  "name": "string",
  "description": "string",
  "type": "BANNER | POST",
  "content": "string",
  "orderIndex": 1,
  "status": true,
  "bannerIds": [1, 2],    // opsiyonel
  "postIds": [1, 2]       // opsiyonel
}
```

---

### PUT /api/v1/widgets/{id}
Widget güncelle.

**Path Parameters:**
- `id`: Widget ID

**Body:** (POST ile aynı)

---

### DELETE /api/v1/widgets/{id}
Widget sil.

**Path Parameters:**
- `id`: Widget ID

---

## Assets

> **Güvenlik notu (upload kuralları — tüm multipart endpoint'leri için geçerli):**
> Sunucu dosya adını istemciden ALMAZ — her yükleme için UUID isim üretir (yalnızca
> allowlist'ten geçen uzantı korunur). İzinli uzantılar (`file.upload.allowed-extensions`):
> `jpg, jpeg, png, gif, webp, pdf, txt, csv, doc, docx, xls, xlsx, ppt, pptx, mp3, mp4, wav, webm, zip`.
> Aktif içerik (`svg, html, js, jsp, php, exe…`) reddedilir (`400`, "File type not allowed").
> Response'taki `path` UUID'li gerçek yoldur; orijinal dosya adı saklanmaz.

### GET /api/v1/assets/id/{id}
Asset getir (ID ile).

**Path Parameters:**
- `id`: Asset ID

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "path": "/uploads/images/dosya.jpg",
    "type": "image/jpeg",
    "name": "dosya.jpg",
    "extension": "jpg",
    "subFolder": "images"
  }
}
```

---

### GET /api/v1/assets/{name}
İsme göre asset ara (partial match, case-insensitive).

**Path Parameters:**
- `name`: Aranacak dosya adı (kısmi eşleşme destekler)

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "path": "/uploads/images/dosya.jpg",
      "type": "image/jpeg",
      "name": "dosya.jpg",
      "extension": "jpg",
      "subFolder": "images"
    }
  ]
}
```

---

### GET /api/v1/assets/{name}/paged
İsme göre sayfalı asset ara (partial match, case-insensitive).

**Path Parameters:**
- `name`: Aranacak dosya adı (kısmi eşleşme destekler)

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "path": "/uploads/images/dosya.jpg",
        "type": "image/jpeg",
        "name": "dosya.jpg",
        "extension": "jpg",
        "subFolder": "images"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/assets/{subFolder}/{name}/paged
SubFolder ve isme göre sayfalı asset ara (partial match, case-insensitive).

**Path Parameters:**
- `subFolder`: Alt klasör adı
- `name`: Aranacak dosya adı (kısmi eşleşme destekler)

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "path": "/uploads/images/dosya.jpg",
        "type": "image/jpeg",
        "name": "dosya.jpg",
        "extension": "jpg",
        "subFolder": "images"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/assets/list
Tüm assetleri listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "path": "/uploads/images/dosya.jpg",
      "type": "image/jpeg",
      "name": "dosya.jpg",
      "extension": "jpg",
      "subFolder": "images"
    }
  ]
}
```

---

### GET /api/v1/assets/list/paged
Sayfalı asset listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "path": "/uploads/images/dosya.jpg",
        "type": "image/jpeg",
        "name": "dosya.jpg",
        "extension": "jpg",
        "subFolder": "images"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/assets/list/{subFolder}
Belirli bir subFolder'daki assetleri listele.

**Path Parameters:**
- `subFolder`: Alt klasör adı

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "path": "/uploads/images/dosya.jpg",
      "type": "image/jpeg",
      "name": "dosya.jpg",
      "extension": "jpg",
      "subFolder": "images"
    }
  ]
}
```

---

### GET /api/v1/assets/list/{subFolder}/paged
Belirli bir subFolder'daki assetleri sayfalı olarak listele.

**Path Parameters:**
- `subFolder`: Alt klasör adı

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "path": "/uploads/images/dosya.jpg",
        "type": "image/jpeg",
        "name": "dosya.jpg",
        "extension": "jpg",
        "subFolder": "images"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/assets/sub-folders
Tüm mevcut subFolder listesini döndürür.

**Response:**
```json
{
  "result": true,
  "data": ["images", "documents", "videos"]
}
```

---

### POST /api/v1/assets
Asset yükle.

**Content-Type:** `multipart/form-data`

**Form Fields:**
- `subFolder`: string (opsiyonel, alt klasör)
- `file`: file (zorunlu)

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "path": "/uploads/images/dosya.jpg",
    "type": "image/jpeg",
    "name": "dosya.jpg",
    "extension": "jpg",
    "subFolder": "images"
  }
}
```

---

### POST /api/v1/assets/multi
Birden fazla asset yükle.

**Content-Type:** `multipart/form-data`

**Form Fields:**
- `subFolder`: string (opsiyonel, alt klasör)
- `files`: file[] (zorunlu, birden fazla dosya)

**Örnek curl komutu:**
```bash
curl -X POST "http://localhost:8080/api/v1/assets/multi" \
  -H "Content-Type: multipart/form-data" \
  -F "subFolder=images" \
  -F "files=@dosya1.jpg" \
  -F "files=@dosya2.png" \
  -F "files=@dosya3.pdf"
```

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "path": "/uploads/images/dosya1.jpg",
      "type": "image/jpeg",
      "name": "dosya1.jpg",
      "extension": "jpg",
      "subFolder": "images"
    },
    {
      "id": 2,
      "path": "/uploads/images/dosya2.png",
      "type": "image/png",
      "name": "dosya2.png",
      "extension": "png",
      "subFolder": "images"
    }
  ]
}
```

---

### PUT /api/v1/assets/{id}
Asset güncelle.

**Path Parameters:**
- `id`: Asset ID

**Content-Type:** `multipart/form-data`

**Form Fields:**
- `file`: file (zorunlu)

---

### DELETE /api/v1/assets/{id}
Asset sil.

**Path Parameters:**
- `id`: Asset ID

---

## Forms

### POST /api/v1/forms
Form tanımı oluştur.

**Body:**
```json
{
  "title": "string",
  "version": 1,
  "active": true,
  "schema": {
    "config": {
      "layout": "vertical",
      "submitLabel": "Gönder"
    },
    "fields": [
      {
        "id": "name",
        "type": "text",
        "label": "Ad Soyad",
        "required": true,
        "validation": {
          "min": 2,
          "max": 100,
          "pattern": null
        },
        "condition": null
      },
      {
        "id": "email",
        "type": "text",
        "label": "E-posta",
        "required": true,
        "validation": {
          "min": null,
          "max": null,
          "pattern": "^[\\w.-]+@[\\w.-]+\\.[a-zA-Z]{2,}$"
        },
        "condition": null
      },
      {
        "id": "age",
        "type": "number",
        "label": "Yaş",
        "required": false,
        "validation": {
          "min": 18,
          "max": 120,
          "pattern": null
        },
        "condition": null
      },
      {
        "id": "company",
        "type": "text",
        "label": "Şirket",
        "required": false,
        "validation": null,
        "condition": {
          "field": "age",
          "operator": "GT",
          "value": 18
        }
      }
    ]
  }
}
```

> **Schema Yapısı:**
> - `config`: Form genel ayarları (layout, styling vb.) — serbest key-value
> - `fields`: Alan tanımlarının listesi
>   - `id`: Benzersiz alan tanımlayıcı
>   - `type`: Alan tipi (`text`, `number`, `select` vb.)
>   - `label`: Görüntüleme etiketi
>   - `required`: Zorunlu alan mı
>   - `validation`: Validasyon kuralları (`min`, `max`, `pattern`)
>   - `condition`: Koşullu görünürlük kuralı (`field`, `operator`, `value`)
>     - `operator` değerleri: `EQUALS`, `NOT_EQUALS`, `GT`, `LT`

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "title": "string",
    "version": 1,
    "schema": { ... },
    "active": true,
    "createdAt": "2026-02-14T00:00:00.000+00:00",
    "updatedAt": "2026-02-14T00:00:00.000+00:00"
  }
}
```

---

### PUT /api/v1/forms/{id}
Form tanımı güncelle.

**Path Parameters:**
- `id`: Form Definition ID

**Body:** (POST ile aynı)

---

### GET /api/v1/forms/{id}
Form tanımı getir (ID ile).

**Path Parameters:**
- `id`: Form Definition ID

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "title": "string",
    "version": 1,
    "schema": {
      "config": { ... },
      "fields": [ ... ]
    },
    "active": true,
    "createdAt": "2026-02-14T00:00:00.000+00:00",
    "updatedAt": "2026-02-14T00:00:00.000+00:00"
  }
}
```

---

### GET /api/v1/forms/list
Tüm form tanımlarını listele.

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "title": "string",
      "version": 1,
      "schema": { ... },
      "active": true,
      "createdAt": "2026-02-14T00:00:00.000+00:00",
      "updatedAt": "2026-02-14T00:00:00.000+00:00"
    }
  ]
}
```

---

### GET /api/v1/forms/list/active
Sadece aktif form tanımlarını listele.

**Response:** (list ile aynı format, sadece `active: true` olanlar)

---

### GET /api/v1/forms/list/paged
Sayfalı form tanımı listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "id,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "title": "string",
        "version": 1,
        "schema": { ... },
        "active": true,
        "createdAt": "2026-02-14T00:00:00.000+00:00",
        "updatedAt": "2026-02-14T00:00:00.000+00:00"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### DELETE /api/v1/forms/{id}
Form tanımı sil.

**Path Parameters:**
- `id`: Form Definition ID

---

### POST /api/v1/forms/{formId}/submit
Forma yanıt gönder (submission).

**Path Parameters:**
- `formId`: Form Definition ID

**Body:**
```json
{
  "honeypot": "",
  "payload": {
    "name": "Ahmet Yılmaz",
    "email": "ahmet@example.com",
    "age": 25,
    "company": "Acme Corp"
  }
}
```

> **Not:** `payload` içindeki key'ler form schema'daki field `id`'leri ile eşleşmelidir.
> Sunucu tarafında validasyon, spam koruması (`honeypot` / `_hp` / `_honeypot` dolu ise `400 Bad Request`, dakikada 5'ten fazla gönderimde `429 Too Many Requests`) ve sanitizasyon uygulanır.
> Bildirim açıksa (`notificationEnabled: true`), formda tanımlı `recipientEmail` (`TO`), `ccEmails` (`CC`), `bccEmails` (`BCC`) ve `notificationTemplateKey` (varsayılan `"form-notification"`) kullanılarak e-posta kuyruğa alınır.
> Ayrıca `GET /api/v1/emails/stats` endpoint'i (`emails:read` yetkisi ile) toplam `totalCount`, `sentCount`, `pendingCount`, `failedCount`, `quotaExceededCount` ve `failedLast24hCount` istatistiklerini döner.

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "formDefinitionId": 1,
    "formTitle": "string",
    "payload": {
      "name": "Ahmet Yılmaz",
      "email": "ahmet@example.com",
      "age": 25,
      "company": "Acme Corp"
    },
    "submittedAt": "2026-02-14T00:00:00",
    "createdAt": "2026-02-14T00:00:00.000+00:00"
  }
}
```

---

### GET /api/v1/forms/{formId}/submissions
Belirli bir forma ait tüm yanıtları listele.

> **Permission:** `forms:submissions:read` (panel rolleri — SUPER_ADMIN/ADMIN/EDITOR/VIEWER).
> Yayınlanan anonim public authority'lerde bu permission YOKTUR; `/api/v1/public/{tid}/...`
> üzerinden submissions okunamaz (PII koruması). Form TANIMI görüntüleme `forms:read` ile devam eder.

**Path Parameters:**
- `formId`: Form Definition ID

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "formDefinitionId": 1,
      "formTitle": "string",
      "payload": { ... },
      "submittedAt": "2026-02-14T00:00:00",
      "createdAt": "2026-02-14T00:00:00.000+00:00"
    }
  ]
}
```

---

### GET /api/v1/forms/{formId}/submissions/paged
Belirli bir forma ait yanıtları sayfalı listele.

**Path Parameters:**
- `formId`: Form Definition ID

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "submittedAt,desc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": 1,
        "formDefinitionId": 1,
        "formTitle": "string",
        "payload": { ... },
        "submittedAt": "2026-02-14T00:00:00",
        "createdAt": "2026-02-14T00:00:00.000+00:00"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### GET /api/v1/forms/submissions/{submissionId}
Tekil form yanıtı getir (submission ID ile).

**Path Parameters:**
- `submissionId`: Submission ID

**Response:**
```json
{
  "result": true,
  "data": {
    "id": 1,
    "formDefinitionId": 1,
    "formTitle": "string",
    "payload": { ... },
    "submittedAt": "2026-02-14T00:00:00",
    "createdAt": "2026-02-14T00:00:00.000+00:00"
  }
}
```

---

### GET /api/v1/forms/{formId}/submissions/count
Belirli bir forma ait toplam yanıt sayısını getir.

**Path Parameters:**
- `formId`: Form Definition ID

**Response:**
```json
{
  "result": true,
  "data": 42
}
```

---

### GET /api/v1/forms/{formId}/submissions/export
Belirli bir forma ait yanıtları tarih aralığı filtresi (`from`, `to` — `YYYY-MM-DD`) ile UTF-8 BOM CSV formatında dışa aktarır (`forms:submissions:read`).

**Response:**
```json
{
  "result": true,
  "data": {
    "fileName": "iletisim_submissions.csv",
    "count": 12,
    "csvContent": "\uFEFFID,Gönderim Tarihi,Ad Soyad\r\n1,25.04.2026 14:30:00,Ahmet Yılmaz\r\n"
  }
}
```

---

### DELETE /api/v1/forms/{formId}/submissions/cleanup
Belirli bir formda `retentionDays` (varsayılan `365`) günden eski yanıtları KVKK/GDPR kapsamında temizler (`forms:delete`). Ayrıca her gece `FormSubmissionRetentionScheduler` (`app.forms.retention-days`, varsayılan `365`) tüm tenant'larda otomatik temizlik çalıştırır.

---

### Bildirim Cihaz Kaydı & WebRTC ICE Sunucuları (`/api/v1/notifications`)
- `POST /api/v1/notifications/devices`: Mobil push / VoIP cihaz token kaydı (`token`, `platform` (`ANDROID|IOS|WEB`), `voipToken`, `deviceName`).
- `GET /api/v1/notifications/devices`: Aktif kullanıcının kayıtlı cihazlarını listeler.
- `DELETE /api/v1/notifications/devices?token=...`: Cihaz token kaydını siler.
- `GET /api/v1/notifications/ice-servers`: STUN + (varsa `TURN_URL`, `TURN_USERNAME`, `TURN_CREDENTIAL`) WebRTC ICE sunucu listesini döner.

---

## CMS Contents

Esnek, sektörden bağımsız içerik yapıları için JSONB tabanlı Headless CMS endpointleri.
`metadata` alanı `Map<String, Object>` yapısında olup, her içerik tipi için farklı veri yapıları saklayabilir.

> **Not:** `id` alanı UUID formatındadır (örn: `"550e8400-e29b-41d4-a716-446655440000"`).

### GET /api/v1/contents/section/{sectionKey}
Belirli bir section'a ait aktif içerikleri getir (sortOrder'a göre sıralı).

**Path Parameters:**
- `sectionKey`: Section anahtarı (örn: "homepage_hero", "resume_experience", "services_grid")

**Response:**
{
  "result": true,
  "data": [
    {
      "id": "550e8400-e29b-41d4-a716-446655440000",
      "basicInfo": {
        "id": "660e8400-f39b-41d4-a716-446655441111",
        "sectionKey": "services_grid",
        "title": "Dental Implants",
        "description": "Professional dental implant services",
        "isActive": true,
        "sortOrder": 1,
        "createdAt": "2026-02-17T00:00:00.000+00:00",
        "updatedAt": "2026-02-17T00:00:00.000+00:00"
      },
      "contentType": "treatment_card",
      "metadata": {
        "icon": "Syringe",
        "desc": "Permanent solution for missing teeth"
      },
      "createdAt": "2026-02-17T00:00:00.000+00:00",
      "updatedAt": "2026-02-17T00:00:00.000+00:00"
    }
  ]
}
```

---

### GET /api/v1/contents/{id}
Tekil içerik getir (UUID ile).

**Path Parameters:**
- `id`: İçerik UUID'si

**Response:**
{
  "result": true,
  "data": {
    "id": "550e8400-e29b-41d4-a716-446655440000",
    "basicInfo": {
      "id": "660e8400-f39b-41d4-a716-446655441111",
      "sectionKey": "resume_experience",
      "title": "Senior Developer",
      "description": "Full-stack development role",
      "isActive": true,
      "sortOrder": 1,
      "createdAt": "2026-02-17T00:00:00.000+00:00",
      "updatedAt": "2026-02-17T00:00:00.000+00:00"
    },
    "contentType": "experience_item",
    "metadata": {
      "company": "Acme Corp",
      "period": "2022-2025",
      "technologies": ["Java", "Spring Boot", "PostgreSQL"],
      "achievements": ["Led team of 5", "Improved performance by 40%"]
    },
    "createdAt": "2026-02-17T00:00:00.000+00:00",
    "updatedAt": "2026-02-17T00:00:00.000+00:00"
  }
}
```

---

### GET /api/v1/contents/list
Tüm içerikleri listele.

**Response:**
{
  "result": true,
  "data": [
    {
      "id": "550e8400-e29b-41d4-a716-446655440000",
      "basicInfo": {
        "id": "660e8400-f39b-41d4-a716-446655441111",
        "sectionKey": "string",
        "title": "string",
        "description": "string",
        "isActive": true,
        "sortOrder": 1,
        "createdAt": "2026-02-17T00:00:00.000+00:00",
        "updatedAt": "2026-02-17T00:00:00.000+00:00"
      },
      "contentType": "string",
      "metadata": { ... },
      "createdAt": "2026-02-17T00:00:00.000+00:00",
      "updatedAt": "2026-02-17T00:00:00.000+00:00"
    }
  ]
}
```

---

### GET /api/v1/contents/list/paged
Sayfalı içerik listesi.

**Query Parameters:**
- `page`: Sayfa numarası (default: 0)
- `size`: Sayfa başına kayıt sayısı (default: 10)
- `sort`: Sıralama alanı ve yönü (default: "sortOrder,asc")

**Response:**
```json
{
  "result": true,
  "data": {
    "content": [
      {
        "id": "550e8400-e29b-41d4-a716-446655440000",
        "basicInfo": {
          "id": "660e8400-f39b-41d4-a716-446655441111",
          "sectionKey": "string",
          "title": "string",
          "description": "string",
          "isActive": true,
          "sortOrder": 1,
          "createdAt": "2026-02-17T00:00:00.000+00:00",
          "updatedAt": "2026-02-17T00:00:00.000+00:00"
        },
        "contentType": "string",
        "metadata": { ... },
        "createdAt": "2026-02-17T00:00:00.000+00:00",
        "updatedAt": "2026-02-17T00:00:00.000+00:00"
      }
    ],
    "page": 0,
    "size": 10,
    "totalElements": 100,
    "totalPages": 10,
    "first": true,
    "last": false
  }
}
```

---

### POST /api/v1/contents
İçerik oluştur.

**Body:**
{
  "basicInfoId": "660e8400-f39b-41d4-a716-446655441111", // opsiyonel, mevcut gruba eklemek için (biri zorunlu)
  "basicInfo": {                                        // opsiyonel, yeni grup yaratmak için (biri zorunlu)
    "sectionKey": "string",
    "title": "string",
    "description": "string",
    "isActive": true,
    "sortOrder": 1
  },
  "contentType": "string",     // zorunlu
  "metadata": {                // opsiyonel, serbest key-value
    "icon": "Syringe",
    "desc": "Permanent solution for missing teeth"
  }
}
```

> **metadata Örnekleri:**
>
> Diş Hekimi Hizmet Kartı:
> ```json
> { "icon": "Syringe", "desc": "Permanent solution for missing teeth" }
> ```
>
> Yazılımcı Deneyim Kartı:
> ```json
> {
>   "company": "Acme Corp",
>   "period": "2022-2025",
>   "technologies": ["Java", "Spring Boot"],
>   "achievements": ["Led team of 5"]
> }
> ```
>
> Testimonial:
> ```json
> { "name": "Ahmet Y.", "rating": 5, "comment": "Harika hizmet!" }
> ```

**Response:**
```json
{
  "result": true,
  "data": {
    "id": "550e8400-e29b-41d4-a716-446655440000",
    "basicInfo": { ... },
    "contentType": "string",
    "metadata": { ... },
    "createdAt": "2026-02-17T00:00:00.000+00:00",
    "updatedAt": "2026-02-17T00:00:00.000+00:00"
  }
}
```

---

### PUT /api/v1/contents/{id}
İçerik güncelle.

**Path Parameters:**
- `id`: İçerik UUID'si

**Body:** (POST ile aynı)

---

### DELETE /api/v1/contents/{id}
İçerik sil.

**Path Parameters:**
- `id`: İçerik UUID'si

---

## Roles & Permissions (Rol Yönetimi)

### GET /api/v1/roles
Tüm rolleri listele.

**Permission:** `roles:read`

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "SUPER_ADMIN",
      "description": "Tam yetki - tüm servislere erişim",
      "permissions": [
        {
          "id": 1,
          "name": "posts:create",
          "description": "POSTS CREATE",
          "module": "POSTS"
        }
      ]
    }
  ]
}
```

---

### GET /api/v1/roles/{id}
Rol detayı getir.

**Permission:** `roles:read`

**Path Parameters:**
- `id`: Rol ID

---

### POST /api/v1/roles
Yeni rol oluştur.

**Permission:** `roles:create`

**Body:**
```json
{
  "name": "CUSTOM_ROLE",
  "description": "Özel rol açıklaması"
}
```

---

### PUT /api/v1/roles/{id}
Rol güncelle.

**Permission:** `roles:update`

**Path Parameters:**
- `id`: Rol ID

**Body:**
```json
{
  "name": "UPDATED_ROLE",
  "description": "Güncellenmiş açıklama"
}
```

---

### DELETE /api/v1/roles/{id}
Rol sil.

**Permission:** `roles:delete`

**Path Parameters:**
- `id`: Rol ID

---

### PUT /api/v1/roles/{roleId}/permissions
Role izin ata. Mevcut izinler gönderilen liste ile değiştirilir.

**Permission:** `roles:update`

**Path Parameters:**
- `roleId`: Rol ID

**Body:**
```json
[1, 2, 3, 5, 8]
```
> Permission ID'lerinin listesi

---

### PUT /api/v1/roles/users/{userId}/roles
Kullanıcıya rol ata. Mevcut roller gönderilen liste ile değiştirilir.

**Permission:** `users:manage`

**Path Parameters:**
- `userId`: Kullanıcı ID

**Body:**
```json
{
  "roleIds": [1, 2]
}
```

---

### GET /api/v1/roles/permissions
Tüm izinleri listele.

**Permission:** `roles:read`

**Response:**
```json
{
  "result": true,
  "data": [
    {
      "id": 1,
      "name": "posts:create",
      "description": "POSTS CREATE",
      "module": "POSTS"
    },
    {
      "id": 2,
      "name": "posts:read",
      "description": "POSTS READ",
      "module": "POSTS"
    }
  ]
}
```

---

### GET /api/v1/roles/permissions/module/{module}
Modüle göre izinleri listele.

**Permission:** `roles:read`

**Path Parameters:**
- `module`: Modül adı (ör: `POSTS`, `PAGES`, `BANNERS`)

**Response:** (permissions listesi ile aynı format)

---

## AI Content Generation (Google Gemini)

Backend üzerinden Google Gemini Interactions API (`gemini-3.8-flash`) ile içerik üretimi. API anahtarı (`GEMINI_API_KEY`) yalnızca backend'de tutulur; admin panel ve mobil uygulama bu endpoint'leri çağırır.

### POST /api/v1/ai/slug
Başlıktan SEO dostu URL slug üretir.

**Permission:** `pages:create`, `pages:update`, `posts:create` veya `posts:update`

**Body:**
```json
{
  "title": "Spring Boot 3 ile Multi-Tenant Mimari"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "slug": "spring-boot-3-ile-multi-tenant-mimari"
  }
}
```

---

### POST /api/v1/ai/seo
Başlıktan Türkçe SEO başlığı, meta açıklaması ve anahtar kelimeler üretir.

**Permission:** `pages:create`, `pages:update`, `posts:create` veya `posts:update`

**Body:**
```json
{
  "title": "Spring Boot 3 ile Multi-Tenant Mimari"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "seoTitle": "Spring Boot 3 ile Multi-Tenant Mimari Rehberi",
    "seoDescription": "Spring Boot 3 üzerinde database-per-tenant mimarisini adım adım öğrenin.",
    "seoKeywords": "spring boot, multi-tenant, postgresql, java, mimari"
  }
}
```

---

### POST /api/v1/ai/description
Sayfa, bileşen (component) veya widget adı için 1-2 cümlelik Türkçe açıklama üretir.

**Permission:** `pages:create|update`, `components:create|update` veya `widgets:create|update`

**Body:**
```json
{
  "name": "Hero Banner Bileşeni",
  "context": "component"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "description": "Ana sayfada öne çıkan kampanya ve duyuruları sergileyen üst alan bileşenidir."
  }
}
```

---

### POST /api/v1/ai/alt-text
Banner başlığından SEO dostu görsel alt metni (max 10 kelime) üretir.

**Permission:** `banners:create` veya `banners:update`

**Body:**
```json
{
  "title": "Yaz İndirimi Kampanyası"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "altText": "Yaz indirimi kampanyası fırsatlarını gösteren tanıtım görseli"
  }
}
```

---

### POST /api/v1/ai/blog-info
Blog yazısının başlığı ve HTML/metin içeriğinden özet açıklama, kategori, okuma süresi ve kapak görseli prompt'u üretir.

**Permission:** `posts:create` veya `posts:update`

**Body:**
```json
{
  "title": "Spring Boot 3 ile Multi-Tenant Mimari",
  "content": "<p>Bu yazıda multi-tenant mimariyi inceliyoruz...</p>"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "description": "Tek bir uygulama ile birden fazla müşteriyi izole veritabanlarında nasıl yönetirsiniz?",
    "category": "Backend Mimari",
    "readingTime": "5 dk okuma",
    "imagePrompt": "modern cloud database architecture diagram glowing nodes professional blog cover"
  }
}
```

---

### POST /api/v1/ai/article
Konu ve anahtar kelimelerden tek aşamalı birleşik strateji + içerik üretimi ve deterministik Jsoup HTML sanitizasyonu ile görsel destekli tam HTML makale üretir.

**Permission:** `posts:create` veya `posts:update`

**Body:**
```json
{
  "topic": "Spring Boot ile Multi-Tenant Mimari",
  "keywords": "PostgreSQL, Hibernate, RoutingDataSource"
}
```

**Response:**
```json
{
  "result": true,
  "data": {
    "html": "<h1>Spring Boot ile Multi-Tenant Mimari</h1><p>...</p>"
  }
}
```

---

### GET /api/v1/ai/logs
AI kullanım loglarını (istek, tam prompt, yanıt, ayrıştırılmış çıktı, input/output/thought/cached/toplam token, süre ve durum) sayfalı ve filtreli olarak listeler.

> **Güvenlik notu (S8):** Log/istatistik/kota endpoint'leri (`/logs`, `/logs/{id}`, `/stats`,
> `/quota`) yalnız **ADMIN ve SUPER_ADMIN** rollerine açıktır (`hasAnyRole('ADMIN','SUPER_ADMIN')`).
> Prompt/yanıt metinleri hassas olduğundan VIEWER/EDITOR/TENANT rolleri `403` alır.

**Query Params:**
- `action` (opsiyonel): `slug`, `seo`, `description`, `alt-text`, `blog-info`, `article`, RAG için `rag-embed-query`, `rag-embed-post`, `rag-answer` (ve geçmiş kayıtlar için `article:outline`, `article:draft`, `article:sanitize`)
- `status` (opsiyonel): `SUCCESS` | `ERROR`
- `username` (opsiyonel): kullanıcı adı filtresi
- `q` (opsiyonel): girdi, yanıt, endpoint veya `requestId` içinde arama
- `page`, `size`, `sort` (varsayılan `size=20&sort=id,desc`)

### GET /api/v1/ai/logs/{id}
Tekil AI kullanım log kaydının tüm detaylarını döner.

### GET /api/v1/ai/stats
AI kullanım özet istatistiklerini (`totalCalls`, `successCalls`, `errorCalls`, `totalInputTokens`, `totalOutputTokens`, `totalThoughtTokens`, `totalCachedTokens`, `totalTokens`, `avgDurationMs`) ve `byAction` kırılımını döner.

### GET /api/v1/ai/quota (veya `/api/v1/ai/tenant/{tenantId}/quota`)
Tenant bazlı aylık AI token kotası, günlük istek kotası, kullanım yüzdeleri, aylık token kırılımı ve tahmini USD maliyetini (`gemini-3.8-flash` tarifesi: input `$0.75 / 1M`, output + thought `$3.75 / 1M`) döner.

**Permission:** `hasAnyRole('ADMIN','SUPER_ADMIN')` (S8 — daha önce tüm authenticated kullanıcılara açıktı)

**Response:**
```json
{
  "result": true,
  "data": {
    "tenantId": "tenant1",
    "monthlyTokenLimit": 1000000,
    "monthlyTokensUsed": 124500,
    "monthlyTokensRemaining": 875500,
    "monthlyTokenUsedPercent": 12.5,
    "dailyRequestLimit": 250,
    "dailyRequestsUsed": 18,
    "dailyRequestsRemaining": 232,
    "dailyRequestUsedPercent": 7.2,
    "dailyTokensUsed": 9400,
    "monthlyInputTokens": 42000,
    "monthlyOutputTokens": 18500,
    "monthlyThoughtTokens": 64000,
    "monthlyCachedTokens": 3200,
    "monthlyEstimatedCostUsd": 0.3409,
    "totalEstimatedCostUsd": 1.125
  }
}
```

### PUT /api/v1/ai/quota/limit (veya `/api/v1/ai/tenant/{tenantId}/quota/limit`)
Tenant'ın aylık AI token limitini ve günlük istek limitini günceller. Limit aşıldığında AI üretim çağrıları (`slug`, `seo`, `description`, `alt-text`, `blog-info`, `article`, `rag/ask` ve RAG indeksleme) `422 Unprocessable Entity` (`MONTHLY_TOKEN_QUOTA_EXCEEDED` veya `DAILY_REQUEST_QUOTA_EXCEEDED`) döner.

**Permission:** `ROLE_SUPER_ADMIN`

**Body:**
```json
{
  "monthlyTokenLimit": 1000000,
  "dailyRequestLimit": 250
}
```

---

## RAG — İçeriğe Sor (pgvector)

Admin panelinde soru sorulur; backend tenant'ın **yazılarında (Post)** anlamsal arama yapar, yalnız
bulunan parçalara dayanarak Gemini ile cevap üretir ve **kaynak yazıları** döner. Tüm çağrılar mevcut
AI kotası (`/ai/quota`) ve AI loglarına (`/ai/logs`, `action`: `rag-embed-query`, `rag-embed-post`,
`rag-answer`) dahildir. Tenant JWT `tenantId` claim'inden gelir; her tenant yalnız kendi yazılarında arar.
Operasyon/rollout: [`RAG_PGVECTOR.md`](./RAG_PGVECTOR.md).

| Endpoint | Yetki |
|---|---|
| `POST /api/v1/ai/rag/ask` | `posts:create` veya `posts:update` (EDITOR, ADMIN, SUPER_ADMIN — diğer AI uçlarıyla aynı model) |
| `POST /api/v1/ai/rag/reindex` | `hasAnyRole('ADMIN','SUPER_ADMIN')` |
| `GET /api/v1/ai/rag/status` | `hasAnyRole('ADMIN','SUPER_ADMIN')` |

Yeni permission anahtarı **yok**. VIEWER / TENANT → `403 ACCESS_DENIED`.

### POST /api/v1/ai/rag/ask
**Body:**
```json
{ "question": "Multi-tenant mimaride veritabanı nasıl seçiliyor?" }
```
`question`: zorunlu, 3–1000 karakter (aksi halde `400 VALIDATION_ERROR`).

**Response (cevap bulundu):**
```json
{
  "result": true,
  "data": {
    "requestId": "5b0c7d2e-1f7a-4a8e-9a51-6c2f1f0d9b11",
    "answer": "Her istekte JWT'deki tenantId okunur ve TenantContext'e yazılır; yönlendirici DataSource bu değere göre ilgili tenant veritabanını seçer [12].",
    "answered": true,
    "sources": [
      { "postId": 12, "title": "Spring Boot ile Multi-Tenant Mimari", "slug": "spring-boot-multi-tenant", "score": 0.8123, "cited": true },
      { "postId": 7,  "title": "PostgreSQL İpuçları", "slug": "postgresql-ipuclari", "score": 0.6011, "cited": false }
    ]
  }
}
```

**Response (bilgi yok):** İlgili kaynak benzerlik eşiğinin altındaysa LLM çağrılmaz ve `sources` boş döner;
LLM geçerli bir kaynağa atıf yapamazsa `sources` dolu ama hepsi `cited:false` olabilir.

> İndeks bu embedding modeli için **boşsa** (yazı var ama hiç parça yok — ilk kurulum veya model
> değişikliği) `ask` "bilgi yok" DEMEZ; `422 RAG_INDEX_UNAVAILABLE` döner ("yeniden indeksleme gerekiyor").
```json
{
  "result": true,
  "data": {
    "requestId": "…",
    "answer": "Bu soruya yazılarda yanıt bulamadım.",
    "answered": false,
    "sources": []
  }
}
```

Alanlar:
- `answer`: **Düz metin** — sunucu HTML etiketlerini siler ve en fazla 2000 karaktere keser (kesilirse
  sonda `…`). Panelde **metin olarak render edin** (`{answer}` / `textContent`; `dangerouslySetInnerHTML`
  veya markdown→HTML KULLANMAYIN); satır sonları korunur (`white-space: pre-line`). İçinde `[postId]`
  atıf işaretleri olabilir: yalnız `sources` içindeki `postId`'lere denk gelenler atıftır; diğer
  köşeli parantezli sayılar (ör. "[2024]") olduğu gibi bırakılır, link yapılmamalıdır.
- `answered`: `false` ise `answer` sabit "bilgi yok" metnidir. `true` için hem en az bir geçerli atıf
  olmalı hem de cevap "bilgi yok" metni olmamalı.
- `sources[]`: Eşik üstü getirilen yazılar, `score`'a göre azalan. `score` = kosinüs benzerliği (0–1).
  `cited: true` → cevapta bu yazıya atıf yapıldı. Link: tenant sitesinde `slug` ile, panelde `postId` ile.
- `requestId`: `/api/v1/ai/logs?q=<requestId>` ile bu sorunun embedding + cevap kayıtları bulunur.

### POST /api/v1/ai/rag/reindex?force=false
Tüm yazıları **asenkron** yeniden indeksler ve hemen `202 Accepted` döner (gövde: güncel durum, `pendingTasks ≥ 1`).
`force=false` (varsayılan): içeriği değişmeyen yazılar atlanır (Gemini çağrısı yapılmaz). `force=true`: hepsi
yeniden embed edilir (embedding modeli değiştiğinde gerekli). Yazı oluşturma/güncellemede indeksleme zaten
otomatik çalışır; bu uç ilk kurulum ve onarım içindir. Yazı silinince parçaları otomatik silinir.

**Kota davranışı:** İndekslenen (gerçekten Gemini'ye giden) **her yazı 1 günlük AI isteği** sayılır ve
aylık token kotasına eklenir; değişmeden atlanan yazılar kota harcamaz. Günlük istek veya aylık token
kotası dolarsa yeniden indeksleme o yazıda **durur**, sebep `status.lastError`'da görünür (ör. "Günlük AI
istek kotası doldu …"). Kalan yazılar için ertesi gün tekrar `reindex` çağrılır (indekslenmiş olanlar
atlanır) veya SUPER_ADMIN `PUT /api/v1/ai/quota/limit` ile limiti artırır. Otomatik indeksleme (yazı
kaydı) aynı kurala tabidir.

**Response:** `RootEntityResponse<DtoAiRagStatus>` (aşağıdaki gibi), HTTP `202`.

### GET /api/v1/ai/rag/status
```json
{
  "result": true,
  "data": {
    "ready": true,
    "totalPosts": 42,
    "indexedPosts": 40,
    "chunkCount": 315,
    "lastIndexedAt": "2026-12-09T13:45:12.000+00:00",
    "embeddingModel": "gemini-embedding-2",
    "dimensions": 768,
    "pendingTasks": 0,
    "lastError": null,
    "lastErrorAt": null
  }
}
```
- `ready: false` → bu tenant DB'sinde pgvector migration'ı uygulanmamış; sayılar `0`, `ask`/`reindex` `422 RAG_INDEX_UNAVAILABLE` döner.
- `indexedPosts < totalPosts` olabilir: içeriği boş yazılar indekslenmez; otomatik indeksleme hata aldıysa `lastError` dolu olur.
- `pendingTasks > 0` → indeksleme sürüyor (panel periyodik yoklayabilir).
- `lastError`: Son indeksleme hatası (ör. kota doldu); başarılı bir tam yeniden indekslemede temizlenir. Bellekte tutulur (pod yeniden başlayınca sıfırlanır).

### Hata kodları (RAG)
| HTTP | errorCode | Ne zaman |
|---|---|---|
| 400 | `VALIDATION_ERROR` / `BAD_REQUEST` | `question` boş, <3 veya >1000 karakter |
| 403 | `ACCESS_DENIED` | Yetki yok |
| 409 | `CONFLICT` | `reindex`: bu tenant için yeniden indeksleme zaten sürüyor |
| 422 | `RAG_INDEX_UNAVAILABLE` | pgvector / `post_embeddings` migration'ı bu tenant'ta yok; veya (`ask`) yazı var ama indeks bu embedding modeli için boş → yöneticiye "yeniden indeksle" yönlendirmesi |
| 422 | `AI_GENERATION_FAILED` | Gemini hatası, API anahtarı yok/geçersiz, kota doldu (mesaj Türkçe ve gösterilebilir; ayrıntı `/ai/logs`'ta `errorCode` olarak: `MONTHLY_TOKEN_QUOTA_EXCEEDED`, `DAILY_REQUEST_QUOTA_EXCEEDED`, `PARSE_ERROR`, `EMBEDDING_SHAPE_MISMATCH` …) |
| 429 | `TOO_MANY_REQUESTS` | `reindex`: indeksleme kuyruğu dolu |

---

## WebSocket & WebRTC Signaling

### Uçlar (Endpoints)

| Uç | Protokol | Kim kullanır |
|---|---|---|
| `/ws` | STOMP over **SockJS** (fallback'li) | Tarayıcılar (admin paneli) ve mobil uygulama |
| `/ws-native` | STOMP over **raw WebSocket** | SockJS protokolü implemente etmeyen istemciler (örn. `elly-mac-agent`) |

İkisi de aynı broker'a (`/topic`, `/user`), aynı `/app` prefix'ine ve **aynı auth kurallarına** bağlanır.

### Kimlik doğrulama (her iki uç)

STOMP **CONNECT** frame'inde native header: `Authorization: Bearer <JWT>`.

- JWT `loginSource` claim'i `admin | tenant | website` olmalı; `tenantId` claim'i **zorunlu** (`TENANT_REQUIRED`).
- Aktif oturum kuralları: `tokenVersion` doğrulanır, deaktive kullanıcı reddedilir.
- WS HTTP el sıkışması kimliksizdir (cookie kullanılmaz); yetkilendirme tamamen CONNECT'te.

### Güvenlik kuralları (whitelist)

- **SEND** yalnız `/app/**` hedeflerine izin verir; başka hedef `MessageDeliveryException`.
- **SUBSCRIBE** whitelist: `/user/queue/**`, `/topic/presence`, `/topic/groups/new|deleted` (admin), `/topic/tenant/{kendi tenant'ı}/user/{kendi userId'si}/(groups/joined|groups/removed|membership|rtc|device)`, `/topic/rtc-client/{ref}/rtc` (Redis claim), `/topic/tenant/{tid}/group/{uuid}...`.
- **KAPALI:** eski tenant'sız `/topic/user/{userId}/…` biçimine artık **hiçbir şey yayımlanmıyor**. Abonelik, eski sürümdeki panel istemcilerinin bağlantısı kopmasın diye (`loginSource=admin` + yalnız kendi userId'si) reddedilmeden kabul edilir; oradan hiçbir şey gelmez. Tenant-site oturumlarına ve başka kullanıcının konusuna reddedilir.

### Kullanıcıya özel konular (tenant'lı)

Kullanıcı **numaraları her tenant veritabanında ayrı** sayılır: aynı numara başka tenant'ta başka kullanıcıdır. Bu yüzden kullanıcıya özel her konu tenant'lıdır:

| Kapatılan eski biçim | Kullanılacak biçim | İçerik |
|---|---|---|
| `/topic/user/{userId}/rtc` | `/topic/tenant/{tenantId}/user/{userId}/rtc` | `DtoCallSignal` |
| — | `/topic/tenant/{tenantId}/user/{userId}/device` | `DtoDeviceEnvelope` |
| `/topic/user/{userId}/membership` | `/topic/tenant/{tenantId}/user/{userId}/membership` | `DtoChatMembershipEvent` |
| `/topic/user/{userId}/groups/joined` | `/topic/tenant/{tenantId}/user/{userId}/groups/joined` | `DtoChatGroup` |
| `/topic/user/{userId}/groups/removed` | `/topic/tenant/{tenantId}/user/{userId}/groups/removed` | `DtoChatMembershipEvent` |

`tenantId` = CONNECT'teki token'ın `tenantId` claim'i. Abonelik yalnız **kendi tenant'ı + kendi userId'si** için kabul edilir; başka tenant'taki aynı numaralı kullanıcı abone olamaz. Sunucu üretimi: `ChatTopics.userRtcTopic(tenantId, userId)` vb.

`/user/queue/**` (bildirimler, okunmamış sayısı, üyelik olayları, `rtc`) istemci tarafında değişmedi: abonelik aynı, teslimat sunucuda tenant'lı anahtarla yapılır (aynı adlı başka tenant kullanıcısına düşmez).

> [!IMPORTANT]
> **Bugün `/user/queue/**` üzerinden hiçbir yayın teslim edilmiyor.** Basit aracın önekleri `/topic` ve `/user` olarak
> tanımlı; kullanıcı hedefli çözümleme sonucu `/queue/<ad>-user<oturumKimliği>` diye bir hedef üretiyor ve bu hiçbir
> öneke uymadığından yayın aracı tarafından atılıyor (2026-11-24'te canlıda doğrulandı: okunmamış sayısı itmesi
> 200 dönüyor, kare gelmiyor). Bu yüzden anlık bildirim itmesi bugün çalışmıyor; istemciler yoklamayla yetiniyor.
> Tenant'lı anahtar düzeltmesi bu yol açıldığında doğru çalışması için yapıldı. Kuyruğu açmak
> (`enableSimpleBroker("/topic", "/queue")`) ayrı bir değişikliktir: admin paneli üyelik ve çağrı sinyallerini hem
> konudan hem kuyruktan dinlediği için her sinyal iki kez gelir — önce istemcide tekillik sağlanmalı.

### RTC çağrı sinyalleşmesi (STOMP SEND → `/app/...`)

| Hedef | Body | Not |
|---|---|---|
| `/app/rtc/call` | `DtoCallStart { "calleeUserId": Long, "groupId"?: String, "callMode"?: "VIDEO"\|"AUDIO_ONLY"\|"SCREEN" }` | Yalnız `loginSource=admin` oturumu. Çalan taraftan RINGING, karşıdan INCOMING_CALL (`callMode` dahil). |
| `/app/device/relay` | `DtoDeviceRelayRequest { "targetUserId": Long, "action": String, "requestId"?: String, "payload"?: Map }` | Yalnız `loginSource=admin` oturumu. Gönderen kimliği oturumdan damgalanarak `/topic/tenant/{tenantId}/user/{targetUserId}/device` konusuna iletilir. |
| `/app/rtc/{callId}/answer` | — | Kabul. **ANSWERED sonrası SDP offer'ı çağıran üretir.** |
| `/app/rtc/{callId}/reject` | — | Red. |
| `/app/rtc/{callId}/cancel` | — | Çalan taraf, RINGING'deyken. |
| `/app/rtc/{callId}/hangup` | — | Taraflardan herhangi biri. |
| `/app/rtc/{callId}/sdp` | `DtoCallSdp { "sdpType": "offer"\|"answer", "sdp": String }` | Katılımcılara oldugu gibi aktarılır. |
| `/app/rtc/{callId}/ice` | `DtoCallIce { "candidate", "sdpMid", "sdpMLineIndex" }` | Katılımcılara oldugu gibi aktarılır. |

"Katılımcı" denetimi **tenant dahil** yapılır (`/app/rtc/{callId}/*`): çağrının tenant'ı, isteği yapan oturumun tenant'ı ile aynı olmalı; başka tenant'taki aynı numaralı kullanıcı çağrıyı cevaplayamaz/bitiremez, SDP/ICE'ı aktarılamaz.

`callId` UUID'dir. Sinyaller **`/topic/tenant/{tenantId}/user/{userId}/rtc`** üzerinden iletilir (yedek olarak `/user/queue/rtc`'ye de yazılır — bkz. yukarıdaki uyarı: bu yol bugün teslim etmiyor) `DtoCallSignal { type, callId, peerUserId, peerDisplayName, ringAll, sdpType, sdp, candidate, sdpMid, sdpMLineIndex, reason }` zarfıyla. `type` değerleri: `INCOMING_CALL, RINGING, ANSWERED, CALL_TAKEN, REJECTED, CANCELLED, HANGUP, TIMEOUT, UNAVAILABLE, BUSY, ERROR, SDP, ICE`.

### Cihaz Bildirim Ucu (Mac Ajan Ortam Sesi Nöbeti)

`POST /api/v1/notifications/device-alert` (authenticated) → Body: `{ "targetUserIds": [Long] (1..5), "title": String, "message": String, "peakDb"?: Double }`. Gönderen başına 15 sn hız sınırı uygular; yetkili alıcılara `NotificationType.SYSTEM` bildirimi ve (varsa) webhook push gönderir (`link: "/mac-camera"`, `metadata.event: "SOUND_ALERT"`).

### ICE sunucuları

`GET /api/v1/notifications/ice-servers` (authenticated) → `[{ "urls": [...], "username"?, "credential"? }]`. STUN her zaman; TURN yalnız `TURN_URL` / `TURN_USERNAME` / `TURN_CREDENTIAL` env'leri tanımlıysa.

### Mac ajan akışı (referans — `elly-mac-agent`)

1. `POST /api/v1/auth/login` (`loginType: "admin"`, `tenantId`) → token (30 dk) + refreshToken (7 gün).
2. Raw WS `/ws-native` (SockJS'teki gibi `/websocket` eki YOK) → STOMP CONNECT (`Authorization: Bearer`) → SUBSCRIBE `/topic/tenant/{tenantId}/user/{agentUserId}/rtc`.
3. `INCOMING_CALL` → `peerUserId` sahip değilse `reject`, ise otomatik `answer`.
4. `SDP (offer)` → `setRemoteDescription` → `createAnswer` → SEND `/app/rtc/{callId}/sdp` → `ICE` alışverişi → yayın.
5. `HANGUP | CANCELLED | TIMEOUT` → kamera kapanır. Tüm oturumlar tenant DB'sindeki `call_logs` tablosuna yazılır.

---

## Response Format

Tüm API'ler şu formatta döner:

**Başarılı:**
```json
{
  "result": true,
  "data": { ... }
}
```

**Hata — 401 Unauthorized (Token yok/geçersiz):**
```json
{
  "result": false,
  "status": 401,
  "error": "Unauthorized",
  "errorCode": "AUTHENTICATION_REQUIRED",
  "message": "Authentication required"
}
```

**Hata — 403 Forbidden (Yetki yok):**
```json
{
  "result": false,
  "status": 403,
  "error": "Forbidden",
  "errorCode": "ACCESS_DENIED",
  "message": "You do not have permission to access this resource"
}
```

**Hata — 404 Not Found:**
```json
{
  "result": false,
  "status": 404,
  "error": "Not Found",
  "errorCode": "RESOURCE_NOT_FOUND",
  "message": "Resource not found"
}
```
