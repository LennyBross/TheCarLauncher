# Açık kaynak araştırması

| Proje | Ne | Lisans | Kullanım kararı |
|---|---|---|---|
| python-OBD | ELM327 ile canlı veri, kod okuma | GPL v2 | kod alınmadı (GPL); mod/PID davranışı referans |
| OBDb (obdb.community) | araç başına sinyal ve DTC tanımları | topluluk, depo başına | ileride PSA sinyalleri için okunabilir referans; kod gömülmedi |
| elm327-obdii | BLE ELM327, OBDb/WiCAN profilleri, gerilime bağlı yoklama | Apache 2.0 | fikir: akü korumalı yoklama (MyDS'te araç kapalıyken yavaşlama zaten var) |
| engine-sim (AngeTheGreat) | fizik tabanlı motor sesi simülasyonu | MIT (açık sürüm) | MyDS'teki canlı ses motoru (assets/motor) bu aileden; Winulator onu kullanıyor |
| enginesound (DasEtwas) | sentetik motor sesi, Rust | depo lisansı | fikir: döngü geçişlerinde çapraz geçiş |
| Vehicle Noise Synthesizer | devir ve yüke göre gerçek kayıtları granüler oynatma (Unity) | depo lisansı | fikir: yük ekseni (Winulator tablolarında var) |
| Procedural Engine Sounds Dataset + engine-order-analysis (Doerfler) | devir/tork açıklamalı sentetik motor sesleri, order analizi | CC BY-NC 4.0 | **kullanıldı**: order tabloları (kişisel, ticari olmayan); bkz. NOTICE_ENGINE_SOUNDS.md |
| Sonniss GDC 2023 | telifsiz ses efektleri (araç kayıtları dahil) | telifsiz, ham hâliyle yeniden dağıtılamaz | aday: Golf TDI, Dodge Ram, Scania kayıtları; henüz indirilmedi |
