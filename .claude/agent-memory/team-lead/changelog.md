# Elly CMS — Proje Değişiklik Günlüğü (Changelog)

Bu dosya projedeki orta ve büyük ölçekli geliştirmelerin kaydını tutar.
Her ajan (Claude, Antigravity) bu dosyayı okuyarak projenin geçmişini anlayabilir.

## [2026-12-30] Mac Uzaktan Kumanda STOMP Rölesi, Ekran Paylaşım Modu & Ses Nöbet Bildirimi
**Tip:** ✨ Özellik | **Boyut:** Orta

### Özet
- `WebSocketConfig`: ekran görüntüsü / kumanda yükleri için `messageSizeLimit=512KB`, `sendBufferSizeLimit=1MB`, `sendTimeLimit=20s`.
- `ChatTopics.userDeviceTopic` + `ChatWebSocketSecurityConfig`: `/topic/tenant/{tenantId}/user/{userId}/device` tenant-izole abonelik deseni.
- `DeviceControlController`: `/app/device/relay` (yalnız `loginSource=admin`, gönderen kimliği WS oturumundan zorla damgalanır) + `DtoDeviceRelayRequest` / `DtoDeviceEnvelope`.
- `DtoCallStart.callMode` / `DtoCallSignal.callMode` (`VIDEO | AUDIO_ONLY | SCREEN`, geçersiz değerler `null`).
- `NotificationController`: `POST /api/v1/notifications/device-alert` (15 sn hız sınırı, `DtoDeviceAlertRequest`).
- Testler: `DeviceControlControllerTest` + `CallSessionTenantIsolationTest.callModeScreenForwardedAndInvalidModeNormalizedToNull`.

---

## [2026-12-20] Tenant 3 (`elly_tenant3` — TarifeKıyas) Eklendi
**Tip:** ✨ Altyapı / Multi-Tenancy | **Boyut:** Orta

### Özet
- TarifeKıyas (`https://tarifekiyas.vercel.app`) için `tenant1` ve `tenant2`'den tamamen izole `tenant3` (`elly_tenant3`) veritabanı tanımlandı.
- `application.properties`: `app.tenants.datasources.tenant3.*` (`TENANT3_DB_*`, `TENANT3_FRONTEND_URL`).
- `SecurityConfig.java`: `ALL_DOMAINS` ve `WRITE_DOMAINS` listelerine `https://tarifekiyas.vercel.app` eklendi.
- `k8s/`: `1-configmap.yaml`, `1-secret.template.yaml`, `2c-postgres.yaml` (`ghcr.io/huseyindol/elly-postgres-pgvector:16.16-alpine-pgvector0.8.7`, `8Gi` `local-path`), `3-service.yaml` (`NodePort` `31435`), `7-backup-cronjob.yaml` (`[3/5] Tenant 3`).
- Canlı K3s üzerinde `postgres-tenant3-0`, `elly-config` / `elly-secret` (`APP_TENANTS_DATASOURCES_TENANT3_*`), şema + `pgvector` + RBAC seed + `huseyindol` (`SUPER_ADMIN`) hesabı ve gece 03:00 yedeği etkinleştirildi.

---

## [2026-12-09 (3)] RAG cevabı için ayrı hızlı model
**Tip:** 🐛 Düzeltme | **Boyut:** Küçük

### Özet
- `gemini-3.8-flash` canlıda 44–150+ sn → `rag/ask` 90 sn read-timeout'a takılıp 422 dönüyordu (Cloudflare 100 sn sınırı nedeniyle timeout artırılamaz).
- Yeni `app.ai.rag.answer-model` (`AI_RAG_ANSWER_MODEL`, varsayılan `gemini-3.5-flash-lite`, ölçüm 1–5 sn); yalnız `rag-answer` çağrısı kullanır. `IAiService.generateText`'e model override'lı overload (eski imza default metot → global model; diğer AI uçları değişmedi). Boş/blank → global model; `ai_usage_logs.model`'e gerçek model yazılır. Kota/preflight aynı.

---

## [2026-12-09 (2)] RAG review düzeltmeleri (security / reviewer / devops / architect)
**Tip:** 🔒 Güvenlik / 🛠️ Sağlamlaştırma | **Boyut:** Orta

### Özet
- **Kota:** tam yeniden indekslemede her yazı ayrı istek (adım 1) → günlük istek kotası her yazıda kontrol edilir; kota dolunca durur, `lastError`.
- **Log:** `rag-*` kayıtlarında prompt/yanıt/parsed output 2000 karaktere kısaltılır (promptChars/responseChars gerçek). Diğer AI logları değişmedi.
- **Prompt güvenliği:** istek başına nonce'lu `<kaynak-xxxxxxxx>` ayırıcı; veri/başlık/soru içindeki `< >` → `‹ ›`, `\p{Cf}` silinir; başlık tek satır + 200 karakter.
- **Guardrail:** izinli olmayan `[sayı]` metni artık silinmiyor (yalnız izinliler atıf sayılır); `parseId` tam eşleşme; cevap HTML'siz + 2000 karakter; `answered` = geçerli atıf VE cevap "bilgi yok" değil.
- **Model uyumsuzluğu:** yazı var ama geçerli model için parça yoksa `ask` → `422 RAG_INDEX_UNAVAILABLE` (sessiz "bilgi yok" yerine).
- **Loglar:** genel hata yollarında yalnız postId + exception sınıfı (stack trace debug).
- **Altyapı:** Dockerfile taban digest'le sabit (`postgres:16.16-alpine@sha256:a0aa83…`), sürümler tek kaynak (global ARG); workflow tek build→test→aynı imajı push, değişmez etiket `16.16-alpine-pgvector0.8.7` (varsa üzerine yazmaz), concurrency; StatefulSet'lere `startupProbe`; rollout tenant tenant (önce tenant2), ön-çekme + pull testi, yedeği bekleme; backup cronjob'a pgvector restore notu.
- **Test:** `AiRagControllerSecurityTest` (gerçek method-security proxy'si), `PostServiceRagHookTest`, afterCommit/rollback, 409/429, guardrail ve log kısaltma testleri.

---

## [2026-12-09] RAG — Admin "İçeriğe Sor" (pgvector + Gemini embedding)
**Tip:** ✨ Özellik | **Boyut:** Büyük

### Özet
- **Uçlar:** `POST /api/v1/ai/rag/ask` (`posts:create|update`), `POST /api/v1/ai/rag/reindex?force=` ve `GET /api/v1/ai/rag/status` (ADMIN+). Yeni permission yok.
- **Akış:** soru → `gemini-embedding-2` (768) → pgvector HNSW kosinüs top-K → eşik (`AI_RAG_MIN_SCORE`, 0.55) altıysa LLM'e gitmeden "bilgi yok" → `<kaynak id=postId>` grounded prompt → JSON `{answer, citations}` → guardrail (yalnız getirilen postId'ler; izinsiz `[id]` silinir; geçerli atıf yoksa "bilgi yok").
- **İndeksleme:** `PostService.save/bulkSave` → commit sonrası tek iş parçacıklı async kuyruk (TenantContext + kimlik taşınır); Jsoup düz metin → 1200/200 örtüşmeli parça; `sha256(model|768|başlık|parça)` değişmediyse atlanır. Yazı silinince FK `ON DELETE CASCADE`.
- **AI altyapısı yeniden kullanıldı:** `AiService.embedTexts` (batchEmbedContents) ve `generateText` (Interactions) — kota + `ai_usage_logs` (`rag-embed-query`, `rag-embed-post`, `rag-answer`). `callGemini` hata eşlemesi `mapFailure`'a çıkarıldı (davranış aynı).
- **Entity yok (bilinçli):** `post_embeddings` JDBC (`PostEmbeddingRepository`) — `ddl-auto=validate` tabloyu aramaz; migration/imaj olmadan backend açılır, RAG `422 RAG_INDEX_UNAVAILABLE` döner.
- **DB:** `migration/db-migration-rag-post-embeddings.sql` (HER tenant; `CREATE EXTENSION vector` süperkullanıcı). İmaj `docker/postgres-pgvector/Dockerfile` (postgres:16-alpine + pgvector 0.8.7, `OPTFLAGS=""`, `with_llvm=no`), workflow `postgres-pgvector-image.yml` (duman testi + GHCR), `k8s/2c-postgres.yaml` image + `ghcr-secret`. Rollout/rollback: `docs/RAG_PGVECTOR.md`.
- **Doğrulama:** compile ✅ · `./mvnw test` 107/107 (yerel pgvector'lü PG ile; `EllyApplicationTests` validate modunda tablo yokken açılıyor, `PostEmbeddingRepositoryPgTest` migration + SQL gerçek pgvector'de) · imaj yerelde derlenmedi (Docker yok) → CI duman testi.

---

## [2026-11-24 (4)] Çoklu Cihaz Oturumu + 90 Günlük Sliding Refresh Token
**Tip:** ✨ İyileştirme / 🔒 Güvenlik | **Boyut:** Orta

### Özet
- **Sorun:** Tekil `refresh_tokens.user_id` kısıtı ve login/refresh'te `tokenVersion++` artışı yüzünden web panelden veya başka cihazdan giriş/yenileme yapıldığında telefondaki oturum anında 401'e düşüyordu; ayrıca 7 günlük refresh süresi uzun süre kapalı kalan mobilde erken düşüşe yol açıyordu.
- **Çoklu cihaz oturumu:** `RefreshToken` `@OneToOne` → `@ManyToOne`; `refresh_tokens.user_id` tekil kısıtı kaldırıldı (`migration/db-migration-multi-device-refresh-tokens.sql`, `upsertRefreshToken` kalktı). `issueFullAuthToken` ve `refreshToken` artık `tokenVersion`'ı artırmaz; kullanıcı başına en fazla 10 aktif refresh token korunur (süresi dolmuş/iptal kayıtlar temizlenir, fazlası en eskiden düşer). `JwtUtil` access/refresh token'larına benzersiz `jti` ekler.
- **90 gün sliding:** `jwt.refresh.expiration` varsayılanı ve `k8s/1-configmap.yaml` `JWT_REFRESH_EXPIRATION` değeri `7776000000` (90 gün) yapıldı; her `/auth/refresh` yeni 90 günlük token döner.
- **Cihaz bazlı logout:** `POST /api/v1/auth/logout` body'de `refreshToken` (veya cookie) alırsa yalnız o cihazın oturumunu kapatır; `?allDevices=true` veya token'sız çağrıda + `changePassword` + hesap pasifleştirmede tüm cihazlar (`tokenVersion++`) iptal edilmeye devam eder.
- **Doğrulama:** compile ✅ · `AuthServiceRefreshTokenTest` 5/5 (çoklu cihaz + cihaz bazlı/tüm cihaz logout dahil), `SecurityHardeningTest` + `SecurityPatch2Test` ✅.

---

## [2026-11-24 (3)] Yenileme Belirteci Girişte Ham Yazılıyordu — Yenileme Her İstemcide Reddediliyordu
**Tip:** 🐛 Düzeltme / 🔒 Güvenlik | **Boyut:** Küçük

### Özet
- **Hata:** 2026-11-10 sertleştirme paketi (`958b0d4`, S5) yenileme aramasını SHA-256 özetine çevirdi ama girişteki yazmayı (`issueFullAuthToken` → `upsertRefreshToken`) ham bıraktı. Girişte verilen her yenileme belirteci `POST /auth/refresh`'te "Refresh token not found" (400) alıyordu → erişim anahtarının süresi dolunca (30 dk) bütün istemciler (mobil, panel, Mac ajanı) yeniden girişe düşüyordu. Canlı veri: iki tenant'taki 7 belirtecin 7'si ham (`eyJ…`, 244–252 karakter; özet olsaydı 64 hex).
- **Düzeltme:** giriş de özet yazar (tek satır). Yan etki: S5'in amacı (veritabanı sızsa bile belirteç kullanılamaz) ilk kez fiilen geçerli.
- **Geçiş:** düzeltme canlıya çıkınca açık oturumlar bir kez yeniden giriş yapar (bugün de her seferinde yapıldığı gibi; bkz. `docs/NEXTJS_API_GUIDE.md` depolama notu). Oturum kapatma / kullanıcı silme kullanıcı numarasıyla çalışır, etkilenmez.
- **Test:** `AuthServiceRefreshTokenTest` 3 (giriş→yenileme el sıkışması; tabloda yalnız özet; belirteç değişimi: eskisi gider, yenisi çalışır) — düzeltme öncesi 3/3 kırmızı, sonrası yeşil. Bu akışı deneyen test yoktu, o yüzden hata 14 gün görünmedi.
- **Sözleşme:** değişmedi.

---

## [2026-11-24 (2)] Gerçek Zamanlı Kullanıcı Teslimatında Tenant İzolasyonu — Faz 1
**Tip:** 🔒 Güvenlik | **Boyut:** Orta

### Özet
- **Boşluk:** kullanıcı **numaraları** ve **adları** tenant veritabanına özeldir (iki tenant'ta da `admin` var; tenant2'nin bir sonraki kullanıcısı 4 numarayı alırdı = tenant1'deki sahip). (1) `/topic/user/{userId}/…` abonelik yetkisi yalnız numarayı karşılaştırıyordu → başka tenant'taki aynı numaralı kullanıcı çağrı sinyallerini dinleyip `/app/rtc/{callId}/answer|sdp|ice` ile çağrıya katılabiliyordu. (2) Kullanıcı hedefli kuyruk (`convertAndSendToUser(username, …)`) oturumun kullanıcı adına bakıyordu → tenant ayrımı yok (bugün kuyruk teslimatı çalışmadığı için henüz gerçekleşmiyordu).
- **Tenant'lı kullanıcı konuları:** `/topic/tenant/{tenantId}/user/{userId}/(rtc|membership|groups/joined|groups/removed)` — yalnız kendi tenant'ı + kendi userId'si abone olabilir (`ChatTopics.userRtcTopic(tenantId, userId)` vb.). **GEÇİŞ (faz 2'de kalkar):** eski tenant'sız konuya yayın hâlâ yapılıyor ve aboneliği **yalnız panel oturumlarında** (`loginSource=admin`) kabul ediliyor; tenant-site oturumlarına kapalı. **Faz 2 kodlandı (`2a5d9d0`, yayın onayı bekliyor):** eski konuya yayın tamamen kaldırıldı; abonelik panel oturumlarında yayınsız kabul ediliyor (bağlantı kopmaz). Yayın, eski derlemeyi çalışıran iPhone 12 güncellenince.
- **Kullanıcı hedefli kuyruk anahtarı tenant'lı:** WS oturumunun teslimat adı `ChatTopics.userKey(tenantId, username)` (Spring `DestinationUserNameProvider` kancası — kimlik adı `getName()` kullanıcı adı kalır); 7 yayıncı noktası (bildirimler, okunmamış sayısı, üyelik olayları, çağrı sinyali) aynı anahtarı kullanır. Tenant bilinmiyorsa hiçbir oturumla eşleşmez (fail-closed).
- **Çağrı servisi:** `sendSignal` tenant alır; `answer/reject/cancel/hangup/relaySdp/relayIce` katılımcı denetiminde tenant'ı da karşılaştırır (`sameTenant`); "meşgul" kaydı ve clientRef yansıması `tenant:userId` anahtarlı; rtc-client Redis claim anahtarı `rtc:ref:{tenantId}:{clientRef}`; yabancı tenant'tan gelen cevaba verilen CALL_TAKEN yalnız cevaplayanın kendi tenant'ına gider; kurulmayan destek çağrısında clientRef kaydı geri alınır.
- **Doğrulama:** compile ✅ · yeni testler: `CallSessionTenantIsolationTest` 12, `ChatTopicsTest` 3, `SecurityHardeningTest` +3 (tenant'lı konu yetkisi, eski konunun panel-only olması, CONNECT teslimat adı) → ilgili 46 test ✅. Review: `code-reviewer` (onay, küçük düzeltmeler uygulandı) + `security-guard` (şartlı onay; 4 şart da uygulandı).
- **Bilinen (bu değişiklik kapsamı dışı):** `/user/queue/**` bugün hiç teslim etmiyor (basit aracın önekleri `/topic`,`/user`; çözülen `/queue/…-user<oturum>` hedefi öneke uymuyor — canlıda doğrulandı). Kuyruğu açmak ayrı iş (admin panelinde çift sinyal). Review'da bulunan, ayrıca değerlendirilecekler: panel oturumları başka tenant'ın grup konularına abone olabiliyor (üyelik numarasıyla karşılaştırılıyor); `/topic/presence` ve `/topic/groups/new|deleted` tenant'sız yayın; sohbet hız limiti userId ile anahtarlı.
- **Sözleşme:** istemciler (admin, mobil, Mac ajanı) kullanıcı konularında tenant'lı biçime geçmeli. Yasak bir SUBSCRIBE'a sunucu STOMP ERROR yollayıp bağlantıyı kapatıyor (davranış değişmedi; yeni biçime geçen istemci eski sunucuda döngüye düşer → **önce backend, sonra istemciler**).

---

## [2026-11-24] Çevrimiçi Kaydı Tazeleme (tenant'lı) + Giriş Sayaçlarında Gerçek İstemci IP'si
**Tip:** 🐛 Düzeltme / 🔒 Güvenlik | **Boyut:** Orta

### Özet
- **Çevrimiçi kaydı 5 dakikada siliniyordu:** `chat:presence:<userId>` yalnızca STOMP CONNECT'te yazılıyor, ömrünü (300 sn) tazeleyen yoktu. WebSocket'i açık olan kullanıcı 5 dakika sonra "çevrimdışı" görünüyordu; `CallSessionService.isUserReachable` bu kayda baktığı için anlık bildirimi olmayan kullanıcı aranamaz oluyordu. `ChatPresenceService` artık kendi açık oturumlarını tutar ve `@Scheduled` iş her 60 sn'de (`chat.presence.refresh-ms`) kaydı tazeler. Sayaç Redis'te ortak, oturum listesi instance'a özeldir.
- **Kayıt tenant'a göre ayrıldı:** `chat:presence:<tenantId>:<userId>`. Kullanıcı numaraları her tenant veritabanında ayrı sayıldığı için tek kayıt, başka tenant'taki aynı numaralı kullanıcıyı çevrimiçi gösterirdi (tazeleme gelmeden 5 dk ile sınırlıydı). `isOnline` imzası `isOnline(tenantId, userId)` oldu; tek çağıran `CallSessionService`.
- **Zamanlayıcı havuzu:** `spring.task.scheduling.pool.size=4` — zamanlanmış işler tek iş parçacığını paylaşıyordu, yavaş bir iş tazelemeyi geciktirebilirdi.
- **Giriş IP kilidi küreseldi:** prod'da trafik Cloudflare → k3s ServiceLB → Traefik → uygulama. ServiceLB kaynağı `10.42.0.1`'e çevirir, Traefik güvenmediği `X-Forwarded-For`'ı atar → her istek aynı IP: **30 hatalı giriş herkesin girişini 15 dk kilitliyordu**. Yeni `util.ClientIpResolver`: `CF-Connecting-IP` (IP değişmezi olarak doğrulanır) → XFF ilk değeri → remoteAddr. Yalnız `AuthController.resolveClientIp` geçti; kullanıcı başına limit (5/15 dk) değişmedi.
- **Bilinen açık (takip):** origin'e 80/443'ten doğrudan erişilebiliyor; Cloudflare'ı atlayan bir istemci `CF-Connecting-IP`'yi taklit edebilir. Tam güven için origin'e erişim Cloudflare IP aralıklarıyla sınırlandırılmalı. `FormSpamProtectionService`, `RatingController`, `RequestTimingInterceptor` eski çözümde bırakıldı (aynı ortak-IP etkisi; ayrı değerlendirilecek). **Kapandı (2026-11-24):** origin'in 80/443'e erişimi GCP güvenlik duvarında yalnız Cloudflare IPv4 aralıklarına sınırlandırıldı (doğrudan erişim zaman aşımına düşüyor; Cloudflare üzerinden 401 geliyor). `FormSpamProtectionService` ve `RatingController` `ClientIpResolver`'a geçti (`00c40bc`; canlıda doğrulandı: sayaç gerçek ziyaretçi adresiyle açıldı). `RequestTimingInterceptor` eski çözümde (yalnız ölçüm).
- **Doğrulama:** compile ✅ · `ChatPresenceServiceTest` 7, `ClientIpResolverTest` 5, `AuthAndPresenceWiringTest` 2 (yeni) + `SecurityHardeningTest` 7, `SecurityPatch2Test` 7 ✅.
- **Sözleşme:** REST/WS sözleşmesi değişmedi. Redis anahtar biçimi değişti (eski anahtarlar 5 dk içinde kendini temizler).

---

## [2026-11-23] Raw WebSocket Ucu (`/ws-native`) + TURN (coturn) Altyapısı
**Tip:** ✨ Özellik | **Boyut:** Orta

### Özet
- **`/ws-native`:** SockJS implemente etmeyen istemciler için (macOS ajanı) ham WebSocket ucu. Aynı broker, aynı CONNECT kimlik doğrulaması; `/ws` (SockJS) değişmedi. `SecurityConfig`'te `permitAll` (kimlik doğrulama STOMP CONNECT'te).
- **TURN:** `k8s/2f-coturn.yaml` (hostNetwork, 3478 + relay 49160–49200, **`--external-ip=34.135.64.132/10.128.0.2`**: VM dış IP'si iç adrese 1:1 NAT'lanır; bu verilmezse relay adresleri iç IP olarak duyurulur ve TURN üzerinden medya akmaz), `TURN_URL` configmap, `TURN_USERNAME/CREDENTIAL` secret + deploy.yml. Backend kodu değişmedi (`RtcIceConfigService` env okur).
- **Doküman:** `docs/NEXTJS_API_GUIDE.md` → "WebSocket & WebRTC Signaling" (uçlar, CONNECT başlığı, whitelist, `/app/rtc/*` yükleri).

---

## [2026-11-10 (2)] Güvenlik Kısa-Vade Paketi (S4/S5/S7/S8/S9/S10/T1-T4)
**Tip:** 🔒 Güvenlik | **Boyut:** Orta

### Özet
- **S4 — Logout endpoint'i:** `POST /api/v1/auth/logout` (Bearer zorunlu): refresh token silinir + `tokenVersion` artırılır (tüm access token'lar anında geçersiz) + auth cookie'leri `Max-Age=0` ile temizlenir (`CookieUtil.clearCookie` artık profil-farkındalı — prod `Domain=.huseyindol.com` attribute'u ile silme düzeltildi).
- **S5 — Refresh token hash:** DB'de SHA-256 hash saklanır (`createRefreshTokenEntity` + `findByToken` hash araması). Hash geçişinden sonra mevcut refresh token'lar geçersiz — kullanıcılar bir kez login olur.
- **S10 — changePassword oturum iptali:** `tokenVersion++` + `refreshTokenRepository.deleteByUserId` — şifre değişince tüm cihazlar 401'e düşer.
- **S7 — Auth cache tenant'lı anahtar:** `auth:user:{tenantId}:{username}` (UserAuthCacheService.userCacheKey). Aynı username iki tenant'taysa yetki karışması kapatıldı. Geriye uyumlu `evictUserCache(username)` overload'u çağrı anındaki TenantContext'ten tenant'ı okur (14 çağrı noktası değişmedi).
- **S8 — AI log kısıtı:** `/logs`, `/logs/{id}`, `/stats`, `/quota` → `hasAnyRole('ADMIN','SUPER_ADMIN')` (önceden tüm authenticated — TENANT rolü admin prompt'larını okuyabiliyordu).
- **S9 — Register nötr mesaj:** e-posta/username çakışmasında genel mesaj; kayıtlı adres ifşa edilmez.
- **T1:** `localLoginAttempts` 50k üst sınırda expired sweep. **T2:** `deleteImage/deleteFile` normalize + `assets` kökü containment'ı. **T3:** `SecurityPatch2Test` (7 test: lockout sayaçları, tenant izolasyonu, IP spray, SVG/HTML reddi, UUID isim, delete containment). **T4:** `/assets/**` için `CSP: sandbox` + `nosniff` filtresi (`AssetsSecurityHeadersFilter`).
- **Doğrulama:** compile ✅ · SecurityHardeningTest 7/7 + SecurityPatch2Test 7/7 ✅ · tam paket yalnız `contextLoads` ortam kaynaklı düşer (PG kapalı, değişiklikten bağımsız).
- **Sözleşme:** Yeni `POST /api/v1/auth/logout`; AI log endpoint'leri ADMIN+ rolü (VIEWER/EDITOR/TENANT 403); register 409 mesajı nötr; refresh hash geçişi bir kerelik yeniden login gerektirir.

---

## [2026-11-10] Güvenlik Düzeltme Paketi (Audit K1/S1/S2/S3/S6/K2)
**Tip:** 🔒 Güvenlik | **Boyut:** Orta

### Özet
- **K1 — Form submissions PII sızıntısı:** 5 submissions endpoint'i (`GET /{formId}/submissions`, `/submissions/paged`, `/submissions/{id}`, `/submissions/count`, `/submissions/export`) `forms:read` → **`forms:submissions:read`** yeni permission'a taşındı (`PermissionConstants.FORMS_SUBMISSIONS_READ`). Anonim public authority listesinde KASITLI yok — `/api/v1/public/{tid}/forms/{id}/submissions` artık 403. Panel rolleri (SA/ADMIN/EDITOR/VIEWER) DataInitializer modül bazlı sync ile otomatik alır; deploy'da bir kez `STARTUP_RBAC_SEED=true` gerekir.
- **S1/S2 — Path traversal + aktif içerik upload:** `FileService.saveFile` artık UUID isim üretir (orijinal dosya adı kullanılmaz) + uzantı allowlist (`file.upload.allowed-extensions`; svg/html/js/php/exe… yok). `saveImage` için resim alt kümesi (jpg/jpeg/png/gif/webp) zorunlu.
- **S3 — Login brute-force koruması:** `UserAuthCacheService`'e Redis (local fallback) tabanlı sayaçlar: tenant+username 5 hata / IP 30 hata → 15 dk `429 TOO_MANY_REQUESTS`. `AuthController.login` client IP'yi (XFF ilk değer → remoteAddr) `AuthService.login`'e taşır; başarılı doğrulamada sayaç sıfırlanır.
- **S6 — WS cross-tenant SEND:** `ChatWebSocketController` `tenant-chat/{tid}/...` send/typing/read handler'larına SUBSCRIBE ile simetrik session-tenant eşleşme kontrolü (guest/tenant loginSource; admin destek amaçlı açık kalır).
- **K2 — API yüzeyi kapama:** `/api-docs` + swagger-ui varsayılan KAPALI (`SPRINGDOC_ENABLED=true` ile lokalde açılır).
- **Doğrulama:** `./mvnw compile` ✅ · `SecurityHardeningTest` 7/7 ✅ · tam paket 29/30 (yalnız `EllyApplicationTests.contextLoads` ortam kaynaklı düştü — PostgreSQL kapalı, dialect belirlenemiyor; değişiklikten bağımsız).
- **Sözleşme:** Yeni permission `forms:submissions:read`; yeni hata `429 TOO_MANY_REQUESTS` (login); upload response'ları artık UUID path döner. Kanonik: `NEXTJS_API_GUIDE.md`, `PANEL_PERMISSIONS_GUIDE.md` güncellendi.

---

## [2026-10-27] WebRTC & VoIP Push Erişilebilirlik + Cihaz/VoIP Token Tekilleştirme
**Tip:** 🐛 Hata Düzeltme + 🔧 İyileştirme | **Boyut:** Küçük-Orta

### Özet
- **Arka Plan VoIP Erişilebilirliği (`CallSessionService.isUserReachable`):** Panel kullanıcısının STOMP bağlantısı arka planda kapalıyken (`presenceService.isOnline(userId) == false`) kayıtlı mobil push/VoIP cihazı (`pushNotificationService.hasRegisteredDevices(userId)`) varsa `startPanelCall` ve `startTenantRingAll` akışlarında ulaşılabilir kabul edilerek APNs VoIP Push ile uyandırılması sağlandı.
- **Cihaz ve VoIP Token Tekilleştirme (`PushNotificationService`):** `registerDevice` içinde aynı `userId + token` için mükerrer kayıt oluşumu önlendi (varsa fazlalık kayıtlar temizlenir) ve `sendIncomingCallWakeup` içinde `voipTokens` listesi `.distinct()` ile tekilleştirilerek aynı çağrı için çift APNs VoIP push gönderimi engellendi.

---

## [2026-10-27] Apple APNs VoIP HTTP/2 `.p12` (`APNS_VOIP_P12_BASE64`) + Sandbox/Production Otomatik Fallback
**Tip:** 🆕 Özellik + 🔧 İyileştirme | **Boyut:** Orta

### Özet
- **Apple APNs VoIP (`.p12` HTTP/2):** `PushNotificationService` içine harici kütüphane gerektirmeden Java `HttpClient` (HTTP/2 + PKCS#12 `SSLContext`) ile doğrudan `api.push.apple.com` / `api.development.push.apple.com` (`apns-push-type: voip`, `apns-priority: 10`, `apns-topic: com.huseyindol.ellyMobileApp.voip`) gönderimi eklendi.
- **K8s Bellek İçi Sertifika (`APNS_VOIP_P12_BASE64`):** K8s pod içinde disk mount gerektirmemesi için `APNS_VOIP_P12_BASE64` ortam değişkeninden PKCS#12 keystore yükleme desteği ve `k8s/1-secret.template.yaml` şablonu eklendi.
- **Sandbox / Production Otomatik Fallback:** `400 BadDeviceToken` / `DeviceTokenNotForTopic` yanıtında yedek APNs sunucusuna (Production <-> Sandbox) otomatik geçiş eklendi.

---

## [2026-10-25] Mail & Form v3/v5 (Grup B) — Çoklu Alıcı (CC/BCC), SMTP Günlük Kota, Form Spam Koruması, 24s Hata İstatistiği ve Özel Şablon Seçimi
**Tip:** 🆕 Özellik + 🔒 Güvenlik | **Boyut:** Orta-Büyük

### Özet
- **B1 — Çoklu Alıcı (`TO` / `CC` / `BCC`):** `FormDefinition` (`ccEmails`, `bccEmails`), `EmailRequest` (`cc`, `bcc`), `EmailLog` (`cc`, `bcc`), `DtoEmailLog` ve `EmailQueueService.sendHtmlEmail` güncellendi.
- **B2 — SMTP Günlük Kota (`dailyLimit` & `QUOTA_EXCEEDED`):** `MailAccount.dailyLimit` (varsayılan 500), `DtoMailAccountResponse.dailySentCount`, `EmailStatus.QUOTA_EXCEEDED` ve Redis + in-memory fallback tabanlı `EmailQuotaService` eklendi.
- **B3 — Public Form Spam Koruması (`FormSpamProtectionService`):** `DtoFormSubmit.honeypot` ve payload içindeki `_hp` / `_honeypot` / `website_url_hp` alanları denetlenip temizleniyor; IP + tenant + form başına dakikada maksimum 5 gönderim limiti (`429 TOO_MANY_REQUESTS`) uygulandı.
- **B4 — E-posta Gönderim İstatistikleri (`GET /api/v1/emails/stats`):** `DtoEmailStats` (`totalCount`, `sentCount`, `pendingCount`, `failedCount`, `quotaExceededCount`, `failedLast24hCount`) eklendi.
- **B6 — Form Özel Bildirim Şablonu (`notificationTemplateKey`):** `FormDefinition.notificationTemplateKey` eklendi; doluysa ilgili `EmailTemplate` anahtarı, boşsa `"form-notification"` şablonu kullanılır.
- **Migration & Test:** `db-migration-mail-form-v5-quota-cc-template.sql`, `JpaConfig` idempotent `ALTER TABLE` ve `MailFormV3Test` (5 kapsamlı birim testi) eklendi.

---

## [2026-10-25] STOMP SUBSCRIBE Yetkilendirmesi, 2FA Brute-Force Koruması, Rol Hiyerarşisi ve DtoEmailLog Hata Detayı
**Tip:** 🔒 Güvenlik + 🔧 İyileştirme | **Boyut:** Orta

### Özet
- **STOMP `SUBSCRIBE` Yetkilendirmesi (`ChatWebSocketSecurityConfig`):** `/topic/presence`, `/topic/groups/{new,deleted}`, `/topic/user/{userId}/**` ve `/topic/tenant/{tid}/group/{groupId}(/**)` aboneliklerinde oturum tipi (`admin|tenant|website`), kullanıcı ID eşleşmesi, tenant izolasyonu ve grup okuma yetkisi (`member`, `visitorAccess`, `visibilityLevel`) kontrolü eklendi.
- **2FA Brute-Force & Kurulum Koruması (`AuthService`, `UserAuthCacheService`):** `/auth/mfa/verify` uç noktasında 5 dakikalık pencerede en fazla 5 hatalı TOTP deneme sınırı eklendi; `initMfaSetup` çağrısında 2FA zaten etkin ve doğrulanmışsa mevcut 2FA'yı sıfırlaması engellendi.
- **Kullanıcı Rol Hiyerarşisi (`UserService`):** `updateUser`, `deleteUser` ve `setUserStatus` işlemlerinde `SUPER_ADMIN` dışındaki kullanıcıların kendileriyle eşit veya daha yüksek rol seviyesindeki başka bir kullanıcı üzerinde işlem yapması `ForbiddenException` ile engellendi.
- **`DtoEmailLog` Hata Detayı (`DtoEmailLog`, `EmailService`):** `EmailLog.errorMessage` alanı `DtoEmailLog`'a taşındı.
- **Birim Testleri:** `SecurityHardeningTest` (7 test) eklendi.

---

## [2026-10-17] Gemini Interactions API (gemini-3.8-flash) ile Merkezi AI Üretim Endpoint'leri
**Tip:** 🆕 Özellik | **Boyut:** Orta

### Özet
Admin panel ve mobil uygulamada kullanılan AI içerik üretimi (slug, SEO, açıklama, alt metin, blog meta bilgileri ve 3 aşamalı makale üretimi) backend'e (`/api/v1/ai/**`) taşındı. Google Gemini Interactions API (`/v1/interactions`, model: `gemini-3.8-flash`) kullanıldı.

### Yeni Dosyalar & Değişiklikler
- `IAiController` / `AiController`: `POST /api/v1/ai/{slug,seo,description,alt-text,blog-info,article}`
- `IAiService` / `AiService`: `RestClient` ile Gemini `/v1/interactions` entegrasyonu, hata sanitizasyonu (API key sızıntısı önleme), Jsoup ile HTML strip
- `DtoAiTitleRequest`, `DtoAiDescriptionRequest`, `DtoAiBlogInfoRequest`, `DtoAiArticleRequest` ve ilgili `DtoAi*Response` sınıfları
- `application.properties` & `k8s/1-secret.template.yaml`: `GEMINI_API_KEY` ve `app.ai.gemini.*` ayarları
- `docs/NEXTJS_API_GUIDE.md`: Yeni AI endpoint'lerinin dokümantasyonu

---

## [2026-05-18] K8s CrashLoopBackOff Çözümü + Chat Paket Refactoring
**Tip:** 🔧 Bugfix | **Boyut:** Orta

### Sorun
Production'da `elly-app` CrashLoopBackOff — startup probe sürekli başarısız.

### Kök Neden
1. `startupProbe.timeoutSeconds` belirtilmemişti → varsayılan **1s** health check için yetmiyordu (`context deadline exceeded`)
2. `failureThreshold: 12` = sadece 150s pencere, uygulama başlaması ~88s + güvenlik konfigürasyonu
3. 2 replika + RabbitMQ kaynak yarışı: RabbitMQ crash loop → elly-app health check 503
4. Chat sistemi `com.cms.chat.*` feature-package yapısındaydı (proje kuralı ihlali)

### Düzeltmeler
- `startupProbe.timeoutSeconds: 5` eklendi
- `startupProbe.failureThreshold: 12 → 24` (270s pencere)
- `replicas: 2 → 1` (4GB VM kaynak sorunu çözüldü, RabbitMQ kararlılaştı)
- Chat sistemi layer-based paketlere taşındı: `com.cms.entity/`, `com.cms.repository/`, `com.cms.service/`, `com.cms.controller/`, `com.cms.dto/`, `com.cms.mapper/`, `com.cms.config/`
- `JpaConfig.initializeTenantSchemas`: `ddl-auto=validate/none` modunda non-default tenant atlanıyor (chat tabloları yalnızca basedb'de)
- `CLAUDE.md`'ye kesin paket yapısı kuralı eklendi

### Dosyalar
- `k8s/2a-app-deployment.yaml` — probe ve replika ayarları
- `src/main/java/com/cms/config/JpaConfig.java` — validate modu fix
- `CLAUDE.md` — paket yapısı kuralları

---

## [2026-05-17] Chat Sistemi — Role-Based Visibility + Real-time Broadcast
**Tip:** 🆕 Özellik + 🔧 Bugfix | **Boyut:** Büyük

### Özet
Tam fonksiyonel real-time chat sistemi: WebSocket+STOMP, rol bazlı görünürlük, davet hiyerarşisi, dosya yükleme, canlı bildirimler.

### Yeni Özellikler

**Chat çekirdek (`com.cms.chat.*`):**
- Entity: `ChatGroup` (visibilityLevel 1-4), `ChatGroupMember`, `ChatMessage`, `ChatMessageRead`, `ChatMessageEdit`
- 5 tablo: `chat_groups`, `chat_group_members`, `chat_messages`, `chat_message_reads`, `chat_message_edits` — sadece `basedb`'de
- REST: `/api/v1/chat/groups`, `/api/v1/chat/groups/{id}/messages`, `/api/v1/chat/dm/{userId}`, `/api/v1/chat/files`
- WebSocket: `${API}/ws` (SockJS+STOMP), STOMP CONNECT'te `Authorization: Bearer` header zorunlu
- `chat:read` + `chat:manage` permission'ları — DataInitializer otomatik atar (VIEWER hariç hepsine manage)

**Rol bazlı görünürlük:**
- `visibilityLevel`: VIEWER=1 (herkese açık), EDITOR=2, ADMIN=3, SUPER_ADMIN=4 (gizli)
- `createGroup()` creator'ın rolünden otomatik `visibilityLevel` set ediyor
- `getMyGroups()` query: `visibilityLevel <= userRoleLevel OR EXISTS(member)`
- DM grupları her zaman `visibilityLevel=4` (sadece taraflar görür)

**Davet hiyerarşisi:**
- EDITOR (2) → VIEWER davet edebilir
- ADMIN (3) → EDITOR, VIEWER
- SUPER_ADMIN (4) → herkes
- `addMember()` service-level enforcement: `requesterLevel < 4 && targetLevel >= requesterLevel` → ForbiddenException

**Real-time broadcast topic'leri:**
| Topic | Tetikleyen |
|---|---|
| `/topic/groups/new` | Grup oluşturulunca (frontend visibilityLevel ile filtreler) |
| `/topic/groups/deleted` | Grup silinince — tüm bağlı kullanıcılara yayılır |
| `/topic/user/{userId}/groups/joined` | Kullanıcı davet edilince — sadece o kullanıcıya |
| `/topic/group/{groupId}` | Yeni mesaj |
| `/topic/group/{groupId}/typing` | Yazıyor sinyali |
| `/topic/group/{groupId}/read` | Okundu bilgisi |
| `/topic/presence` | Online/offline durumu |

**Dosya yükleme:**
- `POST /api/v1/chat/files` (multipart) → `IFileService.saveFile(file, "chat")` → `assets/chat/{filename}` döner
- Frontend: `${API}/{returnedPath}` ile tam URL oluşturur

### Bug Fix'ler

| # | Sorun | Çözüm |
|---|-------|-------|
| 1 | Chat endpoint'leri 401 | `WebMvcConfig`'den `/api/v1/chat/**` AdminLoginInterceptor'dan çıkarıldı |
| 2 | Tenant admin chat grubunu oluşturamıyor | `JwtTenantFilter` chat path'lerini zorla `basedb`'ye yönlendiriyor |
| 3 | `/ws/info` 401 (SockJS) | `SecurityConfig`'de `AntPathRequestMatcher.antMatcher("/ws/**")` — MvcRequestMatcher SockJS handler'ı bulamıyordu |
| 4 | `@RequestMapping` interface'de tespit edilmiyor | Tüm HTTP annotation'ları impl class'a taşındı (Spring 6 davranışı) |
| 5 | Messages 500 — `LIMIT :limit` JPQL | `Pageable.of(0, limit)` kullanımı |
| 6 | Messages 500 — `(:before IS NULL OR ...)` PostgreSQL tip çıkarımı | İki ayrı query: `findByGroupId` ve `findByGroupIdBefore` |
| 7 | SUPER_ADMIN ADMIN grubunu görmüyor | JPQL LEFT JOIN ON embedded-id güvenilmez — `EXISTS` subquery |
| 8 | Production'da `visibility_level` kolonu yok | Migration SQL'e `ALTER TABLE ... ADD COLUMN IF NOT EXISTS` eklendi |

### Konfigürasyon Değişiklikleri
- `jwt.expiration`: 180000 (3 dk) → 14400000 (4 saat)
- `jwt.refresh.expiration`: 3600000 (1 saat) → 15552000000 (6 ay)
- `cookie.access-token.expiration`: 1800 → 14400
- `cookie.refresh-token.expiration`: 3600 → 15552000
- `chat.rate-limit.max-messages-per-second=10`, `chat.message.max-length=4000`

### Yeni Dosyalar
- `chat/entity/` — 6 entity
- `chat/repository/` — 5 repository (ChatGroup, Member, Message, MessageRead, MessageEdit)
- `chat/service/` — IChatGroupService, IChatMessageService, ChatPresenceService, ChatTypingService, ChatRateLimitService
- `chat/controller/` — IChatGroupController, IChatHistoryController + impl
- `chat/websocket/` — WebSocketConfig, ChatWebSocketController, ChatWebSocketSecurityConfig
- `chat/dto/` — 8 DTO
- `chat/mapper/ChatMapper.java`
- `resources/migration/db-migration-chat.sql`

### Frontend (admin panel) Notları
- JWT **JWE encrypted** — `atob` çalışmaz. Roller JWT'de yok.
- Kullanıcı rolü için `GET /api/v1/users/me/permissions` endpoint'i kullanılır.
- Frontend: `@stomp/stompjs` + `sockjs-client`, Zustand store, `useChatConnection()` hook.

---

## [2026-04-29] Multi-Tenant User Routing + Admin Tenant User Management
**Tip:** 🔧 Bugfix + 🆕 Özellik | **Boyut:** Orta

### Özet
3 kritik bug düzeltildi ve panel admininin tenant DB'lerindeki kullanıcıları yönetebileceği yeni endpoint seti eklendi.

### Bug Fix 1 — JwtAuthenticationFilter hardcoded basedb
**Sorun:** `loadUserFromDbAndCache()` her zaman `TenantContext.setTenantId(defaultTenant)` yapıyordu. `JwtTenantFilter` doğru context'i set etse bile override ediliyordu.
**Fix:** `TenantContext.setTenantId(defaultTenant)` satırı kaldırıldı. JwtTenantFilter'ın set ettiği context geçerli:
- admin JWT → null → defaultDataSource (basedb)
- tenant JWT → "tenant1" → tenant1 DB

### Bug Fix 2 — AuthService.register() her zaman basedb'ye yazıyordu
**Fix:** `register()` artık `DtoRegister.tenantId` alanını destekliyor. `tenantId` varsa o DB'ye switch edip kaydeder, finally'de restore eder.

### Bug Fix 3 — UserService.executeInDefaultTenant() basedb'yi zorluyor
**Fix:** `getAllUsers()` ve `getUserById()` methodlarındaki `executeInDefaultTenant()` wrapper'ı kaldırıldı. Mevcut TenantContext'e bırakıldı.

### Yeni Özellik — Admin Tenant User Management
**Endpoint seti:** `AdminLoginInterceptor` (loginSource=admin) + `users:manage` yetkisi gerektirir.

| Method | Path | Açıklama |
|--------|------|---------|
| POST | `/api/v1/admin/tenants/{tenantId}/users` | Kullanıcı oluştur |
| GET | `/api/v1/admin/tenants/{tenantId}/users` | Tüm kullanıcıları listele |
| GET | `/api/v1/admin/tenants/{tenantId}/users/{id}` | Tek kullanıcı |
| PUT | `/api/v1/admin/tenants/{tenantId}/users/{id}` | Güncelle |
| DELETE | `/api/v1/admin/tenants/{tenantId}/users/{id}` | Sil |
| PATCH | `/api/v1/admin/tenants/{tenantId}/users/{id}/status?isActive=` | Aktif/pasif |

**Yeni dosyalar:**
- `dto/DtoAdminUserCreate.java`, `dto/DtoAdminUserUpdate.java`
- `service/ITenantUserService.java`, `service/impl/TenantUserService.java`
- `controller/ITenantUserController.java`, `controller/impl/TenantUserController.java`

**WebMvcConfig güncellendi:** AdminLoginInterceptor artık `/api/v1/admin/**` path'ini de kapsamaktadır.

### Mimari Açıklama
```
basedb   → Panel admin kullanıcıları (loginSource="admin")
tenant1  → Tenant1 site kullanıcıları (loginSource="tenant", tenantId="tenant1")
tenant2  → Tenant2 site kullanıcıları
```
Panel guide: `docs/USER_ADMIN_GUIDE.md`

---

## [2026-04-23] v4 Email Templates — Uygulama + Bugfix Oturumu
**Tip:** 🆕 Özellik + 🔧 Bugfix + 🔒 Güvenlik | **Boyut:** Büyük

### Özet
Aynı oturumda 4 bağımsız sorun çözüldü ve v4 Email Templates özelliği sıfırdan uygulandı, production'a alındı.

### Bugfix 1 — Legacy `ApiKeyFilter` Kaldırıldı
**Sorun:** `GET /api/v1/emails` → 401 `INVALID_API_KEY`. Eski `ApiKeyFilter.java` tüm `/api/v1/emails/**` isteklerinde `X-API-KEY` header zorunlu kılıyordu; JWT+RBAC sistemi ile çelişiyordu.
**Fix:** `src/main/java/com/cms/filter/ApiKeyFilter.java` silindi. `application.properties`'den `email.api.key` property'si kaldırıldı. `docs/MAIL_GUIDE.md` güncellendi (X-API-KEY ekleme, JWT ile çalışan sistemde anti-pattern).

### Bugfix 2 — RBAC Rol Senkronizasyonu (`DataInitializer.syncRole`)
**Sorun:** `GET /api/v1/admin/rabbit/queues` → 403 `ACCESS_DENIED`. Yeni `rabbit:read`, `rabbit:manage` permission'ları mevcut rollere atanmamıştı; eski `createRoleIfNotExists` eksik permission ekleme yapmıyordu.
**Fix:** `DataInitializer.java`'daki `createRoleIfNotExists` → `syncRole` olarak yeniden yazıldı. `syncRole` mevcut rolde eksik permission varsa `addAll` yapar, yoksa idempotent geçer. Her deploy'da otomatik çalışır.

### Bugfix 3 — RabbitMQ Management API Double URL Encoding
**Sorun:** `GET /api/v1/admin/rabbit/queues` → 500, `"404 Not Found: Object Not Found"`. vhost `/` → `%2F` encode ediliyordu ama Spring `RestClient` bunu `%252F` olarak tekrar encode ediyordu.
**Fix:** `RabbitMgmtClientConfig.java`'ya `DefaultUriBuilderFactory.EncodingMode.NONE` eklendi — RestClient pre-encoded URI segment'lerini yeniden encode etmez.

### v4 Email Templates — Yeni Özellik
**Hedef:** Classpath-bağımlı tek template'den panel üzerinden yönetilebilir, tenant-aware, DB-hosted template sistemine geçiş.

**Mimari karar:** DB-first → classpath fallback. Tenant-specific template varsa o kullanılır, yoksa global (tenantId=null) template, o da yoksa classpath HTML dosyası.

**Circular dependency çözümü:** `EmailTemplateService` → `EmailTemplateRenderer` → `IEmailTemplateService` döngüsü `EmailTemplateLookupService` ile kırıldı (ayrı bean, sadece `EmailTemplateRepository` bağımlılığı).

**Yeni dosyalar:**
| Dosya | Açıklama |
|-------|----------|
| `entity/EmailTemplate.java` | JPA entity, `tenant_id=null` = global, optimistic lock |
| `repository/EmailTemplateRepository.java` | `findByTenantIdAndTemplateKey`, `findByTenantIdIsNull...` |
| `dto/DtoEmailTemplate.java` + IU + Preview DTO'ları | API contract |
| `service/IEmailTemplateService.java` + `EmailTemplateService.java` | CRUD + önbellek temizleme |
| `service/impl/EmailTemplateLookupService.java` | `@Cacheable("emailTemplates")` ile tenant-aware cached load — circular dep çözümü |
| `service/impl/EmailTemplateRenderer.java` | DB-first → classpath fallback Thymeleaf render |
| `controller/IEmailTemplateController.java` + `EmailTemplateController.java` | `/api/v1/email-templates` CRUD + preview |
| `config/EmailTemplateBootstrapRunner.java` | İlk deploy'da classpath + inline template'leri DB'ye seed eder (idempotent) |
| `src/main/resources/migration/db-migration-email-templates-v4.sql` | Tablo + index migration |

**Yeni permission'lar:** `EMAIL_TEMPLATES_READ`, `EMAIL_TEMPLATES_MANAGE` — `PermissionConstants.java` + `DataInitializer.syncRole`

**Bootstrap seed template'leri (3 adet):**
- `form-notification` — classpath'tan (zaten vardı)
- `welcome` — inline HTML, kullanıcı kayıt hoşgeldin maili (`userName`, `dashboardUrl`)
- `password-reset` — inline HTML, şifre sıfırlama maili (`userName`, `resetUrl`, `resetCode`, `expiresIn`)

**Yeni endpoint'ler:**
| Method | Path | Permission |
|--------|------|------------|
| GET | `/api/v1/email-templates` | `email_templates:read` |
| GET | `/api/v1/email-templates/{key}` | `email_templates:read` |
| POST | `/api/v1/email-templates` | `email_templates:manage` |
| PUT | `/api/v1/email-templates/{key}` | `email_templates:manage` |
| DELETE | `/api/v1/email-templates/{key}` | `email_templates:manage` |
| POST | `/api/v1/email-templates/{key}/preview` | `email_templates:read` |

**DB migration:** 3 ayrı tenant DB'sine manuel `kubectl exec` ile uygulandı (basedb, tenant1, tenant2). ConfigMap `JPA_DDL_AUTO: validate` nedeniyle Hibernate schema oluşturmaz.

**Production incident:** İlk deploy'da `CrashLoopBackOff` — circular dependency hatası. `EmailTemplateLookupService` refaktörü ile çözüldü, ikinci deploy başarılı.

### SQL migration dosyaları `migration/` klasörüne taşındı
`src/main/resources/migration/` altında organize edildi: `db-indexes.sql`, `db-migration-ratings.sql`, `db-migration-mail-form-v2.sql`, `db-migration-email-templates-v4.sql`, `db-migration-mail-accounts.sql`, `db-performance-indexes.sql`, `migration-add-token-version.sql`.

### Dosyalar
**Silinen:**
- `src/main/java/com/cms/filter/ApiKeyFilter.java`

**Değiştirilen:**
- `src/main/java/com/cms/config/DataInitializer.java` — `syncRole` pattern
- `src/main/java/com/cms/config/PermissionConstants.java` — 2 yeni permission
- `src/main/java/com/cms/config/RabbitMgmtClientConfig.java` — `EncodingMode.NONE`
- `src/main/java/com/cms/service/impl/EmailQueueService.java` — `EmailTemplateRenderer` entegre
- `src/main/resources/application.properties` — `email.api.key` kaldırıldı
- `docs/MAIL_GUIDE.md` — X-API-KEY anti-pattern notu
- `.claude/agent-memory/team-lead/elly-admin-panel-integration-prompts.md` — URL düzeltmeleri, v4 template listesi

---

## [2026-04-23] Mail v3 (Retry Endpoint) + v4 Tasarim + RabbitMQ Admin API
**Tip:** ✨ Feature + 🏗 Tasarim | **Boyut:** Buyuk

### Ozet
Uc is parcacigi tek iterasyonda tamamlandi:
1. **v3:** `POST /api/v1/emails/{id}/retry` endpoint'i — FAILED/PENDING mail'i tek call ile reset + re-publish eder
2. **v4 tasarimi:** Template hosting kararina dair 3-opsiyon analizi → **Opsiyon C (Template Registry DB'de)** onerildi. Kullanicinin "CMS hafif kalsin" hedefine uygun, panel-hosted runtime render'siz.
3. **RabbitMQ admin proxy API:** Panel'den RabbitMQ'yu yonetecek CMS backend endpoint'leri (`/api/v1/admin/rabbit/*`). Panel repo ayri oldugu icin UI entegrasyon dokumani da hazirlandi.

Ayrica **mail-smoke-test** skill'i yazildi — kullanici "mail smoke test yap" dedigi zaman tam otomasyon calisir.

### v3 — Email Retry Endpoint

**Yeni endpoint'ler:**
| Method | Path | Permission |
|---|---|---|
| POST | `/api/v1/emails/{id}/retry` | `emails:retry` |
| GET | `/api/v1/emails?status=&page=&size=` | `emails:read` |

**Retry semantik:**
- SENT kayitlari tekrar gonderilmez (400 `VALIDATION_ERROR`)
- `status=PENDING`, `retryCount=0`, `errorMessage=null` olarak reset
- Ayni RabbitMQ exchange + routing key ile tekrar publish
- `@Transactional` + `ResourceNotFoundException(404)` / `ValidationException(400)` hierarşisi
- JOIN FETCH ile MailAccount lazy proxy initialize edilir (consumer pattern'i ile simetrik)

**Degisen dosyalar:**
- `PermissionConstants.java`: `EMAILS_RETRY = "emails:retry"` eklendi
- `IEmailService.java`, `EmailService.java`: `retry(Long)` + `list(EmailStatus, Pageable)` + private `toDto()` helper (DRY)
- `EmailLogRepository.java`: `findByStatus(EmailStatus, Pageable)` eklendi
- `IEmailController.java`, `EmailController.java`: yeni endpoint'ler + `@PageableDefault(size=20, sort="id", desc)`

### v4 Mail Architecture — Tasarim Karari

**Soru:** Template'ler elly-admin-panel'e tasinsin mi? Akis: CMS POST → panel render → HTML → CMS SMTP?

**Cevap:** Hayir, daha iyi bir yol var. `.claude/agent-memory/team-lead/v4-mail-architecture-proposal.md`'de tam analiz:

| Opsiyon | Akis | Verdikt |
|---|---|---|
| A | Panel on-demand render (kullanicinin onerisi) | ❌ Her mailde network hop + tek ariza noktasi |
| B | Panel push to S3/Git | ⚠️ Yeni altyapi gerektirir |
| **C** | **Template Registry CMS DB'de + panel CRUD** | **✅ ONERI** |

**Neden C:**
- Runtime cross-service call YOK (v2 performans profili korunur)
- Panel sadece CRUD UI saglar, render mantigi CMS'te (zaten Thymeleaf entegre)
- Redis cache, tenant-aware override, optimistic lock versiyonlama hazir geldigi icin
- Classpath fallback ile zero-downtime migration

**Uygulama icin hazir:** yeni `email_templates` tablosu semasi + bootstrap runner + 6 endpoint + permission'lar dokumante edildi. Bir sonraki iterasyonda kod yazilabilir.

### RabbitMQ Admin Proxy — Panel Entegrasyonu

**Sorun:** Kullanici "RabbitMQ management UI panel'de olsun" dedi, ama panel'i dogrudan `:15672`'ye bagmak credential hygiene + network izolasyonu acisindan yanlis olur.

**Cozum:** CMS thin proxy. Panel → CMS JWT → CMS → internal RabbitMQ management API.

**Yeni endpoint'ler (CMS'te):**
| Method | Path | Permission |
|---|---|---|
| GET | `/api/v1/admin/rabbit/overview` | `rabbit:read` |
| GET | `/api/v1/admin/rabbit/queues` | `rabbit:read` |
| GET | `/api/v1/admin/rabbit/queues/{name}` | `rabbit:read` |
| GET | `/api/v1/admin/rabbit/queues/{name}/messages?count=10` | `rabbit:read` |
| POST | `/api/v1/admin/rabbit/queues/{name}/purge` | `rabbit:manage` |
| POST | `/api/v1/admin/rabbit/queues/{name}/republish` | `rabbit:manage` |
| DELETE | `/api/v1/admin/rabbit/queues/{name}/contents` | `rabbit:manage` (purge alias) |

**Implementation notlari:**
- `RestClient` (Spring 6.1+) kullanildi — WebFlux starter eklemedi (sync cagrilar icin gereksiz)
- `SimpleClientHttpRequestFactory` + 2s connect / 5s read timeout
- `BrokerUnavailableException extends BaseException` → `GlobalExceptionHandler` otomatik 503 doner
- vhost `/` → `%2F` URL-encode edildi (management API gereksinimi)
- Peek `ackmode=ack_requeue_true` (mesaj queue'dan silinmez)

**Yeni Permission'lar:** `RABBIT_READ`, `RABBIT_MANAGE` — DB seed'e eklenmesi gerekiyor (RBAC migration sonraki is).

**Panel UI entegrasyonu:** `.claude/agent-memory/team-lead/rabbitmq-admin-api-design.md` — tam tasarim, dosya/sayfa/component semasi, API client kodu, confirm modal UX pattern'leri.

### Yeni Skill: `mail-smoke-test`

Kullanici "mail smoke test yap" dediginde tam otomasyon:
1. Login (JWT al)
2. Mail account varsa kullan / yoksa yeni olustur + verify
3. Form varsa kullan / yoksa yeni olustur
4. Dummy payload uret (unique timestamp + random id)
5. `/forms/{id}/submit` cagir
6. EmailLog DB kontrolu + log grep
7. Kullaniciya ozet ciktiyi markdown tablo halinde sun

Detay: `.claude/skills/mail-smoke-test/SKILL.md`

### Sonraki Iterasyon (v4 / v5 kuyrukta)

- [ ] **v4 uygulama:** `email_templates` tablosu + `EmailTemplate` entity + CRUD endpoint'leri + bootstrap runner
- [ ] **RBAC seed:** `rabbit:read`, `rabbit:manage`, `email_templates:*` permission'larini role'lere bagla
- [ ] **Panel UI:** Rabbit yonetim sayfasi + email template editor (elly-admin-panel repo'sunda)
- [ ] **Integration tests:** `RabbitAdminService` wiremock ile 15672 mock

---

## [2026-04-23] Mail+Form v2 — Prod Hotfix'leri + Smoke Test Onayi
**Tip:** 🔧 Hotfix + ⚙️ Konfigurasyon + ✅ Dogrulama | **Boyut:** Orta

### Ozet
v2'nin prod'a ilk deploy'u sonrasi ortaya cikan iki sorun giderildi ve end-to-end smoke test yapildi:
1. **JPA DDL auto "update" orphan constraint yaratiyordu** → ENV-driven, prod'da `validate`
2. **RabbitMQ consumer `LazyInitializationException` atiyordu** → `LEFT JOIN FETCH` ile fix

Mail v2 artik production'da calisiyor — AES encrypt/decrypt, Gmail SMTP, RabbitMQ retry, Thymeleaf template, tum zincir dogrulandi.

### Hotfix 1 — JPA DDL Strategy (commit `d66568d`)
**Sorun:** `JpaConfig.java`'da `hbm2ddl.auto=update` iki yerde hardcoded. Her pod restart'ta Hibernate entity farklarini otomatik `ALTER TABLE` yapmaya calisiyordu:
- Migration'dan once partial schema uyguluyordu → orphan FK (`fknopjtmmekojw3wns3w0k4kii3`)
- Null iceren kolonlara NOT NULL eklemeye calisiyordu → crash
- Named constraint'leri farketmiyor, kendisi hash'li FK olusturuyordu

**Fix:**
- `application.properties`: `app.jpa.ddl-auto=${JPA_DDL_AUTO:update}` (local default)
- `JpaConfig.java`: `@Value` injection, iki hardcoded `"update"` kaldirildi, `setGenerateDdl()` ddl-auto'ya bagli
- `k8s/1-configmap.yaml`: `JPA_DDL_AUTO: "validate"` — prod'da Hibernate sadece dogrular, ALTER TABLE yapmaz

**Sonuc:** Migration'lar artik manuel SQL ile yonetilir; Hibernate beklenmedik degisiklik yapmaz.

### Hotfix 2 — Consumer LazyInitializationException (commit `aa943ef`)
**Sorun:** `EmailQueueService.processEmailMessage` @Transactional degil. `findById(emailLogId)` kendi kisa tx'inde fetch yapiyordu, session kapaniyordu. Sonra `emailLog.getMailAccount()` lazy proxy'ye erisince:

```
Could not initialize proxy [com.cms.entity.MailAccount#1] - no session
```

Her form submit mail'i 3 retry sonrasi FAILED'e dusuyordu.

**Fix:**
- `EmailLogRepository.findByIdWithMailAccount(Long)`: `LEFT JOIN FETCH el.mailAccount` — proxy ayni sorguda init olur
- `EmailQueueService`: `findById()` yerine bunu kullaniyor

**Sonuc:** Submit → EmailLog PENDING → consumer alir → mailAccount init, SMTP gonderir → SENT. Toplam 4.3 saniye.

### Smoke Test Sonuclari (prod, `api.huseyindol.com`)

1. ✅ `POST /api/v1/auth/login` (admin mode) — JWT token
2. ✅ `POST /api/v1/mail-accounts` — `id=1`, smtp_password AES-256-CBC sifreli DB'de
3. ✅ `POST /api/v1/mail-accounts/1/verify` → `"SMTP baglantisi basarili"` (decrypt + Gmail 587/STARTTLS login OK)
4. ✅ `POST /api/v1/forms` — `id=3`, senderMailAccountId=1, recipient=huseyindoldev@gmail.com
5. ✅ `POST /api/v1/forms/3/submit` — submissionId=7, EmailLog id=4
6. ✅ Consumer: `"Mail gonderildi: logId=4, mailAccountId=1, from=huseyindoldev@gmail.com, to=huseyindoldev@gmail.com"` (23:06:19)
7. ✅ EmailLog: `status=SENT`, `retry_count=0`, `sent_at` dolu

### Dosyalar
- `src/main/java/com/cms/config/JpaConfig.java` — ddl-auto ENV-driven
- `src/main/resources/application.properties` — `app.jpa.ddl-auto` + dokuman
- `k8s/1-configmap.yaml` — `JPA_DDL_AUTO: "validate"`
- `src/main/java/com/cms/repository/EmailLogRepository.java` — `findByIdWithMailAccount`
- `src/main/java/com/cms/service/impl/EmailQueueService.java` — JOIN FETCH query kullanimi

### Dagitim Detaylari
- Migration zaten 2026-04-21'de uygulanmisti (3 DB: basedb, tenant1, tenant2).
- `aa943ef` deploy'u sonrasi orphan FK temizligi ek olarak gerekmedi — migration + validate kombinasyonu schema'yi temizledi.
- ConfigMap degisikligi CI workflow'u tarafindan APPLY EDILMIYOR — manuel `kubectl patch` gerekli (ya da rollout restart'tan once `kubectl apply -f k8s/1-configmap.yaml`). Bu v3 roadmap'e not dusuldu.

### Oncul Guvenlik Uyarilari
- Smoke test sirasinda admin sifresi (112233) ve Gmail App Password sohbette paylasildi. User'in ikisini de rotate etmesi gerekir.
- v3 icin AES_SECRET_KEY rotation endpoint'i hala acik (v2-mail-form-roadmap.md madde 8).

---

## [2026-04-21] Mail+Form v2 — DB-based SMTP (AES) + Form-level Sender/Recipient Secimi
**Tip:** 🆕 Özellik + 🔒 Güvenlik + ↩️ Mimari Reversal + 💥 Breaking | **Boyut:** Büyük

### Ozet
v1'de ENV'e tasinmis SMTP kredensiyelleri **geri DB'ye alindi**; ama v1'in form-level explicit sender/recipient secim pattern'i korundu. Hibrit sonuc:
- SMTP host/port/username/password her tenant DB'sinde (`mail_accounts`), `smtp_password` AES-256-CBC sifreli
- ENV'de sadece tek secret: `AES_SECRET_KEY` (32 ASCII karakter)
- Bir tenant birden fazla mail hesabi tanimlayabilir (varsayilan yok)
- Form olustururken hangi hesabin gonderecegi + mailin kime gidecegi explicit secilir

### Yapılanlar
- **v1'den geri alinanlar:** `EnvMailProfileResolver`, `DtoAvailableProfile`, `config/mail/` klasoru, tum `MAIL_{TENANT}_{PROFILE}_*` ENV'leri (15+ secret), `/mail-accounts/available-profiles` endpoint, `MailAccount.envProfileKey`, `mail_accounts.is_default` — hepsi silindi
- **v1'den korunanlar:** `FormDefinition.senderMailAccountId` + `recipientEmail` + `notificationSubject` + `notificationEnabled`, `form-notification.html` template, `FormController`, `FormSubmissionService.triggerNotification()` akisi, RabbitMQ retry/DLQ
- **v0'dan geri getirilenler:** `AesEncryptor.java` (silinmisti), `aes.secret-key` property, `MailAccount` tum SMTP kolonlari (host/port/username/password/fromAddress)
- `MailAccountService`: create()'de smtpPassword zorunlu + `aesEncryptor.encrypt()`; update()'de smtpPassword null/bos ise mevcut sifreli deger korunur (admin UX); delete/update sonrasi `mailSenderFactory.evict(id)`
- `TenantMailSenderFactory`: `ConcurrentHashMap<Long, JavaMailSender>` cache (mailAccountId key), decrypt + SSL/STARTTLS port otomasyonu, 10sn timeout
- `IMailAccountService.getAllActive()` + `/mail-accounts/active` endpoint — form picker UI icin aktif hesap listesi
- `MailAccountRepository.findAllByActiveTrue()` — active=true filtresi
- Response DTO `DtoMailAccountResponse`: `smtpPassword` ASLA donmez
- `FormMapper`: `senderMailAccountName` + `senderFromAddress` read-only alanlar entity'den cekilir (UI display)
- Migration: `db-migration-mail-form-v2.sql` — pre-v1 state'den v2 target'a tek seferde (v1 SQL hic uygulanmamisti)

### Dosyalar

**Yeni:**
- `src/main/resources/db-migration-mail-form-v2.sql` — tek birleşik migration
- `docs/MAIL_FORM_V2_GUIDE.md` — uçtan uca CURL rehberi (AES setup + 7 adım akışı + password preservation)

**Geri getirilen (v1'de silinmişti):**
- `src/main/java/com/cms/util/AesEncryptor.java`

**Yeniden yazılan:**
- Entity: `MailAccount.java` (envProfileKey → host/port/username/password/fromAddress + active, is_default yok)
- DTO: `DtoMailAccountRequest.java` (@Email, @Min/@Max validation), `DtoMailAccountResponse.java` (smtpPassword asla dönmez), `DtoFormDefinition.java` (senderProfileKey → senderMailAccountName + senderFromAddress)
- Mapper: `MailAccountMapper.java` (smtpPassword ignore — service encrypt), `FormMapper.java` (senderMailAccount.id/name/fromAddress source)
- Service: `MailAccountService.java` (AES + evict), `MailTestService.java` (account.fromAddress direkt), `EmailQueueService.java` (account.fromAddress), `FormDefinitionService.validateSender()` (sadece active + recipient valid check), `TenantMailSenderFactory.java` (mailAccountId cache + AES decrypt)
- Controller: `MailAccountController.java` (`/available-profiles` silindi, `/active` eklendi), `IMailAccountController.java`
- Repository: `MailAccountRepository.java` (`findAllByActiveTrue()` eklendi, `findByEnvProfileKey` silindi)

**Silinen:**
- `src/main/java/com/cms/config/mail/EnvMailProfileResolver.java` (+ boş `config/mail/` klasörü)
- `src/main/java/com/cms/dto/DtoAvailableProfile.java`
- `src/main/resources/db-migration-mail-form-v1.sql` (hiç uygulanmamıştı)
- `docs/MAIL_FORM_V1_GUIDE.md`

**Güncellenen (v2 javadoc + küçük ayarlar):**
- `DtoFormDefinitionIU.java`, `FormDefinition.java` javadoc'ları
- `FormSubmissionService.java` (EnvMailProfileResolver bağımlılığı temizlendi)
- `application.properties` — `aes.secret-key=${AES_SECRET_KEY:12345...}` geri eklendi

**DevOps:**
- `.env`, `.env.local`, `.env.remote` — tüm `MAIL_*` bloklar → tek `AES_SECRET_KEY`
- `k8s/1-secret.template.yaml` — 15 `MAIL_*_B64` placeholder → tek `AES_SECRET_KEY_B64`
- `k8s/1-secret.local.yaml` — `AES_SECRET_KEY` eklendi (32 char base64)
- `k8s/1-configmap.yaml` — mail comment v2 açıklamasına güncellendi
- `.github/workflows/deploy.yml` — 15+ `MAIL_*_B64` export → tek `AES_SECRET_KEY_B64` export + docs

### Breaking Changes
- ⚠️ `form_definitions` **TRUNCATE CASCADE** (mevcut formlar + submission'lar silinir)
- ⚠️ `mail_accounts.is_default` kolonu silinir — uygulama varsayilan hesap konseptiyle kodlanmissa kirilir
- ⚠️ `MailAccount.envProfileKey` → SMTP kolonlari geri geldi; v1 fork'u olan baska ortam varsa uyumsuz
- ⚠️ Tüm `MAIL_{TENANT}_{PROFILE}_*` ENV'leri artik OKUNMUYOR — hepsi silinmeli (aksi takdirde sadece boşa alan)
- ⚠️ GitHub Secrets'tan `MAIL_*` keys silinebilir; `AES_SECRET_KEY` secret'i eklenmeli (32 ASCII karakter)
- ⚠️ `GET /api/v1/mail-accounts/available-profiles` endpoint **silindi**; panel bunu çağırıyorsa güncellenmeli
- ⚠️ `GET /api/v1/mail-accounts/active` endpoint eklendi (form picker için)
- ⚠️ `DtoMailAccountRequest` artik SMTP alanlarini bekler (`envProfileKey` yok)
- ⚠️ Pre-v1 veya v1 ortaminda `aes.secret-key` ENV'i silinmisti — geri eklenmeli

### Deployment
1. GitHub Secrets'a `AES_SECRET_KEY` ekle (32 ASCII karakter, yeni üret: `openssl rand -base64 32 | cut -c1-32`)
2. Eski `MAIL_*` secret'ları silinebilir (artık kullanılmıyor)
3. `.env.remote`'a AES_SECRET_KEY gir (prod değeri)
4. Migration her tenant DB'sinde ayrı çalıştır:
   ```bash
   psql -d elly_basedb  -f src/main/resources/db-migration-mail-form-v2.sql
   psql -d elly_tenant1 -f src/main/resources/db-migration-mail-form-v2.sql
   psql -d elly_tenant2 -f src/main/resources/db-migration-mail-form-v2.sql
   ```
5. Deploy sonrası panel'den `POST /mail-accounts` ile hesap ekle → `verify` et → form oluşturmada seç

### Detay Rehber
- **Uçtan uca CURL:** `docs/MAIL_FORM_V2_GUIDE.md`
- **v3 yol haritası:** `.claude/agent-memory/team-lead/v2-mail-form-roadmap.md`
- **v2 karar gerekçesi:** Kullanıcı geri bildirimi — "gönderim yapacak mail bilgilerini host,port,username,password db'de tutulsun birden fazla olabilir"

---

## [2026-04-19] Mail+Form v1 — ENV-based SMTP Profil + Form Notification
> ⚠️ **v2'de geri alındı (2026-04-21).** Form-level sender/recipient pattern'i korundu, ama ENV-based kredensiyel yaklaşımı DB + AES ile değiştirildi. Bu giriş tarihsel referans için tutuluyor — v1 migration SQL hiç uygulanmadığı için TRUNCATE adımı zaten başlanmamıştı.
**Tip:** 🆕 Özellik + 🔒 Güvenlik + 💥 Breaking | **Boyut:** Büyük

### Yapılanlar
- **SMTP kredansialleri DB'den tamamen ENV'e taşındı** — AES şifreleme ihtiyacı kalktı, `AesEncryptor.java` ve `aes.secret-key` kaldırıldı
- **Tenant başına N adet adlandırılmış profil** — `MAIL_{TENANT}_{PROFILE}_{HOST|PORT|USERNAME|PASSWORD|FROM}` ENV konvansiyonu (hiçbir default yok, 5 alan zorunlu)
- `EnvMailProfileResolver` — startup'ta ENV'i tarayıp `{tenant → profileMap}` oluşturur, `incomplete` sayısını log'lar
- `GET /api/v1/mail-accounts/available-profiles` — Admin'in ENV'deki profilleri görüp seçebildiği endpoint
- `MailAccount` entity sadeleşti: `name` + `envProfileKey` (kredansial, `smtp_*`, `from_address`, `is_default` tamamen silindi)
- `FormDefinition` artık iki alan zorunlu tutar: `senderMailAccountId` (FROM) + `recipientEmail` (TO). İsteğe bağlı: `notificationSubject`, `notificationEnabled`
- v1 sabit template: `templates/emails/form-notification.html` (Thymeleaf, responsive inline CSS, payload tablosu)
- `FormSubmissionService` submit sonrası `triggerNotification()` çağırır → `EmailRequest(mailAccountId, to=recipientEmail, templateName="form-notification", dynamicData)` → mevcut RabbitMQ kuyruğuna düşer
- Mail gönderim hatası submission'ı durdurmaz (try-catch); `EmailLog` üzerinden durum takibi yapılır
- Migration: `db-migration-mail-form-v1.sql` — `TRUNCATE mail_accounts + form_definitions CASCADE`, `DROP` legacy kolonlar, `ADD` yeni kolonlar + FK + unique index

### Dosyalar

**Yeni:**
- `src/main/java/com/cms/config/EnvMailProfileResolver.java`
- `src/main/resources/templates/emails/form-notification.html`
- `src/main/resources/db-migration-mail-form-v1.sql`
- `docs/MAIL_FORM_V1_GUIDE.md` — uçtan uca CURL rehberi
- `.claude/agent-memory/team-lead/v2-mail-form-roadmap.md` — v2 plan (multi-recipient, form-bazlı template, runtime refresh, bounce, rate limiting, CAPTCHA)

**Güncellenen:**
- Entity: `MailAccount.java`, `FormDefinition.java`
- DTO: `DtoMailAccount.java`, `DtoMailAccountIU.java`, `DtoFormDefinition.java`, `DtoFormDefinitionIU.java`, `DtoEmailProfile.java` (yeni)
- Mapper: `MailAccountMapper.java`, `FormMapper.java`
- Service: `MailAccountService.java`, `FormDefinitionService.java`, `FormSubmissionService.java`
- Controller: `MailAccountController.java` + `IMailAccountController.java`, `FormController.java`
- Config: `TenantMailSenderFactory.java` (envProfileKey'den alır), `application.properties` (aes.secret-key silindi)
- DevOps: `k8s/1-secret.template.yaml`, `k8s/1-configmap.yaml`, `.github/workflows/deploy.yml`
- ENV: `.env`, `.env.local`, `.env.remote`
- Bootstrap: `EllyApplication.java` (MailSenderAutoConfiguration zaten exclude)

**Silinen:**
- `src/main/java/com/cms/util/AesEncryptor.java`

### Breaking Changes
- ⚠️ `mail_accounts` tablosu **TRUNCATE** edilir — mevcut SMTP kayıtları kaybolur (migration'dan önce yedek al)
- ⚠️ `form_definitions` tablosu **TRUNCATE** edilir — mevcut formlar kaybolur
- ⚠️ `MailAccount` artık `smtp_host/smtp_port/smtp_username/smtp_password/from_address/is_default` içermiyor; yerine `env_profile_key` var
- ⚠️ `FormDefinition.mailAccountId` → `senderMailAccountId` (ZORUNLU), yeni alan: `recipientEmail` (ZORUNLU)
- ⚠️ `EmailRequest.mailAccountId` artık **zorunlu** (tenant'ın varsayılan hesabı diye bir şey yok)
- ⚠️ `AES_SECRET_KEY` ENV variable'ı artık kullanılmıyor — K8s Secret + GitHub Secret'lerden kaldırılabilir
- ⚠️ Legacy `MAIL_HOST/MAIL_PORT/MAIL_USERNAME/MAIL_PASSWORD/MAIL_SMTP_AUTH/MAIL_SMTP_STARTTLS` artık kullanılmıyor — sadece `MAIL_{TENANT}_{PROFILE}_*` profilleri geçerli

### Deployment
1. GitHub Secrets'a 5 profil × tenant adedi × 5 alan ekle (örn: `MAIL_TENANT1_SUPPORT_HOST`, ...)
2. `k8s/1-secret.template.yaml` placeholder'ları hazır
3. `.github/workflows/deploy.yml`'de base64 export blokları eklendi
4. Deploy sonrası `envsubst` ile K8s Secret dolar, pod env'den okur
5. Migration her tenant DB'sinde ayrı ayrı çalıştırılır

### Detay Rehber
- **Uçtan uca CURL:** `docs/MAIL_FORM_V1_GUIDE.md`
- **v2 roadmap:** `.claude/agent-memory/team-lead/v2-mail-form-roadmap.md`

---

## [2026-04-12] Tenant-Based Gmail SMTP Mail Gönderimi
**Tip:** 🆕 Özellik + 🐛 Bugfix | **Boyut:** Orta

### Yapılanlar
- Spring Mail auto-config (`MailSenderAutoConfiguration`) exclude edildi — pod crash root cause çözüldü
- `spring.mail.*` property'leri tamamen kaldırıldı — mail gönderimi artık 100% DB-based (MailAccount)
- RabbitMQ retry queue (30sn TTL gecikme) eklendi — tight-loop retry önlendi
- `TenantMailSenderFactory`: Gmail SSL/TLS port otomasyonu + 10sn connection timeout eklendi
- `POST /api/v1/mail-accounts/{id}/verify` endpoint'i eklendi — mail göndermeden SMTP doğrulaması

### Dosyalar
- Güncellenen: EllyApplication.java, application.properties, RabbitMQConfig.java, TenantMailSenderFactory.java, EmailQueueService.java, MailAccountService.java, MailAccountController.java, IMailAccountService.java, IMailAccountController.java

### Konfigürasyon
- Gmail: smtp.gmail.com:587 (STARTTLS) | Google App Password gerekli (2FA açık olmalı)
- Her tenant panelden kendi mail hesabını ekler → `mail_accounts` tablosu (AES şifreli)

### Breaking Changes
- `spring.mail.*` env variable'ları artık kullanılmıyor (MAIL_HOST, MAIL_PORT, MAIL_USERNAME, MAIL_PASSWORD)
- RabbitMQ'da `email-retry-queue` ve `email-retry-exchange` yeni oluşacak

### Detay Dosyası
- `.claude/agent-memory/team-lead/tenant-mail-smtp.md`

---

## [2026-04-10] RBAC Permission System
**Tip:** 🔒 Güvenlik | **Boyut:** Büyük

### Yapılanlar
- **User** → ManyToMany → **Role** → ManyToMany → **Permission** yapısı
- Spring Security `@EnableMethodSecurity` + `@PreAuthorize` ile method-level authorization
- Tüm 16 controller'a permission kontrolü eklendi
- 4 varsayılan rol (SUPER_ADMIN, ADMIN, EDITOR, VIEWER) + 40+ permission
- DataInitializer ile otomatik seed
- Rol yönetim API'si: /api/v1/roles

### Dosyalar
- Entity: Permission.java, Role.java, User.java (roles eklendi)
- Config: PermissionConstants.java, SecurityConfig.java, CustomUserDetailsService.java, DataInitializer.java
- Service: IRoleService.java, RoleService.java
- Controller: IRoleController.java, RoleController.java
- Exception: GlobalExceptionHandler.java (403 handler)

### Breaking Changes
- Tüm API'ler artık JWT + permission gerektirir (eskiden permitAll)
- Public endpoint'ler: /api/v1/auth/**, /oauth2/**, /swagger-ui/**, /actuator/**

---

## [2026-04-10] User Auth Redis Cache Optimization
**Tip:** ⚡ Performans | **Boyut:** Orta

### Yapılanlar
- Her HTTP isteğindeki 3 SQL sorgusunu (users, roles/permissions, tenants) Redis cache ile elimine ettik
- `auth:user:{username}` key'inde 30 dk TTL ile cache
- Cache invalidation: login, refresh, profil güncelleme, şifre değişikliği, rol atama
- CachedUserDetails DTO + UserAuthCacheService (circular dependency önleme)

### Dosyalar
- Yeni: CachedUserDetails.java, UserAuthCacheService.java
- Güncellenen: JwtAuthenticationFilter.java, AuthService.java, UserService.java, RoleService.java

### Performans Etkisi
- Cache'li isteklerde ~189ms → ~50ms (3 SQL → 1 Redis GET)

---

## Değişiklik Kayıt Kuralları

> Bu dosya her orta/büyük geliştirmeden sonra GÜNCELLENMELİDİR.
> Format: Tarih, Tip, Boyut, Yapılanlar, Dosyalar, Breaking Changes

### Otomatik Tetikleme Kuralı
Aşağıdaki durumlardan herhangi birinde bu dosya güncellenmelidir:
1. **Yeni entity / tablo** eklenmesi
2. **Yeni servis / controller** eklenmesi
3. **Güvenlik yapılandırmasında** değişiklik
4. **Mimari değişiklik** (cache, filter, interceptor, vb.)
5. **API endpoint ekleme/silme/değişiklik** (breaking change)
6. **Performans optimizasyonu**
7. **3+ dosyayı etkileyen** herhangi bir geliştirme
