# Winulator test raporu (faz 1)

Masada (gerçek araç yok):
- CI derlemesi.
- Sayfa JS sözdizimi (`node --check`).
- Playwright ile 1280×720 görüntü: DRIVE (Modern, Stock), PLAY (DS Live; gaz pedalına 1,5 sn basılı tutma → devir 780'den ~4000'e çıktı, boşta), LAB (DS4+; dyno eğrisi tork 270 Nm @ ~1750, güç ~109 hp @ ~3580).
- Sahte araç verisiyle kaynak etiketleri: ECU / HESAP / TAHMİN / YOK doğru gösterildi.

Araçta denenmedi:
- Gerçek OBD verisiyle DRIVE, sürüş sesi, PLAY sesi (hoparlör), dokunmatik pedal, performans (Mali GPU).

Bilinen fark:
- Kuramsal 0–100 (vites geçiş süresiyle) fabrika 12,4 sn'den biraz kısa çıkabilir: vites oranları ve hava direnci tahmin.
