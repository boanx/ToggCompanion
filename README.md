# Togg T10F Asistan & Saat (ToggCompanion)

Samsung telefonlar ve Samsung Galaxy Watch (Wear OS 3/4/5) akıllı saatler için Togg T10F araçlarına özel geliştirilmiş hafif, batarya dostu ve AMOLED siyah temalı yerel yardımcı ekosistem.

## Güncel durum — 18 Kasım 2026

Telefon sürümü **1.1** (versionCode2). Son paket şarjda yanlış “bağlı değil”
gösterimini düzelten CHRGMODE_CHARGE/metinsel durum ayrıştırmasını içerir.
Şarj gücü servisten gelirse gösterilir; ölçüm yoksa yalnız “Şarj oluyor” yazar.
Sabit11/120kWvarsayımları kaldırılmıştır.

- Yol Tarifi sayfasından doğrudan araca hedef/rota aktarımı.
- ABRP'ye kullanıcı açıp kapatabildiği1dakikalık batarya/Yolculuğum tüketim
  aktarımı. ABRP rota değişikliğini otomatik araca gönderme kaldırıldı.
- Ayarlar → Kilometre paylaşımı: kullanıcı seçtiği Drive belge sağlayıcısında
  tek JSON, başlangıç tarih/saati ve en az15dakikalık tekrar aralığı.
- Gerçek odometre, düzeltilmiş yolculuk süresi/sürüş modu, kayıtlı kart sırası,
  widget araç veri zamanı/yenilemesi ve araç-konum kapsamlı harita kaydı.
- Paylaşılabilir, hassas verileri maskeleyen uygulama günlüğü.

Son telefon paketi163test ve lint0hata/330uyarı ile doğrulandı; APK v2imzası
kontrol edildi. Gerçek şarj/Drive eşitlemesi için fiziksel doğrulama hâlâ gerekir.
Bulut sorgusu yapmak aracın yeni ölçüm yayımladığını garanti etmez.
Smart Access'te paylaşılan sertifika alınmıştır; araçta imzalı BLE oturumu ve
kilit/bagaj/e-motor kontrollerinin çalışması henüz doğrulanmamıştır.

[1.1 telefon paketi ve sürüm notları](https://github.com/boanx/ToggCompanion/releases/tag/v1.1-20261118).

APK: [GitHub Releases](https://github.com/boanx/ToggCompanion/releases). Kurulum, test ve doğrulama: [Kurulum ve doğrulama rehberi](_shared/setup-and-verification.md). Sistem haritası: [map/AGENTS.md](map/AGENTS.md).

Detaylar: [1.1 sürüm özeti](_shared/releases/release-1.1-2026-11-18.md).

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

--

## Mimari Rehber

İletişim kanalları ve mühendislik kuralları için [Mimari İletişim Kanalları ve Değişmez Kurallar](_shared/architecture/channels-and-invariants.md) belgesine bakın.

---

## 📊 Yolculuk Geçmişi ve Verimlilik (`backend/` + Salt Okunur Android/Web İstemcisi)

`backend/` dizini, araçtan bağımsız çalışan **Cloudflare Workers Free + D1 + Statik Türkçe Web Paneli** mimarisini içerir. Bu özellik kapsamında **ToggCompanion telefon uygulaması Trumore/TVA bulutunu sorgulamaz, telemetri toplamaz, telefon oturumunu sunucuya aktarmaz ve yolculuk verisi yüklemez**; yalnızca yeni arka ucun kimlik doğrulamalı salt okunur `GET /api/v1/trips` ve `GET /api/v1/trips/:id` uç noktalarını web paneliyle birebir aynı şema üzerinden görüntüler.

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
- **Canlı Cloudflare Workers + Togg Cloud Salt Okunur Kurulum:**
  - `backend/wrangler.toml`, `TELEMETRY_PROVIDER = "live"` ve D1 veritabanı (`togg-trip-efficiency`) ile Cloudflare Workers Free üzerine dağıtıma hazırdır (`0001_init.sql` ve `0002_live_oauth_session.sql` geçişleriyle).
  - Sunucu tarafı canlı salt okunur yoklama için araç kimlik bilgilerinizi **yalnızca şifreli Cloudflare Worker Secrets** olarak tanımlayın (kod deposuna, günlüklere veya APK'ya eklenmez):
    - `TOGG_VIN`: 17 haneli araç şasi numarası
    - `TOGG_REFRESH_TOKEN`: Sunucuya özel bağımsız Togg ID `offline_access` yenileme anahtarı (yerel terminalde `cd backend; npm run setup:togg` yardımcısı ile tarayıcı üzerinden PKCE girişiyle üretilip doğrulanabilir ve doğrudan `wrangler secret put` veya Cloudflare Dashboard → *Workers & Pages → togg-companion-trip-efficiency → Settings → Variables and Secrets* üzerinden eklenebilir)
    - `TOGG_OWNER_ID` *(isteğe bağlı)*: Yalnız paylaşılan araçlar (`FriendVehicleInfo`) için
  - D1 içindeki `oauth_session_cache` tablosu dönen `refresh_token` ve `access_token` değerlerini otomatik önbelleğe alır; gizli anahtarlar tanımlandıktan sonraki 1 dakika içinde ilk canlı araç yoklaması kendiliğinden başlar.
- **Android İstemci Ayarı:** Uygulamada **Sürüş** sekmesindeki **📊 Yolculuk Geçmişi ve Verimlilik** (veya **Ayarlar → Yolculuk Geçmişi ve Verimlilik (Sunucu)**) ekranını açıp **Sunucu** düğmesinden arka uç adresini (HTTPS Worker adresi veya yerel geliştirme için `http://127.0.0.1:8787` / `http://10.0.2.2:8787`) ve salt okunur `TRIP_API_TOKEN` erişim anahtarını girin.

### 2. Desteklenen Veri Kaynakları ve Doğrulama Sınırları

Alan bazlı kaynak dosya, anlam, birim ve boşluk denetimi [Yolculuk Geçmişi ve Verimlilik Veri Kaynağı Doğrulaması](_shared/features/trip-history-and-efficiency.md) belgesindedir:

- **Mevcut kodda doğrulanan alanlar:** Araç ölçüm zamanı (`TelemetryParser.java`, ms), sürüş/hazır durumu (`READY`/`DRIVE` vs `ON`/`ACCESSORY`), `lastTripInfo.currentTrip` süre (`dk`), mesafe (`m` → `km`), ortalama tüketim (`0.1 kWh/100 km` → `kWh/100 km`), metre hassasiyetli odometre (`odometerValue`), dış sıcaklık (`°C`), kabin sıcaklığı (`°C`), uzaktan iklimlendirme hedef sıcaklığı (`°C`) ve aktiflik bayrağı (`HvacInfo`).
- **Mevcut kodda doğrulanamayan / eksik alanlar:** Tekil tamamlanmış yolculuk kimliği (`tripId`) veya kesin bitiş zamanı (`lastTripInfo.myTrip` kullanıcı sıfırlamalı birikimli sayaç olduğundan asla tekil sürüş sayılmaz; canlı ayrıştırıcı yalnızca park doğrulandığında `currentTrip` ve 0,2 km odometre kovası ile tekilleştirme yapar), sürüş içi `Auto` klima modu bayrağı ve gerçek fan kademesi (`fanSpeed`).
- **Sağlayıcı Ayrımı (`TelemetryProvider`):**
  - `TELEMETRY_PROVIDER="live"` (`LiveToggCloudTelemetryProvider` + `togg-cloud-parser.ts`): Yalnızca şifreli Worker Secrets ile salt okunur `GET /info/api/v2/VehicleInfo` (veya `FriendVehicleInfo`) çağrısı yapar; araç komutu göndermez, eksik klima alanlarını `null` korur (klima gözlemi eksikse yolculuk özetini kaydeder, puanı `"Klima verisi yetersiz"` olarak boş bırakır).
  - `TELEMETRY_PROVIDER="synthetic"` (`D1SyntheticTelemetryProvider`): Yerel geliştirme, birim testleri ve demo sunucusu için sentetik armatürleri çalıştırır.
- **Tek Yuvalı Özet Uyarısı:** Veri kaynağı yalnızca son tamamlanan yolculuğu tutuyorsa, iki park yoklaması (5 dk) arasında tamamlanan birden fazla çok kısa sürüşten önceki sürüş üzerine yazılabilir. Arka uç eksik yolculukları **asla uydurmaz** ve yakalanamayan kısa sürüşlerde klima gözlem kapsamı yetersizse puanı boş bırakıp `"Klima verisi yetersiz"` gösterir.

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

Son saat APK'sı12Ekim2026tarihli ayrı [Wear sürümündedir](https://github.com/boanx/ToggCompanion/releases/tag/v1.0-20261012-wear).
18Kasım telefon paketlemesinde saat APK'sı yeniden derlenmedi; güncel saat
kaynaklarındaki şarj gösterimi değişiklikleri eski saat APK'sında bulunmaz.
Saat minSDK30ve telefonla aynı paket/imza gerektirir. Kurulum ve eşitleme adımları
[Kurulum ve doğrulama rehberinde](_shared/setup-and-verification.md). Fiziksel saat doğrulaması manueldir.
