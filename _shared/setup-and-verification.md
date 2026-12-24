---
type: reference
description: Developer build, JVM unit test, Wear OS pairing, and physical verification boundaries
status: verified
---

# Kurulum, Test ve Fiziksel Doğrulama Rehberi

Togg Companion, telefon (`:app`) ve Samsung Galaxy Watch Wear OS (`:wear`) modüllerinden oluşan çok modüllü bir Android Gradle projesidir.

## Modüller ve Gereksinimler

- **Java / SDK:** Java 17 (`JAVA_HOME`), Android SDK `compileSdk = 36`.
- **Telefon (`:app`):** `applicationId = "com.togg.companion"`, `minSdk = 26`, `targetSdk = 36`, sürüm **1.2** (`versionCode = 3`).
- **Saat (`:wear`):** `applicationId = "com.togg.companion"`, `namespace = "com.togg.companion.wear"`, `minSdk = 30`, `targetSdk = 34`, sürüm **1.0** (`versionCode = 1`).

## JVM Birim Testleri ve Lint

 Depo kök dizininden çalıştırılır:

- Telefon JVM birim testleri: `./gradlew testDebugUnitTest` (Windows: `.\gradlew.bat testDebugUnitTest`)
- Lint kontrolü: `./gradlew :app:lintDebug`

JVM testleri protokol ayrıştırma (`TelemetryParser`, `ChargingInfo`, `DriveMode`, `SmartAccessProtocol`, `SmartAccessSession`, `GezRouteBridge`, `TvaApiClient`, `TripEfficiencyRecord`, `OdometerExport`, `WidgetMapSnapshotStore`) davranışını doğrular; gerçek BLE donanım el sıkışmasını veya araç ekranına teslimi tek başına kanıtlamaz.

## Wear OS Eşitleme ve İmza Koşulu

- Google Wearable Data Layer iletişimi için `:app` ve `:wear` APK'larının **aynı `applicationId` (`com.togg.companion`)** ve **aynı imzalama anahtarı** ile imzalanmış olması zorunludur.
- Saat uygulaması bağımsız Togg ID token'ı saklamaz; oturum, VIN seçimi ve TVA bulut sorguları telefon üzerinden yürütülür (`WearSyncManager` ↔ `WatchWearableListenerService`).
- "Araca Yürü" pusula ve yaya navigasyonu için saatte konum izni ve Google Haritalar kurulu olmalıdır.

## Fiziksel Doğrulama Sınırları

- **Bulut HTTP 2xx ≠ Araç Ekranı / Hareket Kanıtı:** `Companions` / `PlannedJourneys` rota gönderiminde HTTP 2xx kabulü veya geri okuma (`VERIFIED` / `ACCEPTED`), rotanın fiziksel aracın Gez ekranında açıldığının nihai kanıtı değildir; araç ekranında kontrol edilmelidir.
- **TVA Veri Tazeliği:** Yeni bir `VehicleInfo` HTTP sorgusu başarılı olsa bile dönen ölçüm aracın buluta son yayımladığı anlık görüntüye (`vehicleUpdatedAt`) aittir.
- **BLE Smart Access:** Paylaşılan (guest) hesap sertifikası ve GATT taşıma katmanı (`TRANSPORT_LE`, MTU 247, parçalı aktarım) doğrulanmıştır; imzalı BLE oturumunun tamamlanması ve kilit/bagaj/e-Motor başlatma komutlarının fiziksel araç tepkisi araç başında manuel doğrulama gerektirir.
- **Uzaktan İklimlendirme & Devre Dışı Kontroller:** Uzaktan iklimlendirme (`16.0°C–30.0°C`, 15 dk) TVA HTTP/2 gRPC (`tva-api.togg.cloud:9443`) üzerinden canlıdır; `EMOTOR_STOP`, buğu çözme (`HvacInfo` şemasında alanı yok), far ve sürüş modu uzaktan komutları doğrulanmış protokol kanıtı bulunmadığından sahte başarı üretmez.
- **SAF Kilometre JSON ve Bulut ABRP / "Sürüş Aktif":** Storage Access Framework üzerinden Google Drive tek-belge JSON dışa aktarımı (`OdometerExportJobService`, `8204`/`8205`) ekran kapalı koşullarda cihaz üzerinde doğrulanmalıdır. Bulut ABRP (`backend/src/integrations/abrp-sender.ts`) ile `"Sürüş Aktif"` (`DriveWatchSyncJobService`, `8206` ve seçili Araç Bluetooth MAC adresi `CarBluetoothConnectionReceiver`) için **Harita** sekmesinde eşleşmiş cihaz seçimi ve ABRP anahtarı kaydı fiziksel telefonda yapılmalıdır.

## İlgili Referanslar

- Sistem haritası (kod nesneleri, süreçler ve etki analizi): [map/AGENTS.md](../map/AGENTS.md)
- Mimari iletişim kanalları ve anti-pattern'ler: [channels-and-invariants.md](architecture/channels-and-invariants.md)
- Güncel sürüm özeti (1.1): [release-1.1-2026-11-18.md](releases/release-1.1-2026-11-18.md)
