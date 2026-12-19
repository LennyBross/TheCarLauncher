Motor sesi cards (app/src/main/assets/themes/motorart). Our own drawings, no real car designs or brand marks.

  python3 gen.py svg && node render.mjs svg png && python3 post.py png webp
  (then copy webp/*.webp and webp/meta.json; meta also carries each car box, added by a short script)
