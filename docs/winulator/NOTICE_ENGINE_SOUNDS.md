# Veri motorlarının kaynağı

`app/src/main/assets/themes/winulator-orders.json` dosyası, aşağıdaki veri setinden MyDS tarafından hesaplanan motor harmoniği (order) tablolarını içerir. Ham ses dosyaları uygulamada ya da bu depoda yer almaz.

- Procedural Engine Sounds Dataset — Robin Doerfler, Zenodo, DOI 10.5281/zenodo.16883336
- Yöntem: R. Doerfler, L. Wyse, "Analysis-Driven Procedural Generation of an Engine Sound Dataset with Embedded Control Annotations", arXiv:2603.07584 (EUSIPCO 2026)
- Lisans: CC BY-NC 4.0. Ticari olmayan, kişisel kullanım. Tablolar bu lisansla paylaşılır.

Hesaplama: `docs/winulator/order_analysis.py` (her setten 5 dosya; 0,5–12 order, 750–7000 d/d, yüklü/yüksüz).
Doğrulama: tablodan yeniden üretilen sesin order profili, özgün dosyayla kare başına ortanca korelasyon 0,88 (A) ve 0,99 (F).
