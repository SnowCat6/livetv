#!/usr/bin/env bash
# Контракт сборки LiveTV: единая точка входа проекта.
# Код платформ живёт в platforms/<platform>/; корень только делегирует.
# Промежуточные файлы — в системном temp, релизы — в publication/artifacts.
# Автор: SnowCat.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
ANDROID="$ROOT/platforms/android"
action="${1:-info}"
platform="${2:-android}"

# Корень промежуточной сборки. Проект лежит на медленном внешнем диске,
# поэтому Gradle пишет build/ и кэш конфигурации в системную временную
# директорию. Путь можно переопределить переменной LIVETV_BUILD_ROOT.
tmp_root="${TMPDIR:-/tmp}"
BUILD_ROOT="${LIVETV_BUILD_ROOT:-${tmp_root%/}/livetv}"
BUILD_ROOT="${BUILD_ROOT%/}"
ANDROID_BUILD="$BUILD_ROOT/android"
PROJECT_CACHE="$ANDROID_BUILD/project-cache"
DOCUMENTED_PLATFORMS="android yaos salute-tv tizen webos vidaa titan firetv roku tvos harmony aurora panasonic vestel foxxum whaleos vizio operator-stb"

# Готовые релизы для публикации: общий каталог, разложенный по платформам.
# Каждая программа живёт в своей директории, названной по программе — не по
# build-типу: у universal-сборки имя программы livetv-universe, и её релиз лежит
# в android/universe, а не в android/universal.
ARTIFACTS="$ROOT/publication/artifacts"
TV_DIR="$ARTIFACTS/android/tv"
MOBILE_DIR="$ARTIFACTS/android/mobile"
UNIVERSE_DIR="$ARTIFACTS/android/universe"

# Артефакты называются по программе, а не по служебному имени модуля «app»:
# livetv-tv / livetv-mobile / livetv-universe / livetv-debug. Имена задаёт
# build.gradle (programByBuildType); здесь — те же пути.
DEBUG_APK="$ANDROID_BUILD/app/outputs/apk/debug/livetv-debug.apk"
RELEASE_APK="$ANDROID_BUILD/app/outputs/apk/release/livetv-tv.apk"
PHONE_APK="$ANDROID_BUILD/app/outputs/apk/phone/livetv-mobile.apk"
UNIVERSAL_APK="$ANDROID_BUILD/app/outputs/apk/universal/livetv-universe.apk"
RELEASE_AAB="$ANDROID_BUILD/app/outputs/bundle/release/app-release.aab"

# Gradle читает тот же путь через build.gradle.
export LIVETV_BUILD_ROOT="$BUILD_ROOT"

cmd_info() {
  cat <<'YAML'
name: livetv
stack: [kotlin, android, gradle]
platforms: [android]
shared: []
documented_platforms: [android, yaos, salute-tv, tizen, webos, vidaa, titan, firetv, roku, tvos, harmony, aurora, panasonic, vestel, foxxum, whaleos, vizio, operator-stb]
first_wave: [android, yaos, salute-tv]
status: active
programs:
  - {id: tv,        package: ru.vpro.android.livetv.tv,        artifact: livetv-tv,        build: release,   store: rustore-tv}
  - {id: mobile,    package: ru.vpro.android.livetv.mobile,    artifact: livetv-mobile,    build: phone,     store: rustore-mobile}
  - {id: universe,  package: ru.vpro.android.livetv,           artifact: livetv-universe,  build: universal, store: none}
  - {id: debug,     package: ru.vpro.android.livetv.debug,     artifact: livetv-debug,     build: debug,     store: none}
build:
  intermediate: system-temp
  artifacts: publication/artifacts/<platform>/<program>.<apk|aab>
capabilities:
  - assemble-debug
  - install
  - assemble-release
  - assemble-phone
  - assemble-universal
  - check-localization
  - measure
  - publication-check
  - game
  - game-shortcut
  - screen
  - screen-shortcut
YAML
}

# --- Игра на телевизоре ----------------------------------------------------
# Приложение принимает аргумент запуска `--es livetv_open game` (или действие
# ru.vpro.android.livetv.action.GAME): экран «О программе» открывается, и
# корабль стартует с площадки сам. Тот же интент кладётся в ярлык.
ADB="${ADB:-adb}"

# --- Семейство пакетов и правило «одной копии» ------------------------------
# Одна кодбаза, четыре отдельных приложения:
#
#   ru.vpro.android.livetv.tv         — ТВ (сборка release, карточка «Только для ТВ»)
#   ru.vpro.android.livetv.mobile     — телефон и планшет (сборка phone)
#   ru.vpro.android.livetv.debug      — отладочная сборка (сборка debug)
#   ru.vpro.android.livetv            — универсальный APK (сборка universal, не для
#                                       магазина): базовый идентификатор семейства
#                                       носит он. Под этим же пакетом на устройствах
#                                       и в магазине живут сборки до перехода на
#                                       семейства (опубликованная телефонная 1.8),
#                                       поэтому пакет двоякий, и `install` снимает
#                                       его как брата с отдельным предупреждением.
#
# Разные пакеты система считает разными приложениями: установка одной сборки
# никогда не вытесняет другую — из-за общего базового пакета раньше и
# «появлялись две копии LiveTV» на телевизоре. Единственная точка установки —
# `./build.sh install`: она ставит выбранный вариант и убирает пакетов-братьев,
# оставляя на устройстве ровно одну, свежую копию. Всё остальное (запуск игры,
# живой экран) работает с тем пакетом, который реально установлен.
BASE_PACKAGE="ru.vpro.android.livetv"
TV_PACKAGE="$BASE_PACKAGE.tv"
MOBILE_PACKAGE="$BASE_PACKAGE.mobile"
DEBUG_PACKAGE="$BASE_PACKAGE.debug"
# Универсальная сборка держит базовый идентификатор без суффикса.
UNIVERSE_PACKAGE="$BASE_PACKAGE"

# Порядок обхода: сначала свои сборки (отладочная, затем универсальная на
# базовом пакете), затем магазинные.
LIVETV_PACKAGES="$DEBUG_PACKAGE $UNIVERSE_PACKAGE $TV_PACKAGE $MOBILE_PACKAGE"

# Имя программы варианта: оно же имя артефакта без расширения.
program_of_variant() {
  case "$1" in
    debug)               echo "livetv-debug" ;;
    tv|release)          echo "livetv-tv" ;;
    mobile|phone)        echo "livetv-mobile" ;;
    universal)           echo "livetv-universe" ;;
    *) return 1 ;;
  esac
}

package_of_variant() {
  case "$1" in
    tv|release)     echo "$TV_PACKAGE" ;;
    mobile|phone)   echo "$MOBILE_PACKAGE" ;;
    universal)      echo "$UNIVERSE_PACKAGE" ;;
    debug)          echo "$DEBUG_PACKAGE" ;;
    *) return 1 ;;
  esac
}

# Активность запуска пакета. В мобильной сборке MainActivity вырезан манифестом
# (src/phone/AndroidManifest.xml), поэтому у …mobile стартовать должен
# PhoneActivity. Базовый пакет носит универсальная сборка — там MainActivity
# есть (её иконка в лончере телевизора, диспетчер UniversalActivity выбирает
# экран на телефоне), поэтому для базового пакета оставляем MainActivity.
launch_activity_of_package() {
  case "$1" in
    "$MOBILE_PACKAGE") echo "PhoneActivity" ;;
    *)                 echo "MainActivity" ;;
  esac
}

# Полное имя компонента для запуска.
#
# Сокращение «$pkg/.MainActivity» верно только для пакета, совпадающего с
# namespace. У всех сборок семейства пакет с суффиксом (…livetv.tv), а класс
# живёт в namespace ru.vpro.android.livetv: сокращение подставило бы
# ru.vpro.android.livetv.tv.MainActivity, и am start молча падало с «Activity
# class does not exist». Поэтому имя класса всегда пишется целиком.
component_of_package() {
  echo "$1/ru.vpro.android.livetv.$(launch_activity_of_package "$1")"
}

# Все установленные пакеты семейства на устройстве.
installed_packages() {
  local adb="$1" serial="$2" candidate found=""
  for candidate in $LIVETV_PACKAGES; do
    if "$adb" -s "$serial" shell pm list packages "$candidate" 2>/dev/null \
        | tr -d '\r' | grep -qx "package:$candidate"; then
      found="$found $candidate"
    fi
  done
  printf '%s\n' "${found# }"
}

# Пакет, который нужно запускать: первый установленный в порядке LIVETV_PACKAGES.
running_package() {
  local installed="$1" candidate
  for candidate in $LIVETV_PACKAGES; do
    case " $installed " in
      *" $candidate "*) echo "$candidate"; return 0 ;;
    esac
  done
  return 1
}

# Имя программы по пакету — для сообщений и ярлыков. Базовый пакет носит
# универсальная сборка; сборки до перехода на семейства лежали под ним же, так
# что его снятие `install` отмечает отдельным предупреждением.
program_of_package() {
  case "$1" in
    "$TV_PACKAGE")       echo "livetv-tv" ;;
    "$MOBILE_PACKAGE")   echo "livetv-mobile" ;;
    "$DEBUG_PACKAGE")    echo "livetv-debug" ;;
    "$BASE_PACKAGE")     echo "livetv-universe" ;;
    *)                   echo "livetv (пакет вне семейства)" ;;
  esac
}

cmd_game() {
  local adb serial pkg
  adb="$(find_adb)" || {
    echo "adb не найден: установите platform-tools или передайте ADB=/путь/к/adb" >&2
    exit 1
  }
  serial="$(pick_device "$adb")" || {
    echo "нет подключённого ТВ: задайте ANDROID_SERIAL=<адрес:порт>" >&2
    exit 1
  }
  pkg="$(running_package "$(installed_packages "$adb" "$serial")")" || {
    echo "LiveTV на $serial не установлен: выполните ./build.sh install" >&2
    exit 1
  }
  "$adb" -s "$serial" shell am start -n "$(component_of_package "$pkg")" --es livetv_open game
  echo "игра запущена на $serial: $(program_of_package "$pkg") · $pkg"
}

find_adb() {
  local candidate
  for candidate in "$ADB" "$HOME/Library/Android/sdk/platform-tools/adb" \
      /opt/homebrew/bin/adb /usr/local/bin/adb; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
      echo "$candidate"
      return 0
    fi
    if command -v "$candidate" >/dev/null 2>&1; then
      command -v "$candidate"
      return 0
    fi
  done
  return 1
}

# Устройство для запуска: ANDROID_SERIAL, затем сохранённый выбор, затем
# единственное подключённое. Ярлык на Рабочем столе дополнительно спрашивает.
SERIAL_FILE="$HOME/.livetv-game-serial"

devices_list() {
  "$1" devices | awk 'NR>1 && $2=="device" {print $1}'
}

pick_device() {
  local adb="$1" list count saved
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    echo "$ANDROID_SERIAL"
    return 0
  fi
  list="$(devices_list "$adb")"
  count="$(printf '%s\n' "$list" | grep -c .)"
  saved="$(cat "$SERIAL_FILE" 2>/dev/null || true)"
  if [ -n "$saved" ] && printf '%s\n' "$list" | grep -qx "$saved"; then
    echo "$saved"
    return 0
  fi
  if [ "$count" -eq 1 ]; then
    printf '%s\n' "$list"
    return 0
  fi
  if [ "$count" -gt 1 ]; then
    printf '%s\n' "$list" | head -1
    return 0
  fi
  return 1
}

# Двойной клик по иконке на Рабочем столе macOS — игра на телевизоре.
# Скрипт внутри ярлыка ищет adb и подключённое устройство и честно говорит,
# чего не хватает, вместо молчаливого провала.
cmd_game_shortcut() {
  local app="$HOME/Desktop/LiveTV Game.app" bin icon png tmp
  bin="$app/Contents/MacOS/LiveTVGame"
  mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"

  cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key><string>LiveTVGame</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleName</key><string>LiveTV Game</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.8</string>
  <key>LSMinimumSystemVersion</key><string>10.13</string>
  <key>LSUIElement</key><true/>
</dict>
</plist>
PLIST
  printf 'APPL????' > "$app/Contents/PkgInfo"

  cat > "$bin" <<'LAUNCH'
#!/bin/bash
# Запуск игры LiveTV на подключённом телевизоре. Автор: SnowCat.
alert() {
  /usr/bin/osascript -e "display dialog \"$1\" buttons {\"Понятно\"}"
    >/dev/null 2>&1 || printf '%s\n' "$1" >&2
}
adb=""
for candidate in "${ADB:-}" "$(command -v adb 2>/dev/null)" \
    "$HOME/Library/Android/sdk/platform-tools/adb" \
    /opt/homebrew/bin/adb /usr/local/bin/adb; do
  if [ -n "$candidate" ] && [ -x "$candidate" ]; then adb="$candidate"; break; fi
done
if [ -z "$adb" ]; then
  alert "Не найден adb (Android platform-tools). Установите SDK или задайте ADB=/путь/к/adb."
  exit 1
fi
list="$("$adb" devices | awk 'NR>1 && $2=="device" {print $1}')"
serial="${ANDROID_SERIAL:-}"
saved="$(cat "$HOME/.livetv-game-serial" 2>/dev/null)"
count="$(printf '%s\n' "$list" | grep -c .)"
if [ -z "$serial" ] && [ -n "$saved" ] && printf '%s\n' "$list" | grep -qx "$saved"; then
  serial="$saved"
fi
if [ -z "$serial" ] && [ "$count" -eq 1 ]; then
  serial="$(printf '%s\n' "$list")"
fi
if [ -z "$serial" ] && [ "$count" -gt 1 ]; then
  # Устройств несколько: спрашиваем один раз и запоминаем ответ.
  options="$(printf '%s\n' "$list" | sed 's/.*/"&",/' | sed 's/,$//')"
  serial="$(/usr/bin/osascript -e "choose from list [$options] with prompt \"Где запустить игру?\"" 2>/dev/null)"
  [ "$serial" = "false" ] && exit 1
fi
if [ -z "$serial" ]; then
  alert "Телевизор не подключён. Включите отладку по сети и выполните: adb connect <адрес-ТВ>:5555"
  exit 1
fi
printf '%s\n' "$serial" > "$HOME/.livetv-game-serial"
# Ярлык обязан запустить тот пакет семейства, который реально стоит на ТВ.
# Порядок тот же, что в build.sh: сначала отладочная сборка, затем универсальная
# на базовом пакете, затем магазинные (ТВ, телефон).
found=""
for candidate in ru.vpro.android.livetv.debug ru.vpro.android.livetv \
    ru.vpro.android.livetv.tv ru.vpro.android.livetv.mobile; do
  if "$adb" -s "$serial" shell pm list packages "$candidate" 2>/dev/null \
      | tr -d '\r' | grep -qx "package:$candidate"; then
    found="$candidate"; break
  fi
done
pkg="$found"
if [ -z "$pkg" ]; then
  alert "На $serial нет LiveTV: выполните ./build.sh install"
  exit 1
fi
# Имя класса пишется целиком: пакет семейства не совпадает с namespace, а
# сокращение «$pkg/.MainActivity» дало бы несуществующий класс. В мобильной
# сборке MainActivity вырезан манифестом — там запускается PhoneActivity.
case "$pkg" in
  ru.vpro.android.livetv.mobile) activity="PhoneActivity" ;;
  *)                             activity="MainActivity" ;;
esac
"$adb" -s "$serial" shell am start -n "$pkg/ru.vpro.android.livetv.$activity" \
    --es livetv_open game >/dev/null
LAUNCH
  chmod +x "$bin"

  # Иконку берём из знака приложения: тот же png, что и в документации.
  png="$ROOT/docs/media/app-icon.png"
  if [ -f "$png" ] && command -v sips >/dev/null 2>&1 && command -v iconutil >/dev/null 2>&1; then
    tmp="$(mktemp -d)"
    icon="$tmp/AppIcon.iconset"
    mkdir -p "$icon"
    for size in 16 32 128 256 512; do
      sips -z "$size" "$size" "$png" --out "$icon/icon_${size}x${size}.png" >/dev/null 2>&1 || true
      sips -z "$((size * 2))" "$((size * 2))" "$png" \
        --out "$icon/icon_${size}x${size}@2x.png" >/dev/null 2>&1 || true
    done
    iconutil -c icns "$icon" -o "$app/Contents/Resources/AppIcon.icns" >/dev/null 2>&1 || true
    rm -rf "$tmp"
  fi

  /usr/bin/touch "$app"
  echo "ярлык: $app"
  echo "двойной клик по иконке запускает игру на подключённом ТВ"
}

# --- Живой экран телевизора на маке ------------------------------------------
# Живой экран ТВ нужен, чтобы не ходить к телевизору во время отладки интерфейса.
# Кадр берёт scrcpy: он поднимает на устройстве свой сервер по ADB и показывает
# экран в окне на маке. Отдельный «демон» на ТВ для этого не ставится — scrcpy
# поднимает сервер сам и убирает его при выходе.
#
# Важно: видно интерфейс приложения, меню и диалоги, а эфирное видео — чёрное.
# TvView на этом ТВ выводит картинку аппаратным оверлеем (sideband), который не
# попадает ни в какой программный захват; по той же причине `adb shell screencap`
# возвращает пустой файл. Для кадров эфира служит отладочный снимок приложения
# (`settings put global livetv_ui_snapshot N`).
find_scrcpy() {
  local candidate
  for candidate in "${SCRCPY:-}" "$(command -v scrcpy 2>/dev/null)" \
      /opt/homebrew/bin/scrcpy /usr/local/bin/scrcpy; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
      echo "$candidate"
      return 0
    fi
  done
  return 1
}

cmd_screen() {
  local adb serial tool
  if ! tool="$(find_scrcpy)"; then
    echo "scrcpy не найден: установите 'brew install scrcpy' или задайте SCRCPY=/путь/к/scrcpy" >&2
    exit 1
  fi
  adb="$(find_adb)" || {
    echo "adb не найден: установите platform-tools или задайте ADB=/путь/к/adb" >&2
    exit 1
  }
  serial="$(pick_device "$adb")" || {
    echo "нет подключённого устройства: задайте ANDROID_SERIAL=<адрес:порт>" >&2
    exit 1
  }
  echo "живой экран ТВ: $serial · интерфейс виден, эфирное видео будет чёрным"
  # Только просмотр: зеркало не перехватывает пульт и не мешает смотреть ТВ.
  # Управление — './build.sh screen --control'. ANDROID_SERIAL нужен, чтобы
  # внутренние вызовы adb внутри scrcpy не спотыкались о несколько устройств.
  ANDROID_SERIAL="$serial" exec "$tool" -s "$serial" \
      --window-title "Экран ТВ · $serial" \
      --no-control --video-bit-rate 8M --max-fps 30 "$@"
}

# Ярлык на рабочем столе: двойной клик открывает окно с живым экраном ТВ.
cmd_screen_shortcut() {
  local app="$HOME/Desktop/ТВ Экран.app" bin
  bin="$app/Contents/MacOS/TvScreen"
  mkdir -p "$app/Contents/MacOS" "$app/Contents/Resources"

  cat > "$app/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>CFBundleExecutable</key><string>TvScreen</string>
  <key>CFBundleIconFile</key><string>AppIcon</string>
  <key>CFBundleName</key><string>ТВ Экран</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>1.0</string>
  <key>LSMinimumSystemVersion</key><string>10.13</string>
  <key>LSUIElement</key><true/>
</dict>
</plist>
PLIST
  printf 'APPL????' > "$app/Contents/PkgInfo"

  cat > "$bin" <<'LAUNCH'
#!/bin/bash
# Живой экран телевизора в окне на маке (scrcpy поверх сетевого ADB).
# Автор: SnowCat.
alert() {
  /usr/bin/osascript -e "display dialog \"$1\" buttons {\"Понятно\"}"
    >/dev/null 2>&1 || printf '%s\n' "$1" >&2
}
adb=""
for candidate in "${ADB:-}" "$(command -v adb 2>/dev/null)" \
    "$HOME/Library/Android/sdk/platform-tools/adb" \
    /opt/homebrew/bin/adb /usr/local/bin/adb; do
  if [ -n "$candidate" ] && [ -x "$candidate" ]; then adb="$candidate"; break; fi
done
if [ -z "$adb" ]; then
  alert "Не найден adb (Android platform-tools). Установите SDK или задайте ADB=/путь/к/adb."
  exit 1
fi
tool=""
for candidate in "${SCRCPY:-}" "$(command -v scrcpy 2>/dev/null)" \
    /opt/homebrew/bin/scrcpy /usr/local/bin/scrcpy; do
  if [ -n "$candidate" ] && [ -x "$candidate" ]; then tool="$candidate"; break; fi
done
if [ -z "$tool" ]; then
  alert "Не найден scrcpy. Установите: brew install scrcpy"
  exit 1
fi
list="$("$adb" devices | awk 'NR>1 && $2=="device" {print $1}')"
# Тот же файл адреса, что у ярлика игры: один раз выбранный ТВ запоминается.
serial="${ANDROID_SERIAL:-}"
saved="$(cat "$HOME/.livetv-game-serial" 2>/dev/null)"
count="$(printf '%s\n' "$list" | grep -c .)"
if [ -z "$serial" ] && [ -n "$saved" ] && printf '%s\n' "$list" | grep -qx "$saved"; then
  serial="$saved"
fi
if [ -z "$serial" ] && [ "$count" -eq 1 ]; then
  serial="$(printf '%s\n' "$list")"
fi
if [ -z "$serial" ] && [ "$count" -gt 1 ]; then
  options="$(printf '%s\n' "$list" | sed 's/.*/"&",/' | sed 's/,$//')"
  serial="$(/usr/bin/osascript -e "choose from list [$options] with prompt \"Экран какого устройства показывать?\"" 2>/dev/null)"
  [ "$serial" = "false" ] && exit 1
fi
if [ -z "$serial" ]; then
  alert "Телевизор не подключён. Включите отладку по сети и выполните: adb connect <адрес-ТВ>:5555"
  exit 1
fi
printf '%s\n' "$serial" > "$HOME/.livetv-game-serial"
# Только просмотр: пульт остаётся у телевизора. ANDROID_SERIAL убирает ошибку
# «more than one device/emulator», когда к маке подключено ещё что-то.
ANDROID_SERIAL="$serial" exec "$tool" -s "$serial" --window-title "Экран ТВ · $serial" \
    --no-control --video-bit-rate 8M --max-fps 30
LAUNCH
  chmod +x "$bin"

  local png tmp icon size
  png="$ROOT/docs/media/app-icon.png"
  if [ -f "$png" ] && command -v sips >/dev/null 2>&1 && command -v iconutil >/dev/null 2>&1; then
    tmp="$(mktemp -d)"
    icon="$tmp/AppIcon.iconset"
    mkdir -p "$icon"
    for size in 16 32 128 256 512; do
      sips -z "$size" "$size" "$png" --out "$icon/icon_${size}x${size}.png" >/dev/null 2>&1 || true
      sips -z "$((size * 2))" "$((size * 2))" "$png" \
          --out "$icon/icon_${size}x${size}@2x.png" >/dev/null 2>&1 || true
    done
    iconutil -c icns "$icon" -o "$app/Contents/Resources/AppIcon.icns" >/dev/null 2>&1 || true
    rm -rf "$tmp"
  fi

  /usr/bin/touch "$app"
  echo "ярлык: $app"
  echo "двойной клик по иконке открывает окно с живым экраном ТВ"
}

android_gradle() {
  mkdir -p "$PROJECT_CACHE"
  ( cd "$ANDROID" && ./gradlew --project-cache-dir "$PROJECT_CACHE" "$@" )
}

# --- окружение сборки -------------------------------------------------------
# На чистой машине клона JDK и Android SDK нет, а прямого вызова Gradle из
# рабочего дерева норма доски не допускает. Поэтому единственная точка входа
# сама доводит окружение: проверяет `.tools/env.sh` и живой набор компонентов,
# спрашивает разрешение на загрузку и ставит всё в `<клон>/.tools/`.
# Переменные LIVETV_NO_BOOTSTRAP=1 и `--offline` отключают установку: сборка
# идёт на том, что уже есть (CI, офлайн-машина).
bootstrap_toolchain() {
  python3 "$ROOT/tools/bootstrap.py" "$@"
}

toolchain_ready() {
  bootstrap_toolchain status --json 2>/dev/null | python3 -c '
import json,sys
try:
    s = json.load(sys.stdin)
except Exception:
    sys.exit(1)
ok = (s["python"]["ok"] and s["jdk"]["ok"] and s["sdk"]["ok"]
      and not s["sdk"].get("missing") and s["gradlew"]["ok"])
sys.exit(0 if ok else 1)
'
}

# local.properties — локальная настройка (вне git): без неё и без ANDROID_HOME в
# окружении AGP не находит SDK, даже если SDK стоит на машине. Заводим её из
# уже обнаруженного окружения, а не просим человека писать файл руками.
ensure_local_properties() {
  local props="$ANDROID/local.properties"
  [ -f "$props" ] && return 0
  export PROPS="$props"
  python3 "$ROOT/tools/bootstrap.py" status --json 2>/dev/null | python3 -c '
import json,sys,os
try:
    sdk = json.load(sys.stdin)["sdk"]["path"]
except Exception:
    sys.exit(1)
if not sdk or not os.path.isdir(sdk):
    sys.exit(1)
props = os.environ["PROPS"]
with open(props, "w", encoding="utf-8") as out:
    out.write("# Создано build.sh — локальная настройка, вне git.\n"
              "sdk.dir={0}\n".format(sdk.replace("\\", "/")))
print("локальный SDK записан: {0} → platforms/android/local.properties".format(sdk))
' || true
}

ensure_toolchain() {
  ensure_local_properties
  [ "${LIVETV_NO_BOOTSTRAP:-0}" = "1" ] && return 0
  if [ -f "$ROOT/.tools/env.sh" ]; then
    # shellcheck disable=SC1091
    source "$ROOT/.tools/env.sh"
    toolchain_ready && return 0
  fi
  toolchain_ready && return 0
  echo "окружения сборки не хватает — что именно и откуда возьмётся:" >&2
  bootstrap_toolchain check >&2 || true
  echo "ни одна загрузка не начнётся без ответа в терминале (--yes для автоматизации)" >&2
  bootstrap_toolchain ensure || return 1
  # shellcheck disable=SC1091
  [ -f "$ROOT/.tools/env.sh" ] && source "$ROOT/.tools/env.sh"
  return 0
}

cmd_doctor() {
  bootstrap_toolchain check
  return 0
}

require_android() {
  [ "$platform" = "android" ] || {
    case " $DOCUMENTED_PLATFORMS " in
      *" $platform "*)
        echo "platform $platform: документация готова, сборка пока не реализована" >&2
        echo "см. platforms/$platform/README.md" >&2
        exit 3
        ;;
    esac
    echo "unknown platform: $platform (доступно: android)" >&2
    exit 2
  }
}

copy_artifact() {
  local source="$1" destination="$2"
  [ -f "$source" ] || {
    echo "артефакт не найден: $source" >&2
    exit 1
  }
  mkdir -p "$(dirname "$destination")"
  cp -f "$source" "$destination"
  echo "  $destination"
}

# Старые имена артефактов строились по служебному имени модуля («app-release.apk»,
# «app-phone.apk», «app-universal.apk»). С них снимаем каталог публикации, чтобы
# в нём не осталось двух APK разных сборок — иначе инструмент публикации может
# выбрать устаревший файл.
retire_legacy_artifact_names() {
  local dir="$1"
  [ -d "$dir" ] || return 0
  rm -f "$dir/app-release.apk" "$dir/app-release.aab" \
        "$dir/app-phone.apk" "$dir/app-universal.apk" "$dir/app-debug.apk"
}

# Каталог публикации был разложен по build-типам, и универсальная сборка жила в
# `android/universal`. Теперь директория называется по программе — `android/universe`
# (как tv и mobile). Старую папку убираем вместе с её копией, чтобы в артефактах
# не осталось двух файлов разных прогонов.
retire_legacy_artifact_dirs() {
  local old="$ARTIFACTS/android/universal"
  [ -d "$old" ] || return 0
  rm -rf "$old"
  echo "  каталог публикации перенесён: android/universal → android/universe"
}

cmd_build() {
  require_android
  ensure_toolchain || return 1
  android_gradle :app:assembleDebug
  echo "livetv-debug (отладочная сборка): $DEBUG_APK"
}

cmd_test() {
  require_android
  ensure_toolchain || return 1
  android_gradle :app:testDebugUnitTest
  echo "отчёт: $ANDROID_BUILD/app/reports/tests/testDebugUnitTest/index.html"
}

# Релизный набор: ТВ (APK + AAB) и универсальная программа одним прогоном.
# Универсальный APK собирается на базе того же release-кода и кладётся в свою
# директорию android/universe — он не для магазина, но нужен для связки
# телефон↔телевизор одним файлом и для съёмки витринных кадров.
cmd_release() {
  require_android
  ensure_toolchain || return 1
  android_gradle :app:assembleRelease :app:bundleRelease :app:assembleUniversal
  retire_legacy_artifact_names "$TV_DIR"
  retire_legacy_artifact_names "$UNIVERSE_DIR"
  retire_legacy_artifact_dirs
  echo "livetv-tv — публикация Android TV:"
  copy_artifact "$RELEASE_APK" "$TV_DIR/livetv-tv.apk"
  # AAB Gradle называет по модулю (app-release.aab): переименование файла сборки
  # пакета не поддерживается, поэтому имя программе даёт этот контур.
  copy_artifact "$RELEASE_AAB" "$TV_DIR/livetv-tv.aab"
  echo "livetv-universe — релиз универсальной программы (свой каталог, не для магазина):"
  copy_artifact "$UNIVERSAL_APK" "$UNIVERSE_DIR/livetv-universe.apk"
}

# Мобильный APK для телефонной карточки RuStore (без Leanback-манифеста).
cmd_mobile() {
  require_android
  ensure_toolchain || return 1
  android_gradle :app:assemblePhone
  retire_legacy_artifact_names "$MOBILE_DIR"
  echo "livetv-mobile — публикация Android (телефон и планшет):"
  copy_artifact "$PHONE_APK" "$MOBILE_DIR/livetv-mobile.apk"
}

# Один APK на телефон и телевизор: интерфейс выбирается при запуске (не для магазина).
# Тот же файл, что кладёт `release`, только одним прогоном и в свою директорию.
cmd_universal() {
  require_android
  ensure_toolchain || return 1
  android_gradle :app:assembleUniversal
  retire_legacy_artifact_names "$UNIVERSE_DIR"
  retire_legacy_artifact_dirs
  echo "livetv-universe — сборка на телефон и телевизор:"
  copy_artifact "$UNIVERSAL_APK" "$UNIVERSE_DIR/livetv-universe.apk"
}

# --- Установка на телевизор: ровно одна копия ------------------------------
# Единственный способ ставить сборку на устройство. Ставит выбранный вариант и
# убирает пакетов-братьев, поэтому «две копии LiveTV» на рабочем столе телевизора
# больше не накапливаются (см. комментарий к LIVETV_PACKAGES). Подпись у
# отладочной и релизной сборки разная, поэтому обычная перестановка `-r` между
# ними невозможна: при отказе пакет снимается и ставится заново.
cmd_install() {
  local variant="${1:-debug}" adb serial apk task pkg program out installed left count other
  case "$variant" in
    debug)     apk="$DEBUG_APK";      task=":app:assembleDebug" ;;
    universal) apk="$UNIVERSAL_APK";  task=":app:assembleUniversal" ;;
    mobile|phone) apk="$PHONE_APK";   task=":app:assemblePhone" ;;
    tv|release)   apk="$RELEASE_APK"; task=":app:assembleRelease" ;;
    *)
      echo "install: неизвестный вариант '$variant'" >&2
      echo "доступно: debug (по умолчанию), tv, universal, mobile" >&2
      exit 2
      ;;
  esac
  pkg="$(package_of_variant "$variant")"
  program="$(program_of_variant "$variant")" || {
    echo "install: неизвестная программа варианта '$variant'" >&2
    exit 2
  }
  adb="$(find_adb)" || {
    echo "adb не найден: установите platform-tools или передайте ADB=/путь/к/adb" >&2
    exit 1
  }
  serial="$(pick_device "$adb")" || {
    echo "нет подключённого устройства: задайте ANDROID_SERIAL=<адрес:порт>" >&2
    exit 1
  }
  # Собираем всегда: артефакт может лежать с прошлой правки, а «поставить и
  # проверить» обязано ставить текущее дерево. Gradle сам пропускает свежее.
  android_gradle "$task"
  [ -f "$apk" ] || {
    echo "артефакт не найден: $apk (сборка $task не создала файл)" >&2
    exit 1
  }

  # Вторая копия — это пакет-брат из того же семейства: он остаётся на столе,
  # когда ставят сборку с другим applicationId. Снимаем его до установки.
  installed="$(installed_packages "$adb" "$serial")"
  for other in $installed; do
    [ "$other" = "$pkg" ] && continue
    echo "  убираю вторую копию: $(program_of_package "$other") · $other"
    echo "  внимание: данные $other (избранное, настройки) удаляются вместе с пакетом"
    echo "  и не переносятся между вариантами; экспорт избранного сделайте заранее"
    if [ "$other" = "$BASE_PACKAGE" ]; then
      echo "  это базовый пакет: под ним универсальная сборка, а на устройствах со"
      echo "  старых комплектов — магазинное приложение (телефонная карточка 1.8);"
      echo "  с устройства снимется именно эта копия"
    fi
    "$adb" -s "$serial" shell am force-stop "$other" >/dev/null 2>&1 || true
    "$adb" -s "$serial" uninstall "$other" >/dev/null 2>&1 || true
  done

  echo "  ставлю $program → $pkg ($(basename "$apk"))"
  out="$("$adb" -s "$serial" install -r "$apk" 2>&1)" || true
  if ! printf '%s\n' "$out" | grep -q "Success"; then
    # Разные подписи одного пакета: перестановка невозможна, ставим с нуля.
    echo "  перестановка не принята ($(printf '%s\n' "$out" | tail -1)) — ставлю заново"
    "$adb" -s "$serial" uninstall "$pkg" >/dev/null 2>&1 || true
    out="$("$adb" -s "$serial" install -r "$apk" 2>&1)" || true
    printf '%s\n' "$out" | grep -q "Success" || {
      echo "установка не удалась: $out" >&2
      exit 1
    }
  fi

  # Опасное разрешение системным запросом не выдаётся: только pm grant.
  if [ "$variant" != "mobile" ] && [ "$variant" != "phone" ]; then
    "$adb" -s "$serial" shell pm grant "$pkg" android.permission.READ_TV_LISTINGS \
        >/dev/null 2>&1 || echo "  READ_TV_LISTINGS не выдан: проверьте вручную"
  fi

  left="$(installed_packages "$adb" "$serial")"
  count="$(printf '%s\n' "$left" | grep -c . || true)"
  if [ "$count" != "1" ] || [ "$left" != "$pkg" ]; then
    echo "на устройстве осталось копий: $count ($left) — ждалась одна: $program · $pkg" >&2
    exit 1
  fi
  local ver
  ver="$("$adb" -s "$serial" shell dumpsys package "$pkg" 2>/dev/null \
      | tr -d '\r' | grep -m1 'versionName=' || echo 'версия не прочитана')"
  echo "  копия одна: $program · $pkg · $ver"
  "$adb" -s "$serial" shell am start -n "$(component_of_package "$pkg")" >/dev/null 2>&1 || true
}

cmd_clean() {
  require_android
  case "$BUILD_ROOT" in
    ""|"/"|"$HOME"|"$ROOT")
      echo "отказ: небезопасный LIVETV_BUILD_ROOT=$BUILD_ROOT" >&2
      exit 2
      ;;
  esac
  android_gradle clean || true
  rm -rf "$ANDROID_BUILD"
  echo "удалено: $ANDROID_BUILD"
}

cmd_paths() {
  cat <<EOF
root=$ROOT
build_root=$BUILD_ROOT
project_cache=$PROJECT_CACHE
debug_apk=$DEBUG_APK
release_apk=$RELEASE_APK
phone_apk=$PHONE_APK
universal_apk=$UNIVERSAL_APK
release_aab=$RELEASE_AAB
artifacts=$ARTIFACTS
# Семейство программ: имя · пакет · публикуемый артефакт.
program.tv=livetv-tv
package.tv=$TV_PACKAGE
artifact.tv=$TV_DIR/livetv-tv.apk
artifact.tv.aab=$TV_DIR/livetv-tv.aab
program.mobile=livetv-mobile
package.mobile=$MOBILE_PACKAGE
artifact.mobile=$MOBILE_DIR/livetv-mobile.apk
program.universe=livetv-universe
package.universe=$UNIVERSE_PACKAGE
artifact.universe=$UNIVERSE_DIR/livetv-universe.apk
program.debug=livetv-debug
package.debug=$DEBUG_PACKAGE
artifact.debug=$DEBUG_APK
EOF
}

cmd_path() {
  case "${2:-}" in
    debug|apk)     echo "$DEBUG_APK" ;;
    tv|release)    echo "$RELEASE_APK" ;;
    mobile|phone)  echo "$PHONE_APK" ;;
    universal)     echo "$UNIVERSAL_APK" ;;
    aab)           echo "$RELEASE_AAB" ;;
    build-root)    echo "$BUILD_ROOT" ;;
    artifacts)     echo "$ARTIFACTS" ;;
    # Пакет и имя программы варианта: для инструментов публикации и отладки.
    package)
      variant="${3:-debug}"
      package_of_variant "$variant" || {
        echo "package: неизвестный вариант '$variant' (доступно: debug, tv, mobile, universal)" >&2
        exit 2
      }
      ;;
    program)
      variant="${3:-debug}"
      program_of_variant "$variant" || {
        echo "program: неизвестный вариант '$variant' (доступно: debug, tv, mobile, universal)" >&2
        exit 2
      }
      ;;
    published)
      variant="${3:-debug}"
      case "$variant" in
        debug)              echo "$DEBUG_APK" ;;
        universal)          echo "$UNIVERSE_DIR/livetv-universe.apk" ;;
        mobile|phone)       echo "$MOBILE_DIR/livetv-mobile.apk" ;;
        tv|release)         echo "$TV_DIR/livetv-tv.apk" ;;
        *)
          echo "published: неизвестный вариант '$variant'" >&2
          exit 2
          ;;
      esac
      ;;
    *)
      echo "unknown path: ${2:-} (debug, tv, mobile, universal, aab, build-root, artifacts, package <вариант>, program <вариант>, published <вариант>)" >&2
      exit 2
      ;;
  esac
}

cmd_check_localization() {
  PYTHONDONTWRITEBYTECODE=1 python3 "$ANDROID/tools/check_localization.py"
}

# --- Замеры нативного контура (план F21, Э0 и приёмка волн) ----------------
# Пргоняет один сценарий дважды: Java-пути (все диагностические ключи выключены,
# это и есть baseline 1.8) и нативный контур (ключи включены). Собранное: время
# старта по маркера BOOT, CPU потоков рисования в полёте игры и в покое этапа,
# число кадров и тактов без кадра, PNG-снимки экранов. Строки дописываются в
# docs/media/f21-замеры.md, снимки — в docs/media/f21/<метка>.
cmd_measure() {
  local adb serial
  # В публичной ветке документация не публикуется, а именно в неё этот прогон
  # пишет строки и снимки. Без каталога команда завершается 0, а не падает.
  if [ ! -d "$ROOT/docs/media" ]; then
    echo "документация в публичной ветке не публикуется: замер писать некуда"
    return 0
  fi
  adb="$(find_adb)" || {
    echo "adb не найден: установите platform-tools или передайте ADB=/путь/к/adb" >&2
    exit 1
  }
  serial="$(pick_device "$adb")" || {
    echo "нет подключённого устройства: задайте ANDROID_SERIAL=<адрес:порт>" >&2
    exit 1
  }
  PYTHONDONTWRITEBYTECODE=1 python3 "$ANDROID/tools/measure_f21.py" \
      --adb "$adb" --serial "$serial" "$@"
}

cmd_publication_check() {
  appctl project check --path "$ROOT"
}

case "$action" in
  info)                cmd_info ;;
  build)               cmd_build ;;
  install)             cmd_install "${2:-debug}" ;;
  test)                cmd_test ;;
  release)             cmd_release ;;
  mobile)              cmd_mobile ;;
  universal)           cmd_universal ;;
  clean)               cmd_clean ;;
  paths)               cmd_paths ;;
  path)                cmd_path "$@" ;;
  check-localization)  cmd_check_localization ;;
  doctor)              cmd_doctor ;;
  measure)             cmd_measure "${@:2}" ;;
  publication-check)   cmd_publication_check ;;
  game)                cmd_game ;;
  game-shortcut)       cmd_game_shortcut ;;
  screen)              cmd_screen "${@:2}" ;;
  screen-shortcut)     cmd_screen_shortcut ;;
  assemble-debug)      cmd_build ;;
  assemble-release)    cmd_release ;;
  *) echo "unknown action: $action" >&2; exit 2 ;;
esac
