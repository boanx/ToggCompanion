# Togg T10F Asistan & Saat (ToggCompanion)

Samsung telefonlar ve Samsung Galaxy Watch (Wear OS 3/4/5) akıllı saatler için Togg T10F araçlarına özel geliştirilmiş hafif, batarya dostu ve AMOLED siyah temalı yerel yardımcı ekosistem.

## Güncel durum — 25 Aralık 2026 (v1.5.3)

Telefon sürümü **1.5.3** (`versionCode 11`), saat sürümü **1.5.3** (`versionCode 3`). Güncel depo şunları içerir:

- **v1.5.3 Sertifika Sonrası `0x10` Döngü Düzeltmesi ve Sabit CI İmza Anahtarı:**
  - **Sertifika sonrası `0x10` sıfırlama döngüsü kaldırıldı ([`SmartAccessSession`](app/src/main/java/com/togg/companion/core/SmartAccessSession.java)):** `onRequest(PACK_COMPLETE)` artık sertifika onayı sonrası hemen `[0x10, FIRST, 0, 1]` göndererek SAM modülünü sıfırlamaz; `start(false)` yolu da `awaitingCarKey = true` ayarlayarak doğrudan `0x21` yanıtını kabul eder. SAM 1.5 saniye sessiz kalırsa [`VehicleBleManager`](app/src/main/java/com/togg/companion/core/VehicleBleManager.java) oturum başına tek seferlik `POST_CERT_IDLE_NUDGE` gönderir ve hassas olmayan `toDiagnosticSummary()` meta verisini (`v/owner/perms/fromMs/untilMs/f/u/mode`) loglar.
  - **Sabit `gradle/debug.keystore`:** Telefon (`:app`) ve saat (`:wear`) debug derlemeleri artık her CI çalıştırmasında aynı imza anahtarını kullanır; sonraki sürümler verileri silmeden üzerine güncellenebilir.
- **v1.5.2 Canlı T10F Smart Access BLE El Sıkışma Düzeltmeleri:**
  - **Uçuşta çakışan `0x10`/`0x11` istekleri ve çift `PRE_PACK_RECEIVED` ([`SmartAccessSession`](app/src/main/java/com/togg/companion/core/SmartAccessSession.java)):** `0x21` sertifika veya `0x22` challenge yanıtı yoldayken gelen yinelenen `FIRST_PACK_WAITING` istekleri ve zaten gönderilmiş blok için tekrarlanan `PRE_PACK_RECEIVED` onayları artık oturumu kesmez; `0x11`/`0x12` için sıfır uzunluklu `PACK_COMPLETE` onayları ve `ownNonce` (`0x27`) sonrası zararsız onaylar kabul edilir.
  - **Önbellekli SAM anahtarı başlatması & ayrı durum birleştirici:** Başlangıç ve sertifika sonrası istekler her zaman `FIRST_PACK_WAITING (0, 1)` kullanır (canlı T10F SAM'in `PACK_COMPLETE (2, 0, 1)` sonrasında sertifika döngüsüne girmesi önlendi); `0x26` durum akışı için ayrı `statusIncoming` birleştirici eklendi ve `VehicleBleManager.sessionFailure` hassas olmayan yerel hata nedenini `SESSION_ERROR` kaydına ekler.
- **v1.5.1 Paylaşılan Anahtar Tarih, İklim JWT ve Bluetooth İzleme Düzeltmeleri:**
  - **Smart Access sertifika geçerlilik penceresi ([`SmartAccessCertificate`](app/src/main/java/com/togg/companion/core/SmartAccessCertificate.java)):** `validFrom`/`validUntil` çifti artık tutarlı çoklu 6 bayt kodlama (birincil `HM_DM_YLE`, `MH_DM_YLE`, `HM_MD_YLE`, `YBE`/`YLE`, 2 haneli yıl, 48 bit epoch) ve sıfır başlangıç sentinel'i ile doğrulanır; `isActiveAt()` yerel saat (`UTC+3`) başlangıç farkını bitiş tarihini uzatmadan tolere eder ve hata durumunda yalnız hassas olmayan sayısal bayt özeti yazar.
  - **Uzaktan İklimlendirme JWT yarışı ([`TvaClimateGrpcClient`](app/src/main/java/com/togg/companion/data/remote/TvaClimateGrpcClient.java)):** Süresi dolmuş/dolmak üzere olan JWT'ler gRPC çağrısından önce yenilenir; `PERMISSION_DENIED` (`grpc-status: 7`) / `403` yanıtında başka bir istemci token'ı eşzamanlı döndürdüyse bir kez otomatik yeniden denenir.
  - **Bluetooth `"Sürüş Aktif"` yeniden denemesi ([`DriveWatchSyncJobService`](app/src/main/java/com/togg/companion/service/DriveWatchSyncJobService.java)):** Tek iş parçacıklı sıralama, üretim sayacı (`LATEST_GEN`), Android `setOverrideDeadline`/`setRequiredNetworkType` düzeltmesi, geçici `IOException` için satır içi yeniden deneme ve Bluetooth kaynaklı zaman aşımlarında gecikmeli `8207` işi eklendi.
- **v1.5.0 Bulut ABRP Eşitlemesi ve "Sürüş Aktif" Modu:**
  - **Bulut ABRP Telemetri Gönderimi (`0006_cloud_abrp_and_drive_watch.sql` + `backend/src/integrations/abrp-sender.ts`):** `abrp_config` tablosu ve kimlik doğrulamalı `POST/DELETE /api/v1/abrp` ile `POST /api/v1/abrp/send-now` uç noktaları sayesinde ABRP telemetri gönderimi (`api.iternio.com/1/tlm/send`) telefon ön plan servisinden Cloudflare Worker'a taşındı. Yalnız taze ve `vehicleMeasuredAtMs` ilerlemiş ölçümler gönderilir (manuel `"Şimdi Gönder"` hariç); `myTrip` tüketim kuralı, `0`/`null` odometre dışlaması ve ABRP hata izolasyonu korunur.
  - **Emekli telefon servisi ve izin temizliği:** `AbrpSyncService`, `AbrpSyncEngine`, `AbrpClient`, `AbrpActivity` ve `AbrpClientTest` kaldırıldı; `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC` ve `WAKE_LOCK` izinleri `AndroidManifest.xml`'den çıkarıldı.
  - **"Sürüş Aktif" (1 dk yoklama) & Araç Bluetooth İzlemesi:** Web Paneli, **Harita** (`DirectionsPage`), **Sürüşler** (`TripHistoryActivity`), ana sayfa hızlı komutu / kartı ve ana ekran widget'ındaki **"ABRP Senkronizasyonu"** düğmeleri **"Sürüş Aktif"** (`POST /api/v1/drive-watch`) ile değiştirildi. `CarBluetoothConnectionReceiver` yalnızca kullanıcının **Harita → Araç Bluetooth Cihazı Seç** penceresinde açıkça seçtiği eşleşmiş `MAC` adresine bağlandığında/ayrıldığında izleme modunu günceller. **Sürüş Aktif** (`fast_poll_until_ms`) yalnızca park dışı yoklama aralığını `5 dk → 1 dk` indirir; odometre artmadıkça `driving_state = 'DRIVING'` kaydı yapmaz. Manuel izleme `DRIVING → PARKED` onayında, 30 dk hareketsizlikte veya kapatıldığında otomatik `5 dk` aralığına döner.
- **v1.4.1 Ana Sayfa Kart ve Navigasyon Düzeltmeleri:**
  - **Kilometre kartı ortalama & eşit yükseklik:** `buildOdometerCompactCard()` ve **Sürüş** sekmesindeki `buildOdometerCard()` içindeki tüm metinler ortalandı (`Gravity.CENTER`, `156dp` yükseklik ve kardeş kartlarla uyumlu iç boşluk).
  - **Kart sıralama ve görünürlük (`HomeCardLayout`):** `renderHomeCards()` artık kayıtlı kart sırasını ve görünürlüğünü birebir uygular (`DEFAULT_ORDER = "battery,tires,odometer,drive,climate,12v,location,abrp"`, `DEFAULT_VISIBLE = "battery,tires,odometer,drive,climate,12v"`, `home_cards_catalog_v4` geçişi); `location` için hafif özet kartı ve özelleştirme penceresinde koyu `▲/▼` düğmeleri eklendi.
  - **Kapılar & Anahtar erişimi ve Geri tuşu:** Araç kartına **Lastikler ›** ve **Kapılar & Anahtar ›** hızlı geçiş düğmeleri eklendi; sistem Geri hareketi (`OnBackInvokedCallback` / `onBackPressed`) detay ve ikincil sekmelerden **Araç** ekranına döndürür.
- **v1.4.0 Sadeleştirilmiş Görsel Arayüz ve Uygulama İçi Bulut Kurulumu:**
  - **Uygulama içi Bulut Yolculuk Kurulumu (`TripHistoryActivity` + `POST/DELETE /api/v1/config`):** `0004_live_vehicle_config.sql` D1 tablosu ve kimlik doğrulamalı Worker uç noktaları sayesinde araç bağlantısı doğrudan uygulamadan yapılabilir (önceden doldurulmuş Worker adresi, `TRIP_API_TOKEN`, VIN ve telefonun ana oturumuyla çakışmayan izole `EXTRA_BACKEND_POLLER_ACCOUNT` Togg ID girişi). Sunucu, bilgileri kaydetmeden önce OAuth + `VehicleInfo` ile doğrular ve dönüşümlü `refresh_token` değerlerini güvenle günceller.
  - **Sadeleştirilmiş 4 sekmeli AMOLED görsel tasarım:** Ana ekran **Araç / İklim / Sürüş / Harita** sekmelerine indirgendi; `BatteryArcGaugeView` (240° SoC/menzil göstergesi), `ClimateDialView` (`16.0–30.0°C` etkileşimli termostat kadranı) ve `VehicleStatusVisualView` (üstten Fastback silüeti, lastik PSI etiketleri ve kapı/bagaj/cam vurguları) eklendi. Detay görünümlerine `"← Araç"` geri düğmeleri eklendi; Ayarlar (`dialog_settings.xml`), `DirectionsPage`, `SmartAccessSetupDialog`, `VehicleRouteDialog`, `OdometerExportActivity` ve yolculuk detay ekranı sade koyu cam tasarıma geçirildi.
- **v1.3.1 Hata Düzeltmeleri ve Yeni Özellikler:**
  - **Telemetri bütünlüğü & iklim durumu yarışı:** Eksik `lastChargeEnergyKwh`, `lowVoltage12vVolts`, `lastChargeTrip` ve `myTrip` değerleri için uydurma yedek sayılar kaldırıldı (`—` / `0`); `SecureTokenStorage` `Double.NaN` değerlerini güvenle saklar; REST `VehicleInfo` yanıtlarının canlı gRPC iklimlendirme durumunu sıfırlaması engellendi; tüketim birimleri `kWh/100 km` olarak düzeltildi; widget ve `WidgetRefreshJobService` taze koordinatları koruyup Wear OS senkronizasyonu yapar.
  - **Akıllı Cihazıma Aktar otomatik çözümleme:** `VehicleRouteDialog` içindeki **Hedefi önizle** düğmesi kaldırıldı; yapıştırma anında veya yazma duraklamasında (bağlantı/koordinat için 150 ms, adres için 650 ms) hedef otomatik çözümlenir.
  - **Ana sayfa, Hızlı Komutlar & Kısayollar:** **Kabin & İklimlendirme** kartı ana sayfa özelleştirmesine eklendi (`home_cards_catalog_v3` geçişiyle); **Rota Aktar** ve **Konum** hızlı komutları eklendi ve birleşik düzenleyici (uzun basma veya Ayarlar → **Hızlı Komut Butonlarını Düzenle**) bağlandı; uygulama kısayolları Kilit / Kilit Aç / Klima Başlat / Konum olarak güncellendi.
  - **Yolculuk Geçmişi Web Paneli Eşitliği (`TripHistoryActivity`):** Salt okunur **Son Araç Durumu** kartı (`status.latestVehicle` + **Haritada Aç**), `hvacSegmentLabels` zaman çizelgesi ve canlı LOOCV kalibrasyon dağılımı (`GET /api/v1/trips/:id`).
  - **Galaxy Watch (`:wear`) Güncellemesi:** **Uzaktan İklimlendirme** kartı (`climate_start` / `climate_stop`, telefon üzerinden bulut gRPC ile), onay iletişim kutulu **Bagaj** kontrolü (`trunk_open` / `trunk_close`), arka plan `Toast` ve kısmi JSON senkronizasyon düzeltmeleri, eksik koordinat koruması.
  - **Diyalog, Güvenlik & CI:** `SmartAccessSetupDialog` görünür hata mesajları ve `startActivityForResult`, ana Togg ID girişinde OAuth `state` doğrulaması, doğrulama hatasında açık kalan VIN/Ayarlar/Sunucu diyalogları, `OdometerExportActivity` koyu tema/inset düzeltmesi, `BootCompletedReceiver`, `gradlew` çalıştırma izni (`+x`) ve `backend/package-lock.json`.
- **Yolculuk Geçmişi ve Verimlilik (`backend/` + Android Salt Okunur İstemci):**
  - Bağımsız **Cloudflare Workers Free + D1 + Statik Türkçe Web Paneli** arka ucu (`* * * * *` tek Cron Trigger, parkta 5 dk / sürüşte 1 dk yoklama, D1 kira kilidi, son salt okunur araç durum şeridi [`0003_live_vehicle_snapshot.sql`], odometre deltası tabanlı `DRIVING`/`PARKED` tespiti ve `odo-seg-*` sürüş sentezi [`0005_live_trip_tracking.sql`], kümülatif `currentTrip` reddi, canlı kabin/dış sıcaklık kalibrasyonu, eğitim/değerlendirme sızıntısı olmayan LOOCV Ridge tüketim modeli ve `0–100` Çan Eğrisi / Ampirik Yüzdelik puanlama).
  - **PC Olmadan Bulut Otomasyonu (`.github/workflows/`):** `backend-ci-deploy.yml` her güncellemede backend testlerini çalıştırıp `CLOUDFLARE_API_TOKEN` Secret tanımlıysa D1 geçişlerini ve Worker'ı otomatik dağıtır; `android-ci-release.yml` ise telefon/saat testlerini + lint denetimini koşturup telefon ve saat APK'larını GitHub Actions / GitHub Releases üzerinden doğrudan telefona indirilebilir hale getirir.
  - Telefon uygulamasında (`TripHistoryActivity`) ve Web Panelinde aynı kimlik doğrulamalı salt okunur `GET /api/v1/trips` API'si üzerinden Türkçe yolculuk listesi ve detay ekranları. Bu özellik kapsamında Android uygulaması Trumore/TVA bulutunu sorgulamaz ve telefon oturumunu sunucuya aktarmaz.
- **Uzaktan İklimlendirme (TVA HTTP/2 gRPC):** `tva-api.togg.cloud:9443` üzerinde `GetClimateControlStatus` ve `SendClimateControlCommand` (`16.0°C–30.0°C`, `0.5°C` adım, başlat/durdur + geri okuma doğrulaması). Ayrıntılar: [Uzaktan İklimlendirme ve Telemetri Envanteri](_shared/features/remote-climate-and-telemetry.md).
- **Smart Access BLE Düzeltmeleri & Telemetri Genişletmesi:** `f0002413` / `f0002415` çift kanal yazma ayrımı, ardışık `FIRST_PACK_WAITING` kurtarma, çevrimdışı paylaşılan misafir sertifika desteği, BLE kapı/cam açıklık detayları ve bulut uyarı bayrakları (`brakeWarning`, `engineWarning`, `cpdDetected`, batarya sıcaklığı/döngü sayısı).
- **Önceki Temel Özellikler (v1.1–v1.2):** Doğrudan araca hedef/rota aktarımı (`navigation-api.togg.cloud`), ABRP 1 dakikalık canlı batarya/tüketim eşitlemesi, Ayarlar → Drive/SAF kilometre JSON aktarımı, şarj güç/durum ayrıştırması, düzeltilmiş yolculuk süresi (`hours*60 + minutes`), One UI widget harita anlık görüntüsü ve hassas verileri maskeleyen uygulama günlüğü.

> Tarihsel sürüm notları: [1.1 sürüm özeti](_shared/releases/release-1.1-2026-11-18.md) · [1.1 GitHub Release](https://github.com/boanx/ToggCompanion/releases/tag/v1.1-20261118) · [1.3 GitHub Release](https://github.com/boanx/ToggCompanion/releases/tag/v1.3-20261217). Kurulum ve doğrulama: [Kurulum ve doğrulama rehberi](_shared/setup-and-verification.md). Sistem haritası: [map/AGENTS.md](map/AGENTS.md).

---

## ⌚ FAZ 2: Samsung Galaxy Watch (Wear OS) Akıllı Saat Uygulaması

Samsung Galaxy Watch için sıfırdan tasarlanan minimal, saf AMOLED siyah zeminli ve dairesel ekran odaklı saat modülü.

### 🎯 Odaklanılan 4 Temel Bilgi:
1. **Yüksek Voltaj Batarya & Menzil:**
   - Batarya doluluk oranı (% SoC)
   - Kalan tahmini menzil (km)
   - Şarj durumu ve şarj gücü (⚡ kW)
2. **12V Destek Aküsü Seviyesi:**
   - 12V akü durumu (% SoC)
   - Normal (Yeşil) veya kritik %60 altı için acil uyarı (Kırmızı)
3. **Lastik Basınçları Durumu:**
   - Tek bakışta anlaşılır minimal özet: `Lastikler: Normal (36 PSI)` veya `Lastik: UYARI (Düşük Basınç)`
4. **Araç Konumu & Araca Yürü (Pusula):**
   - Son park yeri adresi (Örn: Kadıköy, İstanbul)
   - Saatin GPS'ine göre kuş uçuşu mesafe ve dinamik pusula/yön oku (Örn: `240 m Kuzeydoğu ↗️`)
   - **🗺️ Araca Yürü Butonu:** Tek dokunuşla saatte kurulu Google Haritalar yaya navigasyonunu başlatır.

### 🌟 Wear OS Özellikleri:
- **Wear OS Tile (Kutucuk / Hızlı Bakış):** Uygulama listesine girmeden saat kadranından sola kaydırınca doğrudan çıkan hızlı durum kutucuğu.
- **Dairesel AMOLED Tasarım:** Galaxy Watch yuvarlak ekranına tam oturan, pikselleri kapatarak pil tüketmeyen OLED siyah arayüz.
- **Companion Bluetooth Senkronizasyonu:** Saatte oturum veya token girmeye gerek kalmaz; telefonunuz Bluetooth üzerinden verileri arka planda aktarır.
- **🔄 Dokunmatik Senkronizasyon & Haptik Titreşim:** Saat üzerinden anında telefondan canlı veri talep edilebilir.

---

## Mimari ve Sistem Haritası (ICM)

- İletişim kanalları ve mühendislik kuralları: [Mimari İletişim Kanalları ve Değişmez Kurallar](_shared/architecture/channels-and-invariants.md)
- Etkileşimli Sistem Haritası: [map/AGENTS.md](map/AGENTS.md) (`map/objects/`, `map/processes/`, `map/effects/CONTEXT.md`)
- Paylaşılan Teknik Referanslar: [_shared/](_shared/CONTEXT.md)

---

## 📊 Yolculuk Geçmişi ve Verimlilik (`backend/` + Salt Okunur Android/Web İstemcisi)

`backend/` dizini, araçtan bağımsız çalışan **Cloudflare Workers Free + D1 + Statik Türkçe Web Paneli** mimarisini içerir. Yolculuk takibi kapsamında **ToggCompanion telefon uygulaması Trumore/TVA bulutunu sorgulamaz, telemetri toplamaz ve yolculuk verisi yüklemez**; yalnızca kimlik doğrulamalı `GET /api/v1/trips` ve `GET /api/v1/trips/:id` uç noktalarını web paneliyle aynı şema üzerinden görüntüler. Sunucu kurulumu için uygulamadan başlatılan izole Togg ID oturumu (`EXTRA_BACKEND_POLLER_ACCOUNT`, `&prompt=login`) yalnızca `POST /api/v1/config` üzerinden Worker'a aktarılır ve telefonun ana `SecureTokenStorage` oturumuna dokunmaz.

### 1. Yerel Kurulum ve Çalıştırma

Node.js **24+** (`node:sqlite` ve yerel TypeScript desteğiyle harici paket kurulumu gerektirmeden çalışır):

```powershell
cd backend

# 1) Sentetik senaryo ve model/puanlama birim testlerini çalıştırın
npm test

# 2) Bellek içi D1 + 16 sentetik yolculuk ile yerel web paneli ve API demosunu başlatın
#    İsteğe bağlı: .dev.vars.example dosyasını .dev.vars olarak kopyalayıp TRIP_API_TOKEN belirleyin
npm run demo
```

- **Web Paneli:** Tarayıcıdan `http://127.0.0.1:8787` adresini açıp konsolda üretilen (veya `.dev.vars` içindeki) `TRIP_API_TOKEN` değerini girin.
- **Cloudflare Wrangler + Yerel D1 ile Geliştirme (İsteğe Bağlı):**
  ```powershell
  cd backend
  npm install
  Copy-Item .dev.vars.example .dev.vars
  npx wrangler d1 migrations apply togg-trip-efficiency --local
  npx wrangler dev
  ```
- **Canlı Cloudflare Workers + PC Olmadan Uzaktan Erişim:**
  - Canlı dağıtım adresi: `https://togg-companion-trip-efficiency.ahmetyozyurt.workers.dev` (Cloudflare Workers Free, `TELEMETRY_PROVIDER = "live"`, D1 `togg-trip-efficiency` ve `0001_init.sql`–`0006_cloud_abrp_and_drive_watch.sql` geçişleriyle).
  - Web Paneli, kimlik doğrulamalı `GET /api/v1/trips` yanıtındaki `status.latestVehicle`, `status.driveWatch` ve `status.abrp` alanlarından **Son Araç Durumu** şeridini (Batarya `%`, Tahmini Menzil, Şarj Durumu, 12V Akü, Kilit, Odometre, Dış/Kabin Sıcaklığı, `ABRP Bulut` durumu ve Google Haritalar bağlantısı) ile **"Sürüş Aktif"** (`POST /api/v1/drive-watch`) düğmesini gösterir; araca komut göndermez.
  - Sunucu tarafı canlı salt okunur yoklama için araç kimlik bilgilerinizi **doğrudan uygulama içinden** (**Sürüş → Yolculuklar ve Bulut Kurulumu**: önceden doldurulmuş Worker adresi, `TRIP_API_TOKEN`, VIN ve izole Togg ID girişiyle `POST /api/v1/config` / `DELETE /api/v1/config`) *veya* **şifreli Cloudflare Worker Secrets** olarak tanımlayabilirsiniz (kod deposuna, günlüklere veya APK'ya eklenmez):
    - `TOGG_VIN`: 17 haneli araç şasi numarası
    - `TOGG_REFRESH_TOKEN`: Sunucuya özel bağımsız Togg ID `offline_access` yenileme anahtarı (uygulamadaki izole giriş, PC'de `cd backend; npm run setup:togg` veya Cloudflare Dashboard → *Workers & Pages → togg-companion-trip-efficiency → Settings → Variables and Secrets* üzerinden eklenebilir)
    - `TOGG_OWNER_ID` *(isteğe bağlı)*: Yalnız paylaşılan araçlar (`FriendVehicleInfo`) için
  - D1 içindeki `oauth_session_cache` (ve uygulama içi kurulumda `live_vehicle_config`) dönen `refresh_token` ve `access_token` değerlerini otomatik önbelleğe alır; bağlantı doğrulandıktan sonraki 1 dakika içinde ilk canlı araç yoklaması kendiliğinden başlar.
  - **GitHub Üzerinden PC'siz CI/CD ve APK İndirme:** GitHub depo ayarlarında *Settings → Secrets and variables → Actions* altına `CLOUDFLARE_API_TOKEN` eklendiğinde `main` dalındaki her değişiklik Worker + D1 güncellemesini otomatik yayınlar; `.github/workflows/android-ci-release.yml` ise `v*` etiketi veya **Actions → Run workflow** ile Phone + Wear APK'larını doğrudan telefonunuza indirilebilir Sürüm (Release) olarak üretir.
- **Android İstemci Ayarı:** Uygulamada **Sürüş** sekmesindeki **Yolculuk Geçmişi ve Verimlilik** (veya **Ayarlar → Yolculuklar ve Bulut Kurulumu**) ekranını açıp önceden doldurulmuş sunucu adresiyle birlikte `TRIP_API_TOKEN` erişim anahtarınızı ve VIN bilginizi girerek **Togg ID ile Bağla ve Başlat** (veya yalnızca okuma için **Yalnızca Sunucuya Bağlan**) seçeneğini kullanın.

### 2. Desteklenen Veri Kaynakları ve Doğrulama Sınırları

Alan bazlı kaynak dosya, anlam, birim ve boşluk denetimi [Yolculuk Geçmişi ve Verimlilik Veri Kaynağı Doğrulaması](_shared/features/trip-history-and-efficiency.md) belgesindedir:

- **Mevcut kodda doğrulanan alanlar:** Araç ölçüm zamanı (`TelemetryParser.java`, ms), sürüş/hazır durumu (`READY`/`DRIVE` vs `ON`/`ACCESSORY`; canlı REST `VehicleInfo` bu alanları atladığından Worker `0005_live_trip_tracking.sql` ile metre hassasiyetli odometre hareketini ve `CHRGMODE_STANDBY`/`STOPPED`/`COMPLETE`/`INACTIVE` şarj durumunu kullanır), `lastTripInfo` sayaçları (`currentTrip`, `lastChargeTrip`, `myTrip`), metre hassasiyetli odometre (`odometerValue`), dış sıcaklık (`°C`), kabin sıcaklığı (`°C`), batarya SoC/kapasite ve uzaktan iklimlendirme hedef sıcaklığı (`°C`) / aktiflik bayrağı (`HvacInfo`).
- **Mevcut kodda doğrulanamayan / eksik alanlar:** Tekil tamamlanmış yolculuk kimliği (`tripId`) veya kesin bitiş zamanı (canlı T10F yazılımında `lastTripInfo.currentTrip` de sıfırlanmayan kümülatif sayaç olarak gelebildiğinden `isPlausibleSingleTripSummary()` `> 800 km` / `> 960 dk` / `> 0.65 * odometre` değerlerini reddeder), sürüş içi `Auto` klima modu bayrağı ve gerçek fan kademesi (`fanSpeed`).
- **Sağlayıcı Ayrımı (`TelemetryProvider`):**
  - `TELEMETRY_PROVIDER="live"` (`LiveToggCloudTelemetryProvider` + `togg-cloud-parser.ts`): Yalnızca şifreli Worker Secrets veya uygulama içi D1 yapılandırmasıyla salt okunur `GET /info/api/v2/VehicleInfo` (veya `FriendVehicleInfo`) çağrısı yapar; araç komutu göndermez, eksik klima alanlarını `null` korur (gözlem kapsamı >= `0.60` ise kabin-dış sıcaklık farkıyla kalibrasyon yapar; kısa/düşük enerji çözünürlüklü sürüşleri `COARSE_ENERGY_RESOLUTION` / `"Kısa sürüş (enerji çözünürlüğü düşük)"` olarak bırakıp Ridge kalibrasyonundan dışlar).
  - `TELEMETRY_PROVIDER="synthetic"` (`D1SyntheticTelemetryProvider`): Yerel geliştirme, birim testleri ve demo sunucusu için sentetik armatürleri çalıştırır.
- **Tek Yuvalı / Kümülatif Özet Sınırı:** Veri kaynağı yalnızca son tamamlanan yolculuğu veya kümülatif sayaçları tutuyorsa, iki park yoklaması (5 dk) arasında tamamlanan birden fazla çok kısa sürüş `odo-seg-*` altında birleşebilir. Arka uç eksik yolculukları veya enerji tüketimini **asla uydurmaz**.

### 3. Cloudflare Free Katman Bütçesi ve Sınırları

| Kaynak | Cloudflare Ücretsiz Sınır | Bu Arka Ucun Gerçek Tüketimi |
|---|---|---|
| **Workers İstek + Cron** | `100.000` istek / gün | Tek `* * * * *` Cron = `1.440` tetikleme/gün (+ kullanıcı panel/uygulama okumaları) |
| **D1 Satır Okuma** | `5.000.000` satır / gün | Vadesi gelmemiş dakikalarda yalnız `1` `poller_state` satırı (~`1.440`–`15.000` satır/gün) |
| **D1 Satır Yazma** | `100.000` satır / gün | Park halinde `288` yazma/gün (5 dk'da bir), sürekli sürüşte en çok `1.440` yazma/gün |
| **Statik Web Paneli** | Workers Static Assets (`[assets]`) | Ücretsiz statik varlık sunumu; ücretli VM veya ek veritabanı gerektirmez |

### 4. Canlı Kabul Testi Prosedürü (Henüz Çalıştırılmadı)

Resmi sunucu tarafı salt okunur telemetri bağlantısı doğrulandığında uygulanacak fiziksel kabul testi (bu teslimatta **henüz gerçekleştirilmemiştir**):
1. Telefonu tamamen kapatın (uçak modu veya kapalı).
2. İki kısa sürüş tamamlayın; sürüşlerden birinde klimayı `Auto` modundan manuel `Fan 2` kademesine geçirin.
3. Bağımsız arka ucun D1 kayıtlarını araç içi yolculuk özetleriyle karşılaştırın ve olası zamanlama/alan farklarını raporlayın.

---


## Güncel saat teslimi

Son saat APK'sı 12 Ekim 2026 tarihli ayrı [Wear sürümündedir](https://github.com/boanx/ToggCompanion/releases/tag/v1.0-20261012-wear).
Güncel v1.3 telefon paketlemesinde saat APK'sı yeniden derlenmedi; güncel saat kaynaklarındaki değişiklikler eski saat APK'sında bulunmaz.
Saat `minSdk 30` ve telefonla aynı paket adı (`com.togg.companion`) + imza sertifikasını gerektirir. Kurulum ve eşitleme adımları
[Kurulum ve doğrulama rehberindedir](_shared/setup-and-verification.md). Fiziksel saat doğrulaması manueldir.
