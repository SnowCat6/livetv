# LiveTV

[![License](https://img.shields.io/badge/license-Apache--2.0-blue?style=flat-square)](LICENSE)
[![Android](https://img.shields.io/badge/Android-5.0%2B%20(API%2021)-green?style=flat-square)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-purple?style=flat-square)](https://kotlinlang.org)
[![Version](https://img.shields.io/badge/version-1.9%20(19)-brightgreen?style=flat-square)](https://github.com/SnowCat6/livetv/releases)
[![AI-friendly](https://img.shields.io/badge/AI--friendly-llms.txt%20%2B%20AGENTS.md-important?style=flat-square)](llms.txt)
[![RuStore](https://img.shields.io/badge/RuStore-скачать-6f2cff?style=flat-square)](https://www.rustore.ru/catalog/app/ru.vpro.android.livetv)

> Автор: SnowCat

**English.** LiveTV is an over-the-air TV player for Android TV (DVB-T/T2 through the
Android TV Input Framework, Leanback UI) with a LAN remote-control companion for
phones. 100% Kotlin, Apache-2.0. AI-friendly: [llms.txt](llms.txt) ·
[AGENTS.md](AGENTS.md).

Эфирное телевидение на Android TV и пульт для него на телефоне. Версия **1.9
(versionCode 19)**. Весь код — Kotlin, без Java-исходников и без нативных
библиотек; релизная сборка идёт через R8 (`minify` + `shrink`).

Телевизор показывает эфирный канал сразу после запуска: программа передач,
избранное, цифровое радио, управление пультом. Телефон — пульт дистанционного
управления этим телевизором по домашней сети: канал, программа, избранное и
настройки; видео на телефоне не воспроизводится.

## Скриншоты

**Телевизор, Android TV 1080p — кадры сняты с этой сборки:**

| Эфир | Программа передач | Список каналов |
|---|---|---|
| ![Эфир на телевизоре](screenshots/tv-live.jpg) | ![Программа передач](screenshots/tv-guide.jpg) | ![Список каналов](screenshots/tv-channels.jpg) |
| **Избранные передачи** | **Настройки** | **Цифровое радио** |
| ![Избранные передачи](screenshots/tv-favourites.jpg) | ![Настройки](screenshots/tv-settings.jpg) | ![Цифровое радио](screenshots/tv-radio.jpg) |
| **Доступность** | **О программе и игре** | **Пульт на телефоне** |
| ![Доступность](screenshots/tv-accessibility.jpg) | ![О программе и игре](screenshots/tv-about.jpg) | ![Пульт на телефоне](screenshots/phone-app.jpg) |

Полоса канала, сетка программы и панели на телевизионных кадрах — интерфейс
поверх живого эфира; телефонный кадр снят в портрете 1080×1920.

## Быстрый старт

Нужен только `python3` версии **3.8 или новее** — он участвует в сборке
(SVG-иконки конвертируются в векторный формат Android именно скриптом на Python).

```bash
git clone https://github.com/SnowCat6/livetv.git livetv
cd livetv
./build.sh doctor      # что есть в окружении и чего не хватает
./build.sh release     # при нехватке — вопрос → загрузка → сборка
```

При первой сборке на чистой машине контур сборки сам доустанавливает недостающее
в каталог `.tools/` **внутри клона** (удалив клон, вы удаляете и всё это):

| Компонент | Откуда | Примерный размер |
|---|---|---|
| JDK 17 (Temurin) | `api.adoptium.net` | ≈ 180 МБ |
| Android cmdline-tools | `dl.google.com/android/repository` | ≈ 130 МБ |
| `platforms;android-34`, `build-tools;34.0.0`, `platform-tools` | `sdkmanager` (соглашение с лицензией спрашивается отдельно) | ≈ 150 МБ |
| Gradle 8.x | `services.gradle.org` — скачивает сам `gradlew` | ≈ 130 МБ |

Ни одна загрузка не начинается без ответа в терминале. Для автоматизации есть
`--yes` (или `LIVETV_ASSUME_YES=1`), для отказа от сети — `LIVETV_NO_BOOTSTRAP=1`
(собрать на том, что уже установлено) и `python3 tools/bootstrap.py check --offline`.
Первый прогон на пустом кэше — 5–15 минут.

Если JDK и Android SDK уже стоят, ничего не скачивается: окружение подхватывается
из `JAVA_HOME`, `ANDROID_HOME` (или домашнего каталога SDK) и остаётся нетронутым.

## Команды

Единственная точка входа — корневой `./build.sh`; прямого вызова Gradle из рабочего
дерева не требуется (промежуточные файлы и так пишутся в системный temp).

```bash
./build.sh info                 # карточка проекта (YAML)
./build.sh doctor               # проверка окружения сборки, ничего не устанавливает
./build.sh build                # отладочный APK
./build.sh test                 # юнит-проверки чистой логики
./build.sh release              # ТВ APK + AAB и универсальный APK в publication/artifacts
./build.sh mobile               # телефонный APK
./build.sh universal            # один APK: телефон или телевизор выбирается при запуске
./build.sh install tv|mobile    # ровно одна копия LiveTV на устройстве
./build.sh check-localization   # полнота переводов (русский и английский)
./build.sh paths                # где лежат временные файлы и артефакты
./build.sh clean                # убрать временную сборку
```

## Что умеет приложение

Телевизор:

- эфирный канал сразу после запуска, первый кадр — порядка 50–100 мс;
- программа передач сеткой, ←/→ — выбор передачи, ↑/↓ — канал, OK — диалог
  передачи; на краю списка шаг упирается, а не перескакивает кольцом;
- избранное: долгое OK (≥ 500 мс) ставит или снимает звезду на канале и на
  передаче; короткое OK звезду не трогает;
- напоминания о начале избранной передачи — плашка на экране телевизора
  (фоновых служб и системных уведомлений у ТВ-сборки нет намеренно);
- необязательное «Дополнение из IPTV» (выключено по умолчанию): открытый каталог
  iptv-org и программа epg.pw **дополняют** сведения о тюнерном канале и заполняют
  промежутки сетки, но не замещают и не переписывают то, что получено из эфира;
  воспроизведения IPTV нет;
- «Мультивью» — экспериментальный режим для телевизоров с двумя тюнерами, из
  меню настроек скрыт.

Телефон:

- пульт: каналы, программа, избранное, громкость телевизора (в том числе Mute без
  смены уровня), клавиши пульта;
- сопряжение по QR-коду или адресом и 8-значным кодом (код живёт 5 минут),
  пара переживает перезапуск обеих сторон;
- системные уведомления о начале избранной передачи — только на телефоне;
- список каналов и программа сохраняются на диске и при потере связи.

## Чего в этой ветке нет

Публичная ветка содержит код Android, корневой контур сборки и инструменты
bootstrap. Здесь нет:

- внутренней документации, дизайн-системы, планов и замеров (`docs/`);
- публикационного пакета магазинов (`publication/`);
- кадров «как из фильма» для стенда съёмки скриншотов — сам код стенда остался,
  при отсутствии файлов он честно сообщает «кадры не найдены в assets» и не
  влияет на сборку.

## Сборки и пакеты

| Программа | Пакет | Артефакт | Назначение |
|---|---|---|---|
| ТВ | `ru.vpro.android.livetv.tv` | `livetv-tv.apk`, `livetv-tv.aab` | Android TV / Google TV |
| Телефон | `ru.vpro.android.livetv.mobile` | `livetv-mobile.apk` | пульт для телевизора |
| Универсальная | `ru.vpro.android.livetv` | `livetv-universe.apk` | один APK на оба экрана, не для магазина |
| Отладочная | `ru.vpro.android.livetv.debug` | `livetv-debug.apk` | разработка и стенд съёмки |

Требования: Android 5.0 (API 21) минимум, Android 6.0 (API 23) для полного
функционала, `compileSdk`/`targetSdk` 34.

Готовая сборка — в RuStore: <https://www.rustore.ru/catalog/app/ru.vpro.android.livetv>.
Версия в магазине может отставать от этого репозитория; собирать из исходников
можно в любой момент по §Быстрый старт.

## Подпись релиза

Ключа в репозитории нет — и не будет. `assembleRelease` читает параметры из
файла, путь к которому задаётся переменной `LIVETV_RELEASE_PROPERTIES`; если
переменная не задана, берётся путь из `build.gradle` (по умолчанию — файл в
домашнем каталоге, вне git). Если файла нет, release-сборка выходит без подписи;
для установки на устройство и выгрузки в магазин подпись нужна.

```bash
keytool -genkeypair -keystore ~/livetv-release.jks -alias livetv \
        -keyalg RSA -keysize 2048 -validity 10000
cat > ~/.livetv/release.properties <<'CONF'
storeFile=livetv-release.jks
storePassword=…
keyAlias=livetv
keyPassword=…
CONF
LIVETV_RELEASE_PROPERTIES=~/.livetv/release.properties ./build.sh release
```

Значение `storeFile` разрешается относительно каталога с `app/build.gradle`,
поэтому его можно задать абсолютным путём до своего ключа — главное, чтобы и сам
ключ, и этот файл не попали в git.

Права на файл — `600`, наружу он не попадает: `.gitignore` держит вне git
`local.properties`, `*.jks` и `*.keystore`.

## Работа с ИИ-агентами

Репозиторий подготовлен для агентного программирования и машинного чтения:

- [llms.txt](llms.txt) — краткий машинночитаемый индекс проекта в формате
  [llmstxt.org](https://llmstxt.org/): факты о версии, сборке и границах;
- [AGENTS.md](AGENTS.md) — «README для агентов» по открытому стандарту
  [agents.md](https://agents.md/) (используется в 60k+ открытых проектов): карта
  кода, команды проверок и границы правок.

Агенту не нужно обходить дерево: он читает два файла и сразу знает, где менять
тюнер (`tv/`), связку с телефоном (`link/`), хранилища (`store/`) и панели
(`ui/`), какими командами проверять правку и чего делать нельзя.

## Поддержать проект

Если проект полезен — поставьте звезду репозиторию: звёзды помогают другим
найти проект и показывают, что направление живое. Сообщения об ошибках и идеи —
в [Issues](https://github.com/SnowCat6/livetv/issues), обсуждения — в
[Discussions](https://github.com/SnowCat6/livetv/discussions).

## Лицензия и сторонние материалы

Код этого репозитория распространяется под **Apache License, Version 2.0** —
полный текст с указанием правообладателя в конце: [LICENSE](LICENSE). Каталог
каналов, источник программы передач и средства сборки остаются под своими
лицензиями и условиями: их перечень — [NOTICE](NOTICE). Лицензия не даёт право
использовать имя и оформление приложения (бренд).

## Структура

```
build.sh                     единая точка входа сборки
tools/                       bootstrap окружения, охранители состава, снимок в публичную ветку
platforms/
  README.md                  контракт платформенной директории
  android/                   Gradle-проект: Kotlin, ресурсы, манифесты, wrapper, инструменты
publication/artifacts/       готовые релизы (создаётся сборкой, вне git)
.tools/                      установленный по согласию JDK и Android SDK (вне git)
```
