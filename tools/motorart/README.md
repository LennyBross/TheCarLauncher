Motor sesi cards (app/src/main/assets/themes/motorart).

Since 5.34.1 the cards are pictures supplied by the owner of this project (cropped and resized to
1280x540; meta.json holds each vehicle box and tailpipe for framing and the flame). The generator
here made the earlier drawn cards:

  python3 gen.py svg && node render.mjs svg png && python3 post.py png webp
