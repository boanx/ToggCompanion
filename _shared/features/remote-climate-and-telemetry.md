---
type: reference
description: "TVA gRPC remote climate wire spec, Smart Access master-key hardware isolation & BLE fixes, and Cloud vs BLE telemetry inventory"
status: verified
---

# Uzaktan İklimlendirme (TVA gRPC), Dijital Anahtar Bağlantı Düzeltmeleri ve Telemetri Envanteri

## 1. Uzaktan İklimlendirme (`tr.com.togg.tva.remotecontrol.gRpcRemoteControlService`)

Trumore 2.1.25/2.1.26 AOT (`libapp.so`) incelemesiyle doğrulanan uzaktan iklimlendirme protokolü REST veya BLE üzerinden değil, `TVA_HOST_URL` (`tva-api.togg.cloud`) üzerinde **TLS + HTTP/2 (`ALPN h2`) port `9443`** üzerinden standart 5 bayt uzunluk-önekli (`[0x00, uint32_be(len), protobuf]`) gRPC çerçeveleriyle çalışır:

- **Durum Okuma (Server-Streaming RPC):** `POST https://tva-api.togg.cloud:9443/tr.com.togg.tva.remotecontrol.gRpcRemoteControlService/GetClimateControlStatus`
  - İstek (`GetClimateControlRequest`): `string vin = 1;` (`0x0a`).
  - Yanıt (`ClimateControlStatusResponse`): `HvacInfo hvac_info = 1;` (`0x0a`). Sunucu ilk durumu gönderdikten sonra akışı açık tuttuğu için `TvaClimateGrpcClient` ilk tam çerçeveyi okuduktan sonra akışı temiz biçimde kapatır.
- **Komut Gönderme (Unary RPC):** `POST https://tva-api.togg.cloud:9443/tr.com.togg.tva.remotecontrol.gRpcRemoteControlService/SendClimateControlCommand`
  - İstek (`ClimateControlCommandRequest`): `string vin = 1;` (`0x0a`), `HvacInfo hvac_info = 2;` (`0x12`).
  - Alt mesaj (`HvacInfo`):
    - `bool activate = 1;` (`0x08` + açık `0x01` veya `0x00`; Dart `GeneratedMessage` açık alan varlığı kullandığından kapatma komutunda da `0x08 0x00` yazılır).
    - `google.protobuf.FloatValue main_temperature = 2;` (`0x12`, uzunluk `0x05`, iç `FloatValue.value` etiketi `0x0d` + 4 bayt IEEE-754 little-endian `float`).
  - Yanıt (`CommandResponse`): `command_request_id = 1`, `command_status = 2`, `command_response_code = 3`, `command_response_payload = 4`.
- **Sınırlar ve Dürüstlük Kuralları:**
  - Sıcaklık aralığı `16.0°C – 30.0°C` (`0.5°C` adım), çalışma süresi **15 dakika**.
  - Komut kabulünden sonra `GetClimateControlStatus` geri okuması yapılır: araç hemen etkinleşmişse `onSuccess`, uyku modundaki aracın uyanması bekleniyorsa `onAccepted` (1–2 dk bilgi mesajıyla) döner.
  - `HvacInfo` şemasında buğu çözme (`defrost`) alanı bulunmadığından `btn_defrost` ve `ACTION_DEFROST` sahte başarı üretmez; protokolde bulunmadığını açıkça bildirir.

## 2. Dijital Anahtar: Neden Aynı Kullanıcı Adıyla Master Anahtar Kopyalanamaz ve BLE Düzeltmeleri

### Master Anahtarın Donanım İzolasyonu (`AndroidKeyStore` + UID Sınırı)
1. Orijinal Trumore uygulaması EC `secp256r1` (`P-256`) anahtar çiftini donanım destekli `AndroidKeyStore` (TEE / StrongBox) içinde `"trumore_key_" + truId + "_" + vin` takma adıyla üretir.
2. Android işletim sistemi donanım tabanlı özel anahtarların dışarı aktarılmasını (`PrivateKey.getEncoded() == null`) engeller ve her anahtarı üreten uygulamanın imzalı paket/UID sınırına (`com.togg.toggmobile` ≠ `com.togg.companion`) kilitler.
3. Aynı araç sahibi Togg ID kullanıcı adıyla ikinci bir telefonda veya Togg Companion içinde giriş yapmak aynı `truId` kimliğini verir; ancak araçtaki SAM modülünün bildiği `phonePublicKey` değerine karşılık gelen özel anahtarı vermez.
4. Aynı sahip hesabıyla yeni anahtar kaydetmek (`ClaimCarToUser`) `overwritePhoneRelation=false` iken `OWNER_PHONE_CONFLICT` ile reddedilir; `overwritePhoneRelation=true` yapılması ise birincil telefondaki Trumore dijital anahtarını iptal eder. Bu nedenle Trumore anahtarını koruyan doğru mimari **Paylaşılan Anahtar (`isOwner=false`, ayrı guest hesabı + `PhoneKey`)** akışıdır.

### Çözülen 3 BLE Bağlantı Hatası
1. **Çift GATT Karakteristiği Ayrımı (`f0002413` vs `f0002415`):**
   - `f0002413-0451-4000-b000-000000000000` oturum ve komut kanalıdır (`0x10..0x13`, `0x21..0x23`, `0x27`).
   - `f0002415-0451-4000-b000-000000000000` durum kanalıdır (`0x14` `REQUEST_SAM_APP_STATUS` istek/ACK yazmaları ve `0x26` `SAM_APP_STATUS_MSG` bildirimleri).
   - `VehicleBleManager` artık `0x14` yazmalarını yazılabilir `2415` karakteristiğine yönlendirir, tek-uçuşlu (`QueuedWrite`) GATT sırasını korur ve her iki kanal da `NOTIFY` desteklediğinde `2415` üzerindeki yinelenen oturum yansımalarını filtreler.
2. **Sertifika ACK Sonrası Tekrarlanan `FIRST_PACK_WAITING` Kurtarması (`SmartAccessSession`):**
   - Canlı araç kayıtlarında (`certificate-ack-diagnostics.txt`) SAM, 247 baytlık sertifikayı `PACK_COMPLETE (0, 0)` ile onayladıktan ~96 ms sonra ikinci kez `REQUEST_USER_CERTIFICATE` `FIRST_PACK_WAITING` gönderebilmektedir. Orijinal Trumore `0x2295404` davranışıyla uyumlu olarak `SmartAccessSession` artık oturum henüz `ready` olmadan gelen bu isteğe sertifikayı yeniden gönderir (el sıkışma başına en fazla 3 gönderimle sınırlı).
3. **Bağlantı Anında Otomatik Yetkilendirme ve Çevrimdışı Guest Sertifikası:**
   - `SmartAccessAccountStorage.getStoredSubject()` kısa ömürlü OAuth JWT süresi dolmuş olsa bile yerel şifreli depodaki geçerli 247 baytlık `SmartAccessCertificate` kaydını çevrimdışı (ör. kapalı otoparkta) kullanıma açar.
   - `VehicleBleManager`, CCCD abonelikleri tamamlanıp `TRANSPORT_READY` durumuna geçildiğinde geçerli önbellek sertifikası varsa beklemeksizin `AUTO_AUTH_ON_CONNECT` ile el sıkışmayı başlatır.
4. **25 Aralık 2026 Canlı T10F El Sıkışma Düzeltmeleri (`v1.5.2`):**
   - Önbellekli SAM anahtarı varken `[0x10, PACK_COMPLETE (2), 0, 1]` gönderimi T10F SAM donanım yazılımını sertifika sıfırlama döngüsüne soktuğu için `SmartAccessSession` artık başlangıçta ve sertifika sonrasında her zaman `FIRST_PACK_WAITING (0, 1)` gönderir; sabitlenmiş anahtarla gelen `0x21` eşleşmesi veya doğrudan `0x27` akışı güvenli biçimde doğrulanır.
   - Uçuşta çakışan yinelenen `0x10`/`0x11` `FIRST_PACK_WAITING` istekleri, zaten gönderilmiş bloğun yinelenen `PRE_PACK_RECEIVED` onayı, `0x11`/`0x12` sıfır uzunluklu `PACK_COMPLETE` onayları ve `ownNonce` (`0x27`) sonrası zararsız onaylar oturumu kesmeden işlenir; `0x26` durum bildirimleri için ayrı `statusIncoming` birleştirici kullanılır ve `VehicleBleManager.sessionFailure` hassas olmayan yerel hata nedenini `SESSION_ERROR` satırına yazar.
5. **25 Aralık 2026 Sertifika Sonrası `0x10` Döngüsü ve Sabit İmza (`v1.5.3`):**
   - Canlı `v1.5.2` günlüğü (`ToggCompanion_(2)-7ivbsd.log`), `PACK_COMPLETE (0, 0)` sonrasında hemen gönderilen `[0x10, FIRST, 0, 1]` paketinin her bağlantıda SAM'i sertifika başına döndürdüğünü gösterdi. `onRequest(PACK_COMPLETE)` artık anlık `0x10` göndermez; `start(false)` yolu da `awaitingCarKey = true` ayarlar ve yalnızca 1.5 saniyelik tam sessizlik durumunda oturum başına tek seferlik `POST_CERT_IDLE_NUDGE` gönderilir.
   - `SmartAccessCertificate.toDiagnosticSummary()` hassas olmayan meta veriyi (`v/owner/perms/fromMs/untilMs/f/u/mode`) loglara ekler. `:app` ve `:wear` debug derlemeleri sabit `gradle/debug.keystore` dosyasını paylaşarak kaldırmadan güncelleme sağlar.

## 3. Bulut (`VehicleInfo` + gRPC) ve BLE (`SAM_APP_STATUS_MSG`) Telemetri Envanteri

| Veri Alanı | Bulut (`VehicleInfo` / gRPC) | BLE (`SAM_APP_STATUS_MSG`, 85B imzalı) | Companion Karşılığı |
|---|---|---|---|
| **Tekil Açık Camlar (Sol Ön, Sağ Ön, Sol Arka, Sağ Arka)** | Sağlanmıyor | **Var** (`RawStatus` bayt `8..11`) | `windowOpenFL/FR/RL/RR`, `getOpenWindowsSummary()`, Güvenlik sekmesi + Ana Sayfa uyarı kartı |
| **Tekil Kapılar (4 Kapı) & Bagaj** | Sağlanmıyor | **Var** (`RawStatus` bayt `3..7`) | `doorOpenFL/FR/RL/RR`, `trunkOpen` |
| **Merkezi Kilit & 10-Durumlu Güç Modu (`SLEEP`/`AWAKE`/`ON`/`DRIVING`)** | Kısmi (`vehicleStatus`) | **Var** (`lockState` bayt `2`, `vehStat` bayt `14`) | `isLocked`, `isReadyToDrive`, `blePowerState` |
| **Yakınlık & Yetki Kapıları (Menzil, Başlatma, Bagaj/Cam Menzili)** | Yok | **Var** (`canStart`, `isInRange`, `canETGOpen`, `canWindowOpenClose`) | `bleInRange`, `bleCanStart`, `bleCanTrunkOpen`, `bleCanWindowControl` |
| **Dış Ortam & Kabin İçi Sıcaklığı** | **Var** (`odometerStatus.odometerStatusContent.{outsideTemp,insideTemp}`) | Yok | `outdoorTempCelsius`, `cabinTempCelsius` (eksikse `Double.NaN` → `—`, sahte `22.0°C`/`17.5°C` üretilmez) |
| **Uzaktan Klima Durumu & Hedef Derece** | **Var** (gRPC `GetClimateControlStatus` `HvacInfo`) | Yok | `isClimateActive`, `targetHvacCelsius` |
| **HV Batarya Sıcaklığı & Çevrim Sayısı** | **Var** (`battery.content.{temperature,cycle}`) | Yok | `batteryTempCelsius`, `batteryCycleCount` (`page_battery`) |
| **4 Teker TPMS Basınç, Sıcaklık & Sensör Hata Durumu** | **Var** (`tirePressure`, `tireTemperature`, `tirePressureSensors` 4 teker) | Yok | `402.8` SNA/Kelvin koruması (`UNKNOWN_TIRE_TEMP`), `NO_FAILURE`-güvenli 4 teker `tpmsSensorOk` |
| **Fren / Motor Uyarısı & Çocuk Varlığı (`cpdInfo`)** | **Var** (`breakWarning`, `engineWarning`, `cpdInfo.{cpd1,cpd2}`) | Yok | `brakeWarning`, `engineWarning`, `cpdDetected` + Ana Sayfa uyarı kartı |
| **Plaka (`plateNumber`), Model, Yıl, Renk, OTA Sürümü** | **Var** (`plateNumber`, `model`, `year`, `color`, `versionInfo.version`) | Yok | `plate`, `vehicleModel`, `vehicleYear`, `vehicleColor`, `firmwareVersion` |
