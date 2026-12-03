# Eski DS4 3D modeli (yedek)

`ds4model-eski.js`: 5.13.3'e kadar MyDS'te kullanılan model (yaklaşık 45 bin üçgen, 1,8 MB).

Geri koymak için:

    git mv backup/3d/ds4model-eski.js app/src/main/assets/themes/3d/ds4model.js

Yeni model (5.13.3) kullanıcının verdiği "Citroen_DS4 - modified.glb" dosyasından üretildi:
- arka plaka yazısı düzeltildi, mavi şeride "TR" kondu
- camlar tamamen siyah, iç döşeme çıkarıldı
- tavan spoyleri beyaz
- yaklaşık 219 bin üçgene indirildi, metre ölçeğinde ve önü +X yönünde, gövde malzemesinin adı `body`

`foto/`: eski modelden çekilmiş yedek stüdyo fotoğrafları (c0_*.webp). WebGL çalışmazsa gösterilen bu fotoğraflar 5.13.4'te yeni modelden yeniden çekildi.
