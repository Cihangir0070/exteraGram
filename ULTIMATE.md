# Montengram (eski çalışma adı: AyuGram Ultimate)

Bu dal (`ultimate/dev`), [exteraGram](https://github.com/exteraSquad/exteraGram) 13.2.2 kaynak
kodu üzerine kurulmuş, **değiştirilmiş ve resmî olmayan** bir Telegram istemcisidir. exteraGram
veya AyuGram ekipleri tarafından yapılmamıştır ve onlar tarafından desteklenmez.

## Dayandığı projeler ve lisanslar

| Proje | Lisans | Kullanım |
| --- | --- | --- |
| [Telegram for Android](https://github.com/DrKLO/Telegram) | GPL v2 veya sonrası | Temel istemci |
| [exteraGram](https://github.com/exteraSquad/exteraGram) | GPL v3 veya sonrası + [ek şartlar](ADDITIONAL_TERMS.md) | Taban |
| [AyuGram4A](https://github.com/AyuGram/AyuGram4A) | GPL v2 | Ghost Mode ve mesaj geçmişi motoru (NagramX'teki güncel port üzerinden) |
| [NagramX](https://github.com/risin42/NagramX) | GPL v3 | Ayu motorunun 12.x portu |
| [Cherrygram](https://github.com/arslan4k1390/Cherrygram) | GPL v2 veya sonrası | Kamera, sohbet önizleme, çift dokunma |
| [OctoGram](https://github.com/OctoGramApp/OctoGram) | GPL v2 veya sonrası | Navigasyon, AI sağlayıcıları, indirme hızlandırma |
| [momogram](https://github.com/Mamonaminyar/momogram) | GPL v3 | Çeviri sağlayıcıları, Whisper, proxy testi |

Birleşik çalışma **GPL v3** ile lisanslanır. Dağıtılan her APK ile birlikte tam kaynak kodu
sunulmalıdır.

exteraGram ek şartları gereği: uygulamanın "Hakkında" ekranında *"exteraGram tabanlıdır"*
ibaresi ve <https://github.com/exteraSquad/exteraGram> bağlantısı yer alır; exteraGram adı ve
logosu bu uygulamanın adı veya simgesi olarak kullanılmaz; kaynak dosyalardaki telif notları
korunur.

**Alınmayan kod:** NagramX'teki `com.radolyn.ayugram.proprietary` (lisans başlığı yok, kökeni
belirsiz), Cherrygram'ın bağış/bütünlük/AdsGram modülleri.

## Kod düzeni

Ultimate'e ait bütün yeni kod `com.cdsoftware.ultimate` paketindedir; upstream dosyalarına
yalnızca küçük, işaretli kancalar (`// ULTIMATE:`) eklenir. Böylece exteraGram'ın yeni
sürümleri az çakışmayla birleştirilir.

| Paket | İçerik |
| --- | --- |
| `config` | `UltimateConfig.kt` (tüm ayarlar, `ult_` önekli), `SettingsRegistry` (13 merkez + arama) |
| `privacy` | `GhostPolicy` — kişi / sohbet türü / profil bazlı paket kararları |
| `links` | `LinkCleaner` — takip parametresi temizleme |
| `downloads` | İndirme Merkezi (aşama 6) |

## Derleme

`.github/workflows/ultimate-build.yml` dosyasındaki gizli anahtarları depo ayarlarına girin ve
"Ultimate APK" iş akışını elle başlatın. Hiçbir iş akışı sürüm yayımlamaz.

Saf JVM testleri:

```sh
cd TMessagesProj/src
javac -d /tmp/ul -cp junit-4.13.2.jar:hamcrest-core-1.3.jar \
  $(find main/java/com/cdsoftware test/java/com/cdsoftware -name '*.java')
java -cp /tmp/ul:junit-4.13.2.jar:hamcrest-core-1.3.jar org.junit.runner.JUnitCore com.cdsoftware.ultimate.UltimateCoreTest
```
