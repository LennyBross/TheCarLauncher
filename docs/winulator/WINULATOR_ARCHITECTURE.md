# MYDS Winulator — mimari (faz 1, 5.14.0)

## Geri dönüş noktası
- `yedek/pre-winulator-5.13.17` dalı ve v5.13.17 sürümü: Winulator'dan önceki çalışan hâl.

## Eski Engine modülünün denetimi
| Parça | Ne | Paylaşılan mı | Faz 1 |
|---|---|---|---|
| `assets/themes/motor.html` | motor sesi ayar sayfası (eski arayüz) | hayır | **silindi** → Winulator |
| `assets/themes/engine.html` | eski CataraPatara motor sayfası (hiçbir yerden açılmıyordu) | hayır | **silindi** |
| `assets/themes/obd.html` | OBD adaptör seçimi + eski gösterge sayfası | adaptör kısmı **paylaşılan** | korundu (faz 2: göstergeler çıkacak, adaptör kalacak) |
| `util/MotorSesi`, `MotorLive`, `MotorLoops`, `MotorDrive`, `MotorMix` + `assets/motor/` | ses motoru (WebAudio motor simülasyonu MIT, kayıtlı döngüler) | **paylaşılan** (Winulator'ın ses motoru) | korundu |
| `engine/EngineSound`, `EngineSim`, `EngineSynth`, `GrainEngine`, `SoundPacks` | eski yerel sentez; kenar paneli ve LauncherActivity kullanıyor | evet | faz 2'de MotorSesi'ye bağlanıp silinecek |
| `catarapatara/Obd`, `util/ObdHub`, `AdapterProfile` | OBD iletişimi | **paylaşılan** | dokunulmadı |
| `util/TripLog` | sürüş kaydı (telemetri kaynağı) | paylaşılan | dokunulmadı |

## Winulator katmanları (tek sayfa `assets/themes/winulator.html` + mevcut köprü)
- **Veri merkezi (H/HIST):** her değer `{v, src}`; kaynak türleri: ECU, HESAP, TAHMİN, SİMÜLE, KAYIT, YOK. Widget'lar yalnızca buradan okur; OBD'ye hiçbir widget doğrudan gitmez (adaptör yükü değişmez).
- **DRIVE:** ThemeScreen'in araç durumu (ObdHub) → veri merkezi, 2,5 Hz.
- **PLAY:** `Sim` (sanal motor): tam yük tork eğrisi, sürtünme/motor freni, turbo birinci dereceden gecikme, rölanti regülatörü, vites + araç kütlesi/hava direnci/yuvarlanma, otomatik vites ve vites geçiş süresi. Ses: `motorSet` / `motorPedal` ile MyDS ses motoru (hoparlör).
- **LAB:** aynı fizik; tam yük eğrisi (P = T·n/9549), kuramsal 0–100, ne-olurdu (kütle, turbo, devir sınırı, son dişli).
- **Widget motoru:** 18 widget türü, ortam başına hazır düzenler, düzenleme (sırala, boyut S/M/L/XL/tam, çoğalt, kaldır, değer seç), düzenler tema ve ortam başına saklanır.
- **Görünüm:** `tema.css` belirteçleri; seçili temanın renk ve yazı tipini izler.

## Güvenlik
- Winulator araca, ECU'ya, kanbox'a hiçbir komut göndermez. PLAY/LAB hiçbir OBD isteği yapmaz.
- Arıza kodu silme yok.
