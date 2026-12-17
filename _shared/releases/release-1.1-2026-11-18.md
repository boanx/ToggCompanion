---
type: reference
description: "Phone v1.1 (versionCode 2) verified deliverables, SHA-256, and physical verification limits"
status: verified
---

# Togg Companion 1.1 — 18 Kasım 2026

Telefon debug APK; paket `com.togg.companion`, versionName **1.1**, versionCode **2**.

## Değişiklikler

- Şarj sırasında yanlış “bağlı değil” sonucuna yol açan `CHRGMODE_CHARGE`
  tanıma hatası ve metinsel şarj durumlarının false okunması düzeltildi.
- AC11/DC120kWvarsayımları kaldırıldı. Gerçek güç ölçümü varsa
  “Şarj oluyor- 80kW” biçiminde gösterilir;80yalnız örnektir ve sabit değildir.
  Ölçüm yoksa yalnız “Şarj oluyor” yazar. Güvenli CHARGING tanısı loglanır.
- Ayarlar → Kilometre paylaşımı eklendi: seçilen belge sağlayıcısındaki tek
  JSON'a yalnız odometre ve zamanlar; başlangıç/tekrar aralığı kullanıcı seçimi.
  Google Drive'ın Android dosya seçicisi üzerinden seçilmesi gerekir.
- Yol Tarifi sayfası manuel rota paylaşımı ve ABRP ayarlarını bir araya getirir.
  ABRP1dakikalık batarya/Yolculuğum tüketimi aktarımı açılıp kapatılabilir;
  otomatik ABRP rota aktarımı kaldırılmıştır. Android arka plan sınırları geçerlidir.
- Widget araç veri zamanı/telemetri yenilemesi, yanlış pencere harita görüntüsü,
  kart sırası, gerçek odometre, yolculuk süresi ve eksik sürüş modu düzeltmeleri.
- Paylaşılabilir maskelenmiş günlükler, adres çözümleme/rota sonuç geri bildirimi
  ve Smart Access ayrı paylaşılan hesap/sertifika hazırlıkları kaynaklara dahildir.

## Doğrulama

Telefon `testDebugUnitTest`, `lintDebug`, `assembleDebug`: başarılı.
**163test/0hata**, lint **0hata/330uyarı**, v2APK imzası ve sürüm bilgisi doğrulandı.

APK: `ToggCompanion-current-debug.apk` — **4.161.411bayt**.

SHA256:
```text
939fbf1ce31f52b05e05fc1c6d987120047de8f85b9023398e5897315251edad
```

Bu yayın18Kasım'da doğrulanmış mevcut APK'yı kullanır; GitHub'a gönderim için
yeniden derlenmez. Eski11kWveya hatalı durum önbelleği başarılı yeni sorguyla
güncellenir. Sürüm numarası1.1/kod2korunmuştur; Android sürüm numarası tek başına
paketleri ayırmaz, tarih/hash esas alınmalıdır.

## Bilinen sınırlar

- Bu paketin gerçek AC/DC şarj yanıtı, Drive bulut eşitlemesi ve ekran kapalı
  zamanlaması fiziksel cihazda henüz doğrulanmadı.
- Yeni sorgu eski bulut ölçümü döndürebilir; araç veri zamanı korunur.
- Ham Drive JSON'unun Gemini görevlerinde okunması entegre/doğrulanmış değildir.
- Smart Access paylaşılan sertifikası doğrulandı; araçta imzalı BLE oturumu ve
  kilit/bagaj/e-motor kontrolü henüz çalıştığı kanıtlanmış özellikler değildir.
- Wear kaynakları günceldir fakat bu telefon yayını yeni bir saat APK'sı içermez.

Kullanım ve geliştirme devri: [setup-and-verification.md](../setup-and-verification.md).
Şarj tanısı: [charging-power.md](../features/charging-power.md).
Kilometre JSON: [odometer-json-export.md](../features/odometer-json-export.md).
