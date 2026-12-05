Okey 101 Asistan, Android ekranındaki taşları okuyup oyun üzerinde hamle önerisi gösterir.

<h1 align="center">Okey 101 Asistan</h1>

<p align="center">
  <a href="README.md">English</a> · <strong>Türkçe</strong><br />
  <a href="#kurulum">Kurulum</a> ·
  <a href="#oyun-kurulumu">Oyun kurulumu</a> ·
  <a href="docs/DEVELOPMENT.md">Geliştirme</a> ·
  <a href="https://github.com/ArdaHFO/okey101-assistant/issues">Sorun bildir</a>
</p>

Uygulama ekran yakalama, yüzen panel ve cihazda çalışan bir Okey 101 motoru kullanır. Hamleleri sen yaparsın. Arayüz Türkçedir. Güncel kaynak sürümü **1.1.11**, gereken en düşük Android sürümü **8.0**'dır. Yerel taş okuma ve hamle önerileri için API anahtarı gerekmez.

**Güncel APK'yı indir:** [Okey101Asistan-1.1.11.apk](https://github.com/ArdaHFO/okey101-assistant/releases/download/v1.1.11/Okey101Asistan-1.1.11.apk) · [Sürüm notları](https://github.com/ArdaHFO/okey101-assistant/releases/tag/v1.1.11)

Bu APK Android debug sertifikasıyla imzalıdır ve deneme amaçlıdır. Mevcut kurulumu güncellemek için imza sertifikasının eşleşmesi gerekir.

## Önizleme

<p align="center">
  <img src="docs/images/stacked-opening.png" width="900" alt="101 açılış önerisi ve numaralı per işaretleri gösterilen sentetik çift sıralı Okey masası" />
</p>

1.1.11 test raporunda (5 Aralık 2026) gösterilen sentetik çift sıralı Okey masası. Bu bir test örneğidir, canlı oyun değildir.

## Neler yapar?

- Ayarladığın tek veya çift sıralı ıstakayı sayı tanıma, renk analizi, onaylı taş şablonları ve uygulamaya dahil ML Kit OCR ile okur.
- Dağdan çekme, yerdeki taşı alma, 101 puanla açılma, perleri koyma veya taş atma önerileri verir.
- Sıran geldiğinde tek bir talimat gösterir. İlgili taşları kutuyla, yere konacak perleri grup numaralarıyla işaretler.
- Eldeki değişimleri, görünen son atılan taşı ve isteğe bağlı sıra işaretini izleyerek hamleleri doğrular. Tek kare tarayabilir, takibi duraklatabilir veya **Açtım** ile açılış durumunu düzeltebilirsin.
- Ekran bölgelerini, onaylı şablonları ve kural ayarlarını ayrı oyun profillerinde saklar.

**Oyun profilleri ve kurallar** bölümünde 12–13–1 serisinin geçerliliğini ve gruptaki joker sınırını 0–3 arasında ayarlayabilirsin. Varsayılan olarak seri sarmaz ve grupta en fazla bir joker bulunur. Açılış için 101 puan gerekir, yalnızca jokerden oluşan per kabul edilmez ve joker temsil ettiği taşın değerini alır. Okey taşı göstergenin bir üst değeridir, 13'ten sonra 1 gelir. Sahte okey bu somut taşı temsil eder.

## Kurulum

**JDK 17**, **Android SDK Platform 35** ve **Build Tools 35.0.0** gerekir. Projeyi Android Studio'da açıp SDK kurulumunu tamamla veya SDK yolunu Git'e eklenmeyen `local.properties` dosyasına yaz. Gradle wrapper repoya dahildir.

```powershell
git clone https://github.com/ArdaHFO/okey101-assistant.git
cd okey101-assistant
.\gradlew.bat assembleDebug
```

macOS veya Linux'ta bunun yerine `./gradlew assembleDebug` kullan. Debug APK, `app/build/outputs/apk/debug/app-debug.apk` yoluna yazılır. Dosyayı telefona kopyalayıp Android'in kurulum adımlarını tamamlayabilir veya USB hata ayıklaması açık bir cihaza şu komutla kurabilirsin:

```powershell
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Mevcut kurulumu güncellemek için imza anahtarının eşleşmesi gerekir. Repodaki release yapılandırması imza anahtarı içermez. Release derlemesi ve kontroller için [geliştirme rehberine](docs/DEVELOPMENT.md) bak.

## Oyun kurulumu

1. Uygulamayı açıp **Üstte gösterme izni ver** düğmesiyle yüzen panele izin ver. **İzlemeyi başlat** düğmesine dokun ve Android'in ekran yakalama isteğini onayla.
2. Oyuna dön, **101** düğmesine ve ardından **Oyun kurulumu**'na dokun. Kurulum karesi hazır olduğunda **Kurulum karesini aç** düğmesini kullan veya uygulamaya dönüp **Kuruluma devam et**'e dokun.
3. Seçilen ıstaka alanının yeni taşların gelebileceği boş yerleri de içerdiğini kontrol et. **Taşları Algıla** ile kutuları gör, ardından taş etiketlerini tek tek onayla veya düzelt. Yalnızca açıkça onayladığın etiketler tanıma şablonu olur.
4. Gösterge bölgesini, görünüyorsa yerdeki en üst taşı ve sıra işaretini seç. Sıra işaretini kendi sıranda alınmış bir kareden belirle. **Profili kaydet** ile bitir.
5. Paneldeki talimatı ve taş işaretlerini takip et. **Ayarlar ve ayrıntılar** altında tek kare tarama, takibi duraklatma ve **Açtım** kontrolleri bulunur. İşin bittiğinde servisi durdur.

Sıra işareti, taş çekmeden önce sıranın sende olduğunu anlamayı sağlar. İşaret yoksa uygulama doğrulanmış el değişimlerine dayanır. Oyunun yerleşimi, ekran yönü veya yakalanan ekran boyutu değiştiğinde kurulumu yenile. Yalnızca yerel analiz kullanmak istiyorsan API anahtarını boş bırak.

## İsteğe bağlı AI ve veri paylaşımı

**AI ayarları** bölümünde kendi API anahtarını, model adını ve OpenAI uyumlu bir servis adresini kaydedebilirsin. Kaynaktaki varsayılan değerler `https://api.openai.com/v1` ve `gpt-6-luna`'dır. Bunlar değiştirilebilir uygulama ayarlarıdır, sağlayıcının veya hesabının bu modele erişimi olduğunu garanti etmez.

**Anahtar kaydetmek analiz sırasında otomatik strateji isteklerini etkinleştirir ve kurulumda AI bölge önerilerini devreye sokabilir.** Ayrı bir AI aç/kapat düğmesi yoktur. Sonraki AI isteklerini kapatmak için anahtarı silip ayarları kaydet.

| Özellik | Ayarladığın sağlayıcıya gönderilen veri |
| --- | --- |
| Strateji açıklaması | Okunan el taşları, okey, açılış ve sıra durumu, görünen son atılan taş ve geçmişi, kural ayarları ve yerel analiz. Durum değiştikçe, en az 8 saniye arayla istek gönderilir. |
| Otomatik kurulum / **✨ AI** bölge bulma | Küçültülmüş **tam ekran karesi**. Istakanın dışındaki içerikleri de kapsayabilir. Otomatik kurulum, ıstaka bulunduğunda ve kayıtlı anahtar varsa bu kareyi gönderebilir. |
| **AI ile doğrula** | İkinci okuma için ıstaka bölgesine kırpılmış görüntü. En az 30 saniye arayla kullanılır. Farklar gösterilir, yerel okuma değiştirilmez. |
| **Bağlantıyı test et** | Girilen anahtar, model ve URL ile kısa bir metin isteği. Ayarları kaydetmeden önce de sağlayıcıya gerçek bir istek gönderir. |

Ana hamle talimatını yerel motor belirlemeye devam eder. AI açıklaması yalnızca önerdiği hamle yerel kararla uyuştuğunda gösterilir. Sağlayıcı istekleri internet gerektirir ve ücret doğurabilir.

API anahtarı, saklanmadan önce Android Keystore anahtarıyla şifrelenir. Profiller ve onaylı taş görüntüsü şablonları uygulamanın özel dosyalarında saklanır. Tam kurulum karesi kurulum boyunca bellekte tutulur. Ekran yakalama onayını gerektirir, izleme Android bildirimi gösteren bir ön plan servisi olarak çalışır. İsteğe bağlı AI gönderimleri bu yerel işlemlerden ayrıdır.

## Mevcut sınırlar

- Tanıma doğruluğu kurulumuna, taşların görünümüne, boyutuna, rengine ve ekranın açık olmasına bağlıdır. Animasyonlar, okunamayan taşlar veya kaçırılan durum değişimleri öneriyi geciktirebilir ya da yanlış hale getirebilir. Hamle yapmadan önce okunan eli kontrol et.
- Profiller, uyumluluğu doğrulanmış oyun listesi değildir. Her oyunla çalışma veya 250 ms gibi sabit bir yanıt süresi garantisi yoktur.
- Uygulama masadaki bütün açık perleri okumaz, rakiplerin perlerine taş ekleme önerisi vermez ve rakiplerin gizli ellerini modellemez. Öneriler okuyabildiği ele ve görünen duruma dayanır.
- Ekrana dokunmadan, taş sürüklemeden ve senin yerine oynamadan öneri ve işaret gösterir. Kullandığın oyunun kurallarını kontrol et. Uygulamada da çevrimiçi oyunlarda asistan kullanımının hesap kısıtlamalarına yol açabileceği uyarısı bulunur.

## Geliştirme ve kullanılan kütüphaneler

[Geliştirme rehberi](docs/DEVELOPMENT.md) kaynak yapısını, test komutlarını ve imza ayarlarını anlatır. Tanıma hatası bildirirken Android sürümü, ekran boyutları ve kişisel bilgileri çıkarılmış bir görüntü kırpımı yardımcı olur.

Uygulama Kotlin, AndroidX, Material Components, Kotlin Coroutines ve Google'ın uygulamaya dahil ML Kit Text Recognition kütüphanesini kullanır. Testlerde JUnit ve `org.json` bulunur. Sürümler [sürüm kataloğunda](gradle/libs.versions.toml) ve [uygulama derleme dosyasında](app/build.gradle.kts) kayıtlıdır. Gradle wrapper'ın özgün bildirimleri korunmuştur.

Bu repoda şu anda projeye ait bir `LICENSE` dosyası yoktur. Üçüncü taraf bağımlılıkların kendi lisansları geçerlidir.
