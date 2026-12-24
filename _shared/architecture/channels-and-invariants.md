---
type: reference
description: Three transport channels (BLE Smart Access, TVA Cloud, Trumore Bridge) and core anti-patterns
status: verified
---

# Togg Companion: Mimari İletişim Kanalları ve Değişmez Kurallar

## 1. Giriş ve Proje Amacı

Togg Companion, Togg T10X ve T10F araçları için yerel Android telefon uygulaması (`:app`) ile Wear OS saat uygulamasından (`:wear`) oluşan bir asistandır. Amaç; araç verilerine ve desteklenen araç işlevlerine doğrudan, anlaşılır ve güvenli yollar sunarken Trumore içindeki yavaş veya çok adımlı akışlara bağımlılığı azaltmaktır.

“Doğrudan bağlantı” tek bir taşıma katmanı anlamına gelmez. BLE Smart Access, Togg Cloud telematics ve Trumore app-to-app yönlendirmesi ayrı yeteneklerdir. Bir işlevi değiştirmeden önce hangi kanalın o işlevi gerçekten desteklediğini belirleyin.

## 2. Üç Ayrı İletişim Kanalı

### Kanal 1: BLE Smart Access (Bluetooth LE)

`VehicleBleManager`, Smart Access için BLE GATT keşfini yönetir. Trumore 2.1.25 incelemesinde bulunan UUID değerleri:

- Service: `f0002412-0451-4000-b000-000000000000`
- Session & Command characteristic: `f0002413-0451-4000-b000-000000000000` (`0x10..0x13` istekleri ve `0x21..0x23, 0x27` veri çerçeveleri)
- Status characteristic: `f0002415-0451-4000-b000-000000000000` (`0x14` `REQUEST_SAM_APP_STATUS` istek/ACK yazmaları ve `0x26` `SAM_APP_STATUS_MSG` imzalı durum bildirimleri: kilit, 4 kapı, bagaj, **4 tekil açık cam**, menzil/yakınlık kapıları ve 10-durumlu güç modu)

GATT oturumu `BluetoothDevice.TRANSPORT_LE` ile başlatılmalı; `CONNECTED` durumu servis keşfi, yazılabilir characteristic ve başarılı CCCD aboneliğinden sonra verilmelidir. `isGattReady()` yalnızca taşıma bağlantısını gösterir; araç anahtarının doğrulandığını veya komut göndermeye yetkili bir oturum kurulduğunu göstermez. Android'in Classic Bluetooth A2DP/HFP eşleşmesi veya `ACTION_ACL_CONNECTED`, Smart Access bağlantısının kanıtı değildir.

Orijinal ikili kodda imzalı SAM araç durum mesajları bulunur. Batarya telemetrisi ve navigasyon hedefi için Companion bulut kanallarını kullanır; bunları BLE frame'lerine koymayın. GATT'a başarılı yazma araç komutu başarısını kanıtlamaz: durum mesajı imzası, sayaç, komut sonucu ve komutla eşleşme doğrulanmadan araç durumunu değiştirmeyin. Demo modu yalnızca açıkça simülasyon olarak sunulan davranışları çalıştırır.

Trumore, kullanıcı/VIN'e bağlı Android Keystore EC P-256 anahtarı ve ECDSA imzalama kullanır (donanım/UID sınırları nedeniyle aynı Togg ID ile giriş yapılsa dahi başka uygulama/telefona kopyalanamaz). Companion; `SmartAccessKeyStore`, sertifika sağlama (`SmartAccessCertificateClient` / `SmartAccessInvitationClient`) ve imzalı Smart Access frame/oturum akışını (`SmartAccessProtocol`, `SmartAccessSession`) uygular. Kapı/bagaj/e-Motor başlatma yalnız geçerli yetki ve doğrulanmış oturumda gönderilir; sonuç daha yeni imzalı araç durumuyla eşleşmelidir. READY’den aksesuar moduna dönüş doğrulanmadığı için e-Motor durdurma pasiftir; buğu çözme, far ve sürüş modu kontrolleri de devre dışıdır (uzaktan iklimlendirme ise Kanal 2 TVA gRPC üzerinden canlıdır).

- Kurulum ve oturum ayrıntıları: [smart-access-implementation.md](../protocols/smart-access-implementation.md)
- Orijinal ikili kod kanıtları: [trumore-2.1.25-apk-verification.md](../protocols/trumore-2.1.25-apk-verification.md)

### Kanal 2: Togg Cloud Telematics & Navigation API (eSIM / OTA Araç Bulutu)

Araçtaki telematik eSIM ile Togg TVA servisleri arasındaki iletişim araç bulutu üzerinden gerçekleşir:

- Araç telemetrisi: `GET https://tva-api.togg.cloud/info/api/v2/VehicleInfo?vin=...`
- Uzaktan iklimlendirme (HTTP/2 gRPC): `POST https://tva-api.togg.cloud:9443/tr.com.togg.tva.remotecontrol.gRpcRemoteControlService/{GetClimateControlStatus,SendClimateControlCommand}` (`TvaClimateGrpcClient`, [remote-climate-and-telemetry.md](../features/remote-climate-and-telemetry.md))
- Doğrudan araç hedef paylaşımı: `DELETE` → `POST` → `GET https://navigation-api.togg.cloud/c/api/Companions` (ve planlı rota kaydı için `POST https://navigation-api.togg.cloud/j/api/PlannedJourneys`)

İstekler Togg ID oturumundan alınan `Bearer` access token ile yetkilendirilir. Access token süresi dolduğunda `ToggAuthManager` üzerinden tek yenileme denemesi yapılır. HTTP 401 tek başına token süresinin dolduğunu kanıtlamaz: VIN/araç erişim izni (`FriendVehicleInfo` dahil) reddedilmiş olabilir. Yanıtın hata içeriğini ayrıştırın ve araç erişim izni hatasında yenileme döngüsü başlatmayın.

Gönderim sonucu dört ayrı durumda raporlanır: `VERIFIED` (GET ile geri okundu), `ACCEPTED` (POST 2xx kabul edildi, GET doğrulanmadı), `UNCERTAIN` (scalar `false` veya belirsiz yanıt) ve `FAILED` (gerçek hata). Ayrıntılar: [direct-vehicle-route-transfer.md](../features/direct-vehicle-route-transfer.md).

### Kanal 3: Trumore Smart Bridge / App-to-App Redirection

Trumore yönlendirmesinde kullanılan bağlantılar:

- Araç ekranı yönlendirmesi: `trumore-superapp://custom/redirection?path=/navigation/carDisplayDirections`
- Konum paylaşımı: `https://superapp-api.channels.togg.cloud/ShareLocation?...`

`GezRouteBridge` ve `TrumoreBridge`, ilgili derin bağlantıları Android `ACTION_VIEW` intent'leriyle açar. Salt `ShareLocation` bağlantısı Gez konum önizlemesini açar ve kullanıcıdan ek onay adımları bekler; bu nedenle Companion içinden doğrudan aktarımda Togg Cloud `Companions` akışı kullanılır ve manuel gönderim başarısız olduğunda otomatik olarak Trumore açılmaz.

## 3. Kaçınılacak Anti-Pattern'ler

1. **Classic Bluetooth medya bağlantısını BLE Smart Access sanmak:** `ACTION_ACL_CONNECTED` A2DP/HFP eşleşmesidir (`CarBluetoothConnectionReceiver` yalnızca kullanıcının açıkça seçtiği eşleşmiş MAC adresi için `"Sürüş Aktif"` bulut yoklama aralığını `5 dk → 1 dk` indirir, hiçbir zaman BLE Smart Access kanıtı veya sürüş kaydı değildir). `connectGatt()` çağrısını `TRANSPORT_LE` ile yapın ve servis/characteristic/oturum doğrulamasını ayırın.
2. **Navigasyon veya konumu BLE ile göndermeye çalışmak:** Smart Access GATT karakteristiği navigasyon API'si değildir; hedefler Togg Cloud üzerinden iletilir.
3. **Trumore önizleme sayfasını doğrudan araç aktarımı sanmak:** Intent'in açılması hedefin araca ulaştığını kanıtlamaz; bulut sonucu ile uygulama açılışını ayrı raporlayın.
4. **Bulut HTTP 2xx yanıtını fiziksel araç ekranı kanıtı saymak:** Sunucu kabulü (`ACCEPTED`) veya geri okuma (`VERIFIED`) ile aracın ekranında görünmesini kullanıcı mesajlarında ayırın.
5. **Her HTTP 401'de sonsuz token yenileme döngüsüne girmek:** Token süresi dolumu ile VIN/araç erişim izni reddini ayırın; tek yenileme sınırı uygulayın.
6. **Örnek/demo değerleri gerçek veri gibi göstermek:** Eksik sürüş modu (`UNKNOWN`), bilinmeyen şarj gücü (`-1`), bilinmeyen araç konumu (`0,0`) veya henüz ilk telemetriyi almamış saat ekranı için sahte varsayılan değer (`Comfort`, `11 kW`, örnek koordinat veya örnek odometre) üretmeyin.

## 4. Bulut ABRP Canlı Telemetri Senkronizasyonu ve "Sürüş Aktif"

ABRP gönderimi v1.5.0 itibarıyla telefon ön plan servisinden çıkarılıp **Cloudflare Worker arka ucuna** (`backend/src/integrations/abrp-sender.ts`, `https://api.iternio.com/1/tlm/send`) taşınmıştır:

- Yalnız taze ve `vehicleMeasuredAtMs` ilerlemiş canlı araç ölçümleri gönderilir (manuel `"Şimdi Gönder"` hariç); ABRP hataları Togg yoklamasını durdurmaz.
- Tüketim değeri yalnızca **Yolculuğum (`tripCounters.myTrip.avgConsumption`)** kaydı geçerli ve pozitifse eklenir; `0`/`null` odometre gönderilmez.
- **"Sürüş Aktif"** (`POST /api/v1/drive-watch`, manuel 30 dk / açıkça seçilen eşleşmiş Araç Bluetooth MAC adresiyle 45 dk) yalnızca park dışı yoklama aralığını `5 dk → 1 dk` indirir; odometre artmadıkça `driving_state = 'DRIVING'` kaydı yapmaz.
- Eski telefon ön plan servisi (`AbrpSyncService`) ve otomatik ABRP rota gönderimi kaldırılmıştır. Güncel sözleşme: [abrp-sync.md](../features/abrp-sync.md).

## 5. Konum, Saat Eşitlemesi ve Devre Dışı Kontroller

- Bilinmeyen araç koordinatları `0,0` olarak kalır. Dashboard, widget, saat ve kısayol navigasyonu yalnızca doğrulanmış araç koordinatıyla başlatılır.
- Saat ilk telemetriyi almadan batarya, lastik ve araç konumu için örnek değer göstermez; zaman damgası önbellek verisinin yaşını açıkça belirtir.
- Saat GPS dinleyicisi yalnızca ekran görünürken aktiftir (`onStop` aşamasında kaldırılır).
- Uzaktan iklimlendirme (`16.0°C–30.0°C`, 15 dk) Togg TVA gRPC servisi üzerinden aktif kontrol olarak sunulur; buğu çözme (`HvacInfo` şemasında alanı yok), far, sürüş modu değiştirme ve e-Motor durdurma komutları doğrulanmış araç protokolü/geri bildirimi bulunmadığından sahte başarı üretmez.
- Kurulum, JVM testleri ve fiziksel doğrulama sınırları için: [setup-and-verification.md](../setup-and-verification.md).
