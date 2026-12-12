<div align="center">
  <p><img src=".github/images/app.svg" alt="ByeByeDPI+ logosu" width="200" /></p>
  <h1>ByeByeDPI+</h1>
  <p>Hizmet bazında stratejiler, öz iyileştirme ve QUIC engelleme ekleyen bağımsız bir <a href="https://github.com/romanvht/ByeByeDPI">ByeByeDPI</a> çatallaması</p>
  <p>
    <a href="README.md">Русский</a> |
    <a href="README-en.md">English</a> |
    Türkçe
  </p>
  <p>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases/latest"><img src="https://img.shields.io/github/v/release/DazaiOsamuPM/ByeByeDPI-plus" alt="Son sürüm" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases"><img src="https://img.shields.io/github/downloads/DazaiOsamuPM/ByeByeDPI-plus/total" alt="İndirmeler" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/blob/master/LICENSE"><img src="https://img.shields.io/github/license/DazaiOsamuPM/ByeByeDPI-plus" alt="Lisans" /></a>
    <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus"><img src="https://img.shields.io/github/languages/code-size/DazaiOsamuPM/ByeByeDPI-plus" alt="Depo kod boyutu" /></a>
  </p>
  <p><a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/releases/latest">APK indir</a> · <a href="https://github.com/DazaiOsamuPM/ByeByeDPI-plus/actions">Derlemeler</a></p>
</div>

ByeByeDPI+, [ByeDPI](https://github.com/hufrea/byedpi) motorunu cihazda yerel olarak çalıştırır ve trafiği onun üzerinden yönlendirir. Özgün uygulamanın VPN/Proxy kiplerini, uygulama filtrelemeyi, komut listelerini, otomatik başlatmayı ve ayar içe/dışa aktarmayı korurken hizmet bazında otomasyon ve tanılama ekler.

> Bu, ByeByeDPI ve ByeDPI geliştiricileriyle bağlantılı olmayan bağımsız bir çatallamadır. `io.github.romanvht.byedpi.plus` paket adı sayesinde özgün uygulamayla birlikte kurulabilir; ancak Android aynı anda yalnızca bir VPN'e izin verir.

## Özgün / Plus

| Özellik | ByeByeDPI | ByeByeDPI+ |
|---|---|---|
| Yerel ByeDPI motoru, VPN ve Proxy kipleri | Var | Var |
| Komut listeleri ve uygulama filtreleme | Var | Var |
| Etkin her hizmet için ayrı, derecelendirilmiş strateji | Yok | Var |
| Düzenli denetimler, otomatik geçiş ve geçiş sonrası doğrulama | Yok | Var |
| Wi-Fi ve mobil ağ için ayrı planlar | Yok | Var |
| Yerel tanılama günlüğü ve kişisel verilerden arındırılmış dışa aktarım | Yok | Var |
| Seçici QUIC engelleme ve TCP'ye geçiş istatistikleri | Yok | Var |
| Hızlı iki aşamalı test ve engelleme tanılaması | Hayır | Evet |
| Bağlantıdan strateji listesi ve plan paylaşımı | Hayır | Evet |

## Plus özellikleri

### Hizmet bazında stratejiler

Gerekli alan adı listelerini etkinleştirip **Strateji testi** çalıştırın ve menüden **Hizmet bazında** seçeneğini açın. ByeByeDPI+, adayları her hizmet için ayrı ayrı derecelendirir ve diğer siteler için ortak bir yedek strateji seçer. Her hizmet grubunu kendi alan adlarıyla sınırlayan, uyumlu grupları birleştiren tek bir ByeDPI komutu oluşturur.

### Öz iyileştirme ve ağ profilleri

Android çalışan bir ağ bildirirken bir hizmet art arda iki denetimden geçemezse uygulama sıradaki adayı seçer ve motoru yeniden başlatır. Yeni stratejiyi aynı yerel proxy üzerinden hemen sınar; sonuç daha kötüyse veya strateji tamamen çalışmıyorsa önceki adaya döner. Geri dönüşten sonra iki bozuk aday arasında döngü oluşmasını önlemek için o hizmetin otomatik geçişi, sıfırlamaya veya yeni teste kadar duraklatılır.

Sonuçlar **Wi-Fi**, **mobil** ve **diğer** aktarım türleri için ayrı saklanır. Ağ türü değiştiğinde kayıtlı profil uygulanır veya yeni bir strateji testi istenir. SSID ve ağ adı toplanmaz.

### Plus durumu ve tanılama

Ana menüden veya hizmet bazında strateji ayarlarından **Plus durumu** ekranını açın. Her hizmet için şunları gösterir:

* etkin komut, puan ve kalan aday sayısı;
* son denetimin zamanı ve sonucu;
* son geçişin zamanı ve doğrulama sonrası geri dönüşler dâhil nedeni;
* otomatik geçişin duraklatılıp duraklatılmadığı.

**Şimdi denetle**, **Önceki stratejiyi geri yükle** ve **Öz iyileştirmeyi sıfırla** eylemleri kullanılabilir. Yerel günlük en fazla 500 denetim, geçiş, geri dönüş ve ağ olayı saklar. Arındırılmış dışa aktarım en fazla 200 olay içerir; cihaz modelini, IP adreslerini, SSID'yi, seçili uygulama listesini, strateji komutlarını ve denetim URL'lerini içermez. Özel hizmet kimlikleri `custom` olarak yazılır.

### Hızlı test

**Strateji testi → Ayarlar → Hızlı test** önce tüm stratejileri etkin her listenin birkaç sitesinde dener, ardından tam testi
yalnızca en iyileri için çalıştırır (varsayılan 10). Elenen stratejiler sonuçlarda işaretlenir ve hizmet bazında planda
kullanılmaz.

### Engelleme tanılaması

**Strateji testi → menü → Engelleme tanılaması** etkin listelerdeki siteleri atlatma olmadan doğrudan denetler: İSS DNS
yanıtını DNS-over-HTTPS ile karşılaştırır, TCP bağlantısı, site adıyla (SNI) TLS el sıkışması ve yanıt okuma dener. Rapor her
site için engelleme türünü (DNS sahteciliği, SNI ile sıfırlama veya düşürme, ~16 KB sonra donma, IP engeli) ve yapılacakları
gösterir.

### Bağlantıdan strateji listesi ve plan paylaşımı

Test ayarları, stratejiler içeren bir metin dosyasına (her satırda bir byedpi komutu) https bağlantısı kabul eder ve liste tek
dokunuşla güncellenir; uygulamanın kendi yönettiği seçenekler (adres, bağlantı noktası, arka plan modu) reddedilir. Plus durumu
ekranında hizmet bazında plan paylaşılabilir ve panodan içe aktarılabilir. Paylaşılan metin yalnızca stratejileri ve alan
adlarını içerir; komut içe aktarmada yeniden oluşturulur.

### Doğru alan adı filtreleri

`-H` ve `--quic-block` filtreleri SNI gibi punycode kullanır, böylece uluslararası alan adları çalışır. Ortak platformlarda
(`googleapis.com`, `github.io`, CDN'ler) tam ana bilgisayar adı kullanılır. Bir hizmet bloğu byedpi grup sınırına sığmazsa plan
bunu belirtir.

### QUIC engelleme ve istatistikleri

Birçok uygulama UDP/443 üzerinden QUIC kullanırken ByeDPI stratejileri TCP üzerinde çalışır. **Ayarlar → ByeByeDPI+ → QUIC engelleme** bölümü, seçilen alan adı listelerindeki veya tüm UDP/443 trafiğindeki QUIC paketlerini bırakarak uygulamaların TCP'ye geçmesini sağlayabilir.

Alan adları, şifresi çözülen QUIC Initial paketlerinden (v1 ve v2) ve şifrelenmemiş DNS yanıtlarından öğrenilir. Plus durumu, engellenen datagram toplamlarını ve hizmet bazındaki sayaçları gösterir. TCP'ye geçiş yalnızca engellemeden sonraki 30 saniye içinde aynı normalize edilmiş adrese gerçek bir TCP/443 bağlantısı kurulduğunda sayılır; başarılı bir denetim tek başına kanıt sayılmaz. Adresler ve paket içerikleri kalıcı olarak saklanmaz veya tanılama raporuna eklenmez.

## Önemli sınırlamalar

* Bu uygulama klasik bir VPN değildir. Android'in VPN kipi yalnızca trafik yönlendirmesi için kullanılır; trafik şifrelenmez ve IP adresiniz gizlenmez.
* Stratejiler sağlayıcıya ve ağa bağlıdır. Her yerde çalışan tek bir yapılandırma yoktur.
* Özel DNS (DoT) ve DNS over HTTPS, düz DNS yanıtlarından öğrenmeyi engeller; SNI tabanlı QUIC algılama çalışmaya devam eder.
* Etkin komut kayıtlı planla eşleşmediğinde öz iyileştirme devre dışı kalır.
* Android 12 ve üzerinde Proxy kipinde arka plandan yeniden başlatma için pil optimizasyonunu devre dışı bırakmak gerekebilir. VPN kipinde bu sınırlama normalde yoktur.
* Tam strateji testi bağlantıyı geçici olarak keser.

Özgün uygulamaya yönelik topluluk kılavuzu: [ByeByeDPI-Manual](https://byebyedpi.xyz). Plus'a özgü seçenekler bu belgede açıklanır.

## Derleme

1. Bu depoyu tüm alt modülleriyle klonlayın:

```bash
git clone --recurse-submodules https://github.com/DazaiOsamuPM/ByeByeDPI-plus.git
cd ByeByeDPI-plus
```

2. APK'yı derleyin:

```bash
./gradlew assembleRelease
```

3. APK dosyaları `app/build/outputs/apk/release/` dizinine yazılır.

JVM ve yerel testleri çalıştırın:

```bash
./gradlew testDebugUnitTest
sh tests/run_native_tests.sh
```

> Windows'ta WSL kullanın: `hev-socks5-tunnel` doğrudan Windows üzerinde derlenemez.

Birlikte gelen ByeDPI motorundaki değişiklikler [`app/src/main/cpp/byedpi/PATCHES.md`](app/src/main/cpp/byedpi/PATCHES.md) dosyasında listelenir.

## ByeByeDPI+ sürüm imza sertifikası

SHA-256:
`19:62:40:6A:1E:6F:C1:3C:CC:21:31:88:7B:85:D0:2A:88:C1:30:12:EB:72:19:FD:2F:E5:A6:3D:5F:64:0A:2E`

Bu parmak izi ByeByeDPI+'a aittir ve özgün uygulamanın sertifikasından farklıdır.

## Bağımlılıklar

* [ByeDPI](https://github.com/hufrea/byedpi)
* [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel)

## Teşekkürler

* [romanvht](https://github.com/romanvht) — bu çatallamanın temeli olan [ByeByeDPI](https://github.com/romanvht/ByeByeDPI) için
* [hufrea](https://github.com/hufrea) — [ByeDPI](https://github.com/hufrea/byedpi) için
* [dovecoteescapee](https://github.com/dovecoteescapee) — özgün [ByeDPIAndroid](https://github.com/dovecoteescapee/ByeDPIAndroid) uygulaması için

ByeByeDPI+, ByeByeDPI gibi GPLv3 ile lisanslanır. ByeDPI motoru MIT lisanslıdır.
