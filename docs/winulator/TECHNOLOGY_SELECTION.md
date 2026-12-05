# Teknoloji seçimi

- **Arayüz:** mevcut MyDS mimarisi (WebView sayfası + Java köprüsü). Compose'a geçiş gerekmedi; temalar ve widget'lar tek sayfada, `tema.css` belirteçleriyle.
- **Ses (DRIVE, araç devriyle):** mevcut MotorSesi (WebAudio motor simülasyonu, MIT + kayıtlı döngüler). Oboe/AAudio gibi yerel motor eklenmedi; teypte ek NDK kodu ve risk getirirdi.
- **Ses (PLAY, veri motorları):** sayfa içinde WebAudio ScriptProcessor ile harmonik + gürültü sentezi (24 order + 4 bant). AudioWorklet daha düşük gecikmeli ama eski WebView'larda sorunlu; ScriptProcessor 2048 örnek (~43 ms) seçildi.
- **Fizik:** JS, belgelenmiş bağıntılar (P = T·n/9549, hava direnci ½ρCdAv², yuvarlanma CrrMg), birinci dereceden turbo gecikmesi.
- **Teşhis:** mevcut ELM327 oturumu içinde salt okunur 03/07/0A ve PID 01 (hazırlık). Silme, aktüatör ya da kodlama yok.
- **Telemetri:** mevcut TripLog JSONL; oynatma sayfada, CSV dönüştürme teypte.
