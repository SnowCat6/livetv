# Кадры стенда съёмки

Автор: SnowCat · 2026-11-03.

Подготовленные картинки «эфира» для стенда съёмки скриншотов
(`--es livetv_open shoot`). Каталог подключён к сборкам `debug` и `universal`
через `sourceSets` в `app/build.gradle` и в магазинную сборку не входит.

| Файл | Что изображает | Размер |
|------|----------------|--------|
| `film-night.jpg` | кадр художественного фильма: ночная улица после дождя, человек в пальто спиной к камере, тёплый свет фонарей, анаморфотные блики | 1920×1080, RGB, ~350 КБ |
| `film-day.jpg` | кадр художественного фильма: деревенская кухня днём, стол с чайником и хлебом, свет из окна, сад за окном | 1920×1080, RGB, ~320 КБ |

Стенд чередует кадры по номеру канала, чтобы разные каналы выглядели разными
передачами. Для радиоканалов картинка не подкладывается: экран радио показывает
эквалайзер на штатном фоне.

## Как получить заново

Кадры сгенерированы как оригинальные сцены без узнаваемых актёров, логотипов и
знаков. Промпт (киношный вид обязателен):

- `film-night.jpg` — «Cinematic film still, 35mm anamorphic feature-film look,
  16:9 broadcast frame. Night city street after rain: a lone man in a dark wool
  coat seen from behind under a warm amber streetlight, wet asphalt reflecting
  red and cyan neon, shallow depth of field, anamorphic flares, film grain,
  teal-and-orange grading. No text, no logos, no watermarks.»
- `film-day.jpg` — «Cinematic feature-film still, 35mm anamorphic, 16:9. Daytime
  interior: wide wooden kitchen table near a tall window, morning light, dust in
  the beams, kettle and loaf of bread, orchard outside. Natural warm grading,
  shallow depth of field, film grain. No people, no text, no logos.»

Размер и формат для сборки:

```bash
ffmpeg -y -i источник.png \
  -vf "scale=1920:1080:force_original_aspect_ratio=increase,crop=1920:1080" \
  -q:v 3 app/src/demo/assets/shoot/film-night.jpg
```

Требования: ровно 16:9, без текста и водяных знаков, без узнаваемой чужой
кинопродукции; JPEG нужен вместо PNG — два кадра PNG добавили бы отладочной
сборке ~5,6 МБ вместо 0,7 МБ.
