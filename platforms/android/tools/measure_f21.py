#!/usr/bin/env python3
"""
Замеры графического контура LiveTV (план F21, Э0 и приёмка волн).

Скрипт гоняет сценарий на установленной сборке и собирает то, чем план меряет
волну. Профиль один: нативного контура с 1.9 нет — переход на Kotlin без
`shared-rs` закрыт, ключи `livetv_rust_*`/`livetv_gl_*` приложение больше не
читает. Диагностические ключи сценариев задаются числом через `--extra`.

  * время старта по маркерам `BOOT:` из logcat (заставка, экран состояния,
    интерфейс, панели, снятие заставки);
  * CPU процесса и конкретных потоков рисования в полёте игры и в покое этапа;
  * кадры и пропуски из отчётов отрисовки (`отрисовка:` у Java, `игра:` и
    `этап:` у нативного контура) — это и есть гейт «0 кадров в покое»;
  * кадры экрана в PNG для визуального сравнения.

Результат дописывается в markdown-таблицу (по умолчанию
`docs/media/f21-замеры.md`), снимки — в подкаталог рядом. Ничего в приложении
не меняется: только `adb settings put global`, `am start`, `input keyevent` и
сбор логов.

Запуск (из корня проекта, устройство подключено):
    ./build.sh measure
или напрямую:
    python3 platforms/android/tools/measure_f21.py --adb <adb> --serial <серийник>

Сценарий игры (Э4) — по умолчанию. Для Э5 (`--screen about|guide|settings`)
вместо полёта один экран держится открытым `--fly-seconds` секунд и за это окно
снимаются кадры hwui и CPU потоков: так видно конкретное место Canvas, а не весь
экран.

Код 0 — замеры собраны, 1 — устройство недоступно или сценарий не прошёл.

Автор: SnowCat.
"""

import argparse
import datetime
import os
import re
import subprocess
import sys
import time

# Общий модуль лежит рядом со скриптом: каталог скрипта всегда в sys.path[0].
import livetv_family
from livetv_family import BASE_PACKAGE, program_of_package

# Цель замеров выбирается по устройству: на нём могут стоять одновременно
# несколько сборок семейства — меряем ту, где живёт нужная активность.
# Семейство пакетов, порядок обхода, имена программ и активность входа — в
# общем модуле livetv_family (тот же набор, что LIVETV_PACKAGES в build.sh).
ACTIVITY_NAME = livetv_family.DEFAULT_ACTIVITY

# Пакет, который ждём по умолчанию, если на устройстве не поднялся никто.
FALLBACK_PACKAGE = livetv_family.DEBUG_PACKAGE


# True — активность задана аргументом `--activity`: тогда она не выбирается
# по пакету.
ACTIVITY_FORCED = False

# Профиль замера один. Ключи нативного контура удалены вместе с контуром:
# с 1.9 приложение читает только ключи сценариев (`livetv_open`,
# `livetv_switch_hold_ms`, `livetv_stage_snapshot` и подобные), они и
# передаются через `--extra`.
PROFILE = "java"

# Клавиши пульта: вверх/вниз/влево/вправо и ОК (телепорт).
KEY_UP, KEY_DOWN, KEY_LEFT, KEY_RIGHT, KEY_OK = 19, 20, 21, 22, 23
KEY_BACK = 4

BOOT_RE = re.compile(r"BOOT: (.+?)(?:\s+|·\s+)(\d+)\s*мс")
BOOT_TAIL_RE = re.compile(r"\s*(?:через|за)$")
# Отчёт красщика: `отрисовка: 1 мс/кадр · кадров N · без перерисовки M` (Java) и
# `игра: 6.1 мс/кадр · сборка … · краска … · обмен … · кадров N · без перерисовки M`
# (нативный контур) — сводка собирается по первым двум и последним двум полям.
FRAME_RE = re.compile(
    r"(отрисовка|игра|этап):\s*([\d.,]+)\s*мс/кадр\s*·\s*(?:[^·]*·){0,5}?\s*"
    r"кадров\s*(\d+)\s*·\s*(?:без перерисовки|пропусков|пропущено)\s*(\d+)"
)
# фазы кадра вытаскиваются отдельными поисками: порядок и набор полей у этапа
# и у игры различаются, один общий шаблон только мешал
BUILD_RE = re.compile(r"сборка(?:\+краска)?\s+([\d.,]+)")
PAINT_RE = re.compile(r"краска\s+([\d.,]+)")
CLEAR_RE = re.compile(r"гашение\s+([\d.,]+)")
SWAP_RE = re.compile(r"обмен\s+([\d.,]+)")
# Потоки, чей CPU интересен гейтам: UI-поток и рендер как baseline, потоки
# носителя — как нативный путь.
WATCHED_THREADS = (
    "m.vpro.livetv", "RenderThread", "hwuiTask",
    "livetv-gl", "livetv-game", "livetv-link",
)

# Клавиша GUIDE (166) — пульт вызывает ею список каналов, SETTINGS (176) —
# настройки.
KEY_GUIDE, KEY_SETTINGS = 166, 176
# Кадры считает hwui (`dumpsys gfxinfo`): для Java-путей это и есть честный
# счётчик перерисовок, нативный контур его не видит и отчитывается своим логом.
GFX_RE = (
    ("кадров", re.compile(r"Total frames rendered:\s*(\d+)")),
    ("задержкой", re.compile(r"Janky frames:\s*\d+\s*\(([\d.]+)%\)")),
    ("медиана", re.compile(r"50th percentile:\s*(\d+)ms")),
    ("95%", re.compile(r"95th percentile:\s*(\d+)ms")),
    ("медленный UI", re.compile(r"Number Slow UI thread:\s*(\d+)")),
    ("пропуск vsync", re.compile(r"Number Missed Vsync:\s*(\d+)")),
)


def gfx_stats(adb, serial, package, reset=False):
    """Статистика кадров hwui за окно: {поле: значение}. `reset` — обнулить
    счётчики перед замером; без обнуления цифры накоплены с запуска процесса."""
    if reset:
        shell(adb, serial, "dumpsys gfxinfo %s reset" % package)
        return {}
    out = shell(adb, serial, "dumpsys gfxinfo %s" % package) or ""
    stats = {}
    for name, pattern in GFX_RE:
        found = pattern.search(out)
        if found:
            stats[name] = found.group(1)
    return stats


def gfx_line(stats, seconds):
    if not stats:
        return "нет данных (gfxinfo не ответил)"
    parts = []
    for name, value in stats.items():
        parts.append("%s %s" % (name, value))
    frames = stats.get("кадров")
    if frames and seconds > 0:
        try:
            parts.append("темп %.1f к/с" % (int(frames) / seconds))
        except ValueError:
            pass
    return " · ".join(parts)


def adb_run(adb, serial, args, binary=False, timeout=30):
    """Один вызов adb; возвращает stdout (текст или байты) либо None при отказе."""
    cmd = [adb, "-s", serial] + args
    try:
        # stdout/stderr=PIPE вместо capture_output: тот же флаг появился в 3.9,
        # а нижняя граница сборки заявлена 3.8.
        result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                timeout=timeout)
    except (subprocess.SubprocessError, OSError) as error:
        print("adb: %s — %s" % (" ".join(args), error), file=sys.stderr)
        return None
    if result.returncode != 0:
        text = result.stderr.decode("utf-8", "replace").strip()
        if text:
            print("adb: %s — %s" % (" ".join(args), text), file=sys.stderr)
        return None
    return result.stdout if binary else result.stdout.decode("utf-8", "replace")


def shell(adb, serial, command, timeout=30):
    return adb_run(adb, serial, ["shell", command], timeout=timeout)


def apply_extra(adb, serial, extra=None):
    """Числовые ключи `Settings.Global` сценария: ими задают режим замера
    (`livetv_switch_hold_ms`, `livetv_stage_snapshot`, `livetv_open` и
    подобные). Ключи нативного контура сюда не входят — их больше нет."""
    for key, value in (extra or {}).items():
        shell(adb, serial, "settings put global %s %s" % (key, value))


def candidate_packages(adb, serial):
    """Пакеты семейства LiveTV на устройстве — в порядке общего модуля
    livetv_family: сначала рабочие сборки, затем магазинные, в конце legacy и
    неизвестные."""
    return livetv_family.installed_packages(
        shell(adb, serial, "pm list packages") or "")


def activity_for(package):
    """Полное имя активности входа. Пакет семейства не совпадает с namespace
    классов, поэтому короткая форма `.MainActivity` не разворачивается — имя
    пишут целиком. Для …mobile вход — PhoneActivity (MainActivity вырезана
    манифестом), если активность не перебита аргументом `--activity`."""
    if ACTIVITY_FORCED:
        return livetv_family.component_of_package(package, ACTIVITY_NAME)
    return livetv_family.component_of_package(package)


def resolve_target(adb, serial, activity=None):
    """Пакет, который действительно стартует заданной активностью на устройстве."""
    if activity:
        globals()["ACTIVITY_NAME"] = activity
        globals()["ACTIVITY_FORCED"] = True
    for package in candidate_packages(adb, serial):
        out = shell(adb, serial, "am start -n %s" % activity_for(package)) or ""
        if "Error" in out:
            shell(adb, serial, "am force-stop %s" % package)
            continue
        if launched(adb, serial, package):
            shell(adb, serial, "am force-stop %s" % package)
            return package
    return None


def launched(adb, serial, package):
    """pid процесса, если он поднялся за окно ожидания."""
    deadline = time.time() + 6
    while time.time() < deadline:
        value = pid(adb, serial, package)
        if value:
            return value
        time.sleep(0.4)
    return None


def restart(adb, serial, package, extra=""):
    """Перезапуск приложения; возвращает pid свежего процесса или None.

    Ошибку `am start` видно только в stdout (код возврата у adb остаётся 0),
    поэтому проверяем текст и наличие процесса — иначе профиль мерил бы чужие
    старые строки в логе.
    """
    shell(adb, serial, "am force-stop %s" % package)
    shell(adb, serial, "logcat -c")
    time.sleep(0.5)
    out = shell(adb, serial, "am start -n %s%s" % (activity_for(package), extra)) or ""
    if "Error" in out:
        print("не удалось запустить %s: %s" % (package, out.strip().splitlines()[-1]),
              file=sys.stderr)
        return None
    return launched(adb, serial, package)


def focused(adb, serial):
    """Какое окно сейчас в фокусе — одной строкой."""
    out = shell(adb, serial, "dumpsys window | grep mCurrentFocus") or ""
    return " ".join(out.split())


def check_focus(adb, serial, package, attempts=4):
    """Устройство общее: другая сессия могла перехватить экран, и тогда клавиши
    уходят чужому окну, а в отчёт попадают чужие цифры (на globe это уже
    случалось). False — прогон недействителен, строку писать нельзя.
    `mCurrentFocus=null` — переходящее состояние диспетчера окон, его ждём;
    чужое окно — сразу стоп."""
    for attempt in range(attempts):
        focus = focused(adb, serial)
        if package in focus:
            return True
        if focus and "null" not in focus:
            print("устройство занято другим окном: %s" % focus, file=sys.stderr)
            return False
        time.sleep(1.0 + attempt)
    print("фокус не определился (%s) — прогон может быть загрязнён"
          % (focus or "пусто"), file=sys.stderr)
    return False


def screenshot(adb, serial, path, attempts=3):
    """PNG экрана с повторами: первый снимок сразу после старта иногда
    приходит пустым, пока поверхность ещё не собрана."""
    for _ in range(attempts):
        blob = adb_run(adb, serial, ["exec-out", "screencap", "-p"], binary=True, timeout=30)
        if blob and len(blob) > 1024:
            with open(path, "wb") as handle:
                handle.write(blob)
            return True
        time.sleep(1.0)
    print("снимок не получен: %s" % os.path.basename(path), file=sys.stderr)
    return False


def pid(adb, serial, package):
    text = shell(adb, serial, "pidof %s" % package)
    if not text:
        return None
    for token in text.split():
        if token.isdigit():
            return token
    return None


STATE_RE = re.compile(r"^[RSDTKZWE]$")
TIME_RE = re.compile(r"^\d+:\d\d\.\d+$")


def cpu_snapshot(adb, serial, package, wanted):
    """CPU потоков процесса по `top -b -n 1 -H`: {имя потока: процент}.

    Заголовок столбцов на разных прошивках разъезжается (на globe там
    `S[%CPU]`, и по индексу из шапки попадать нельзя), поэтому строки разбираются
    positional-разбором: PID → состояние (одна буква) → за ним `%CPU` → после
    метки времени `TIME+` идёт имя потока, а последнее токен — имя процесса.
    Пустой словарь — метод на этом устройстве недоступен, в отчёте так и пишется.
    """
    target = pid(adb, serial, package)
    if not target:
        return {}
    out = shell(adb, serial, "top -b -n 1 -H") or ""
    result = {}
    for line in out.splitlines():
        cells = line.split()
        if len(cells) < 8 or cells[0] != target:
            continue
        time_at = next((i for i, cell in enumerate(cells) if TIME_RE.match(cell)), None)
        if time_at is None or time_at + 2 >= len(cells):
            continue
        state_at = next((i for i in range(2, time_at) if STATE_RE.match(cells[i])), None)
        if state_at is None:
            continue
        try:
            value = float(cells[state_at + 1].rstrip("%"))
        except ValueError:
            continue
        name = " ".join(cells[time_at + 1:-1])
        if not any(hint in name for hint in wanted):
            continue
        result[name] = max(result.get(name, 0.0), value)
    return result


def fly_the_game(adb, serial, package, seconds, shots):
    """Полёт: стрелки держат курс, ОК — телепорт; метрики снимаются каждые 5 с."""
    keys = (KEY_DOWN, KEY_LEFT, KEY_UP, KEY_RIGHT)
    started = time.time()
    samples = []
    step = 0
    while time.time() - started < seconds:
        shell(adb, serial, "input keyevent %d" % keys[step % len(keys)])
        if step % 6 == 5:
            shell(adb, serial, "input keyevent %d" % KEY_OK)
        step += 1
        time.sleep(0.45)
        if step % 5 == 0:
            samples.append(cpu_snapshot(adb, serial, package, WATCHED_THREADS))
        if step == 8:
            screenshot(adb, serial, os.path.join(shots, "02-fly.png"))
    return samples


# Экраны для Э5: каждый — то место, где Java Canvas тратит процессорное время
# постоянно, а не только в полёте игры. `pre` — клавиши, которыми экран
# открывается (на ТВ программа передач — ОК по эфиру, настройки — KEYCODE_SETTINGS,
# «О программе» — своим аргументом запуска `livetv_open=about`, тем же, чем его
# открывает панель настроек). `keys` держат экран в движении: у списка и
# программы кадр рождается прокруткой, у статичных экранов клавиш нет.
SCREENS = {
    "about": {"extra": " --es livetv_open about", "pre": [],
              "keys": [], "shot": "02-about.png"},
    "guide": {"extra": "", "pre": [KEY_OK], "keys": [KEY_DOWN, KEY_UP],
              "shot": "02-guide.png"},
    "channel_list": {"extra": "", "pre": [KEY_GUIDE], "keys": [KEY_DOWN, KEY_UP],
                     "shot": "02-list.png"},
    "settings": {"extra": "", "pre": [KEY_SETTINGS], "keys": [KEY_DOWN, KEY_UP],
                 "shot": "02-settings.png"},
}


def open_screen(adb, serial, package, screen):
    """Выйти на замеряемый экран; False — переход не удался."""
    spec = SCREENS[screen]
    if restart(adb, serial, package, spec["extra"]) is None:
        return False
    time.sleep(3.0)
    for key in spec["pre"]:
        shell(adb, serial, "input keyevent %d" % key)
        time.sleep(2.0)
    return True


def measure_screen(adb, serial, package, screen, seconds, shots):
    """Окно замера одного экрана: кадры hwui, CPU потоков каждые 2 с и снимок
    на середине окна. Экран с прокруткой дёргается клавишами, статичный — нет."""
    spec = SCREENS[screen]
    gfx_stats(adb, serial, package, reset=True)
    started = time.time()
    samples = []
    step = 0
    shot = ""
    while time.time() - started < seconds:
        step += 1
        if spec["keys"]:
            shell(adb, serial, "input keyevent %d" % spec["keys"][step % len(spec["keys"])])
        time.sleep(2.0)
        samples.append(cpu_snapshot(adb, serial, package, WATCHED_THREADS))
        if not shot and time.time() - started >= seconds / 2.0:
            shot = spec["shot"] if screenshot(
                adb, serial, os.path.join(shots, spec["shot"])) else ""
            if not shot:
                print("снимок %s не получен" % spec["shot"], file=sys.stderr)
    stats = gfx_stats(adb, serial, package)
    return samples, stats, time.time() - started, shot


def run_screen_profile(adb, serial, package, name, screen, seconds, shots,
                       extra=None):
    """Прогон Э5: один экран держится открытым `seconds` секунд, и за это окно
    собираются кадры hwui, CPU потоков и снимок. Сценарий игры не трогается:
    здесь важно отделить конкретное место Canvas, а не весь экран."""
    shots = os.path.join(shots, name)
    os.makedirs(shots, exist_ok=True)
    missed = []
    print("профиль %s · экран %s: запуск…" % (
        name, screen), flush=True)
    apply_extra(adb, serial, extra)
    if not open_screen(adb, serial, package, screen):
        return None
    if not check_focus(adb, serial, package):
        return None
    samples, stats, elapsed, shot = measure_screen(
        adb, serial, package, screen, seconds, shots)
    if not shot:
        missed.append(SCREENS[screen]["shot"])
    for _ in range(3):
        shell(adb, serial, "input keyevent %d" % KEY_BACK)
        time.sleep(0.8)
    time.sleep(3.0)
    idle = [cpu_snapshot(adb, serial, package, WATCHED_THREADS)]
    log = collect_log(adb, serial)
    with open(os.path.join(shots, "logcat.txt"), "w", encoding="utf-8") as handle:
        handle.write(log)
    boot, frames, phases = parse_metrics(log)
    return {
        "name": name,
        "screen": screen,
        "seconds": elapsed,
        "boot": boot,
        "frames": frames,
        "gfx": gfx_line(stats, elapsed),
        "flight_cpu": cpu_line(samples),
        "idle_cpu": cpu_line(idle),
        "log_lines": len(log.splitlines()),
        "missed": missed,
        "phases": {kind: (total / count) for kind, (total, count) in phases.items()
                   if count},
    }


def collect_log(adb, serial):
    text = adb_run(adb, serial, ["logcat", "-d", "-v", "brief"], timeout=60)
    return text or ""


def parse_metrics(log):
    """Числа из логов: старт по маркерам BOOT и отчёты отрисовки."""
    boot = []
    for name, value in BOOT_RE.findall(log):
        # служебный союз в конце ключа («через», «за») убираем целиком
        clean = BOOT_TAIL_RE.sub("", name.strip()).strip(" ·,:")
        boot.append((clean or name.strip(), int(value)))
    phases = {}
    for line in log.splitlines():
        kind = next((name for name in ("игра", "этап") if "%s:" % name in line), None)
        if not kind:
            continue
        parts = []
        for pattern in (BUILD_RE, PAINT_RE, CLEAR_RE, SWAP_RE):
            found = pattern.search(line)
            if found:
                parts.append(float(found.group(1).replace(",", ".")))
        if not parts:
            continue
        total, count = phases.get(kind, (0.0, 0))
        phases[kind] = (total + sum(parts), count + 1)
    frames = []
    for kind, per_frame, drawn, skipped in FRAME_RE.findall(log):
        try:
            ms = float(per_frame.replace(",", "."))
        except ValueError:
            continue
        frames.append((kind, ms, int(drawn), int(skipped)))
    return boot, frames, phases


def summarise(frames):
    """Свод по каждому источнику отчётов: среднее время краски (по кадрам),
    всего нарисованных кадров и сколько тактов кадр не понадобился. Последнее
    и есть гейт «0 кадров в покое»: в покое пропусков быть не должно, потому
    что поток спит на condvar, а не считает пустые такты."""
    buckets = {}
    for kind, ms, drawn, skipped in frames:
        weight, total, skip = buckets.get(kind, (0, 0.0, 0))
        buckets[kind] = (weight + drawn, total + ms * drawn, skip + skipped)
    lines = []
    for kind, (weight, total, skip) in sorted(buckets.items()):
        if weight == 0:
            lines.append("%s: кадров не было (покоится)" % kind)
            continue
        lines.append("%s: средняя краска %.1f мс · кадров %d · тактов без кадра %d"
                     % (kind, total / weight, weight, skip))
    return lines


def cpu_line(samples):
    """Максимум процента по каждому имени потока среди всех снимков."""
    best = {}
    for snapshot in samples:
        for name, value in snapshot.items():
            best[name] = max(best.get(name, 0.0), value)
    if not best:
        return "нет данных (top/dumpsys не отдали потоки)"
    return ", ".join("%s %.1f%%" % (name, value) for name, value in sorted(best.items()))


def run_profile(adb, serial, package, name, fly_seconds, shots, extra=None):
    """Один прогон сценария; `shots` — каталог снимков этого запуска."""
    shots = os.path.join(shots, name)
    os.makedirs(shots, exist_ok=True)
    missed = []
    print("профиль %s: запуск…" % name, flush=True)
    apply_extra(adb, serial, extra)
    if restart(adb, serial, package) is None:
        return None
    if not screenshot(adb, serial, os.path.join(shots, "01-stage.png")):
        missed.append("01-stage")
    restart(adb, serial, package, " --es livetv_open game")
    if not check_focus(adb, serial, package):
        return None
    if not screenshot(adb, serial, os.path.join(shots, "02-game.png")):
        missed.append("02-game")
    flight = fly_the_game(adb, serial, package, fly_seconds, shots)
    shell(adb, serial, "input keyevent %d" % KEY_BACK)
    time.sleep(1.0)
    shell(adb, serial, "input keyevent %d" % KEY_BACK)
    time.sleep(5.0)
    if not screenshot(adb, serial, os.path.join(shots, "03-idle.png")):
        missed.append("03-idle")
    idle = [cpu_snapshot(adb, serial, package, WATCHED_THREADS)]
    log = collect_log(adb, serial)
    with open(os.path.join(shots, "logcat.txt"), "w", encoding="utf-8") as handle:
        handle.write(log)
    boot, frames, phases = parse_metrics(log)
    return {
        "name": name,
        "boot": boot,
        "frames": frames,
        "flight_cpu": cpu_line(flight),
        "idle_cpu": cpu_line(idle),
        "log_lines": len(log.splitlines()),
        # на ТВ живые слои эфира под HDCP: screencap иногда отдаёт пустой буфер
        "missed": missed,
        "phases": {kind: (total / count) for kind, (total, count) in phases.items()
                   if count},
    }


def model(adb, serial):
    text = shell(adb, serial, "getprop ro.product.model") or "?"
    release = shell(adb, serial, "getprop ro.build.version.release") or "?"
    return "%s · Android %s" % (text.strip(), release.strip())


def write_report(path, device, results, shots_dir):
    stamp = datetime.datetime.now().strftime("%Y-%m-%d %H:%M")
    lines = ["", "## %s · %s" % (stamp, device), ""]
    for result in results:
        lines.append("**Профиль %s**%s — снимки `%s/%s`, строк лога: %d"
                     % (result["name"],
                        " · экран %s за %.0f с" % (result["screen"], result["seconds"])
                        if result.get("screen") else "",
                        os.path.basename(shots_dir), result["name"],
                        result["log_lines"]))
        lines.append("")
        lines.append("| Показатель | Значение |")
        lines.append("|---|---|")
        lines.append("| Старт (маркеры BOOT) | %s |" % (
            "; ".join("%s — %d мс" % (key, value) for key, value in result["boot"][:8])
            or "нет маркеров в логе"))
        lines.append("| Отрисовка | %s |" % (" · ".join(summarise(result["frames"]))
                                             or "отчётов не было"))
        if result.get("gfx"):
            lines.append("| Кадры hwui за окно | %s |" % result["gfx"])
        if result.get("phases"):
            lines.append("| Фазы кадра | %s |" % " · ".join(
                "%s %.1f мс (сборка+краска+обмен)" % (kind, seconds)
                for kind, seconds in sorted(result["phases"].items())))
        lines.append("| %s | %s |" % (
            "CPU экрана за окно" if result.get("screen") else "CPU в полёте",
            result["flight_cpu"]))
        lines.append("| CPU в покое | %s |" % result["idle_cpu"])
        if result.get("missed"):
            lines.append("| Снимки не получены | %s%s |"
                         % (", ".join(result["missed"]),
                            "" if result.get("screen") else " (экран эфира под HDCP)"))
        lines.append("")
    text = "\n".join(lines) + "\n"
    exists = os.path.exists(path)
    with open(path, "a", encoding="utf-8") as handle:
        if not exists:
            handle.write("# Замеры контура LiveTV (план F21)\n\n"
                         "Строки добавляет `./build.sh measure`. Профиль один:"
                         " сборка 1.9 на Kotlin, нативного контура нет;"
                         " диагностические ключи сценария задаются через `--extra`.\n")
        handle.write(text)
    print("отчёт: %s" % path)


def main():
    parser = argparse.ArgumentParser(description="Замеры F21 на подключённом устройстве")
    parser.add_argument("--adb", default=os.environ.get("ADB", "adb"))
    parser.add_argument("--serial", default=os.environ.get("ANDROID_SERIAL", ""))
    parser.add_argument("--fly-seconds", type=int, default=25)
    parser.add_argument("--out", default="docs/media/f21-замеры.md")
    parser.add_argument("--shots", default="docs/media/f21")
    parser.add_argument("--profiles", default=PROFILE,
                        help="профиль замера; он один — `java` (нативного контура"
                             " с 1.9 нет, другие значения отклоняются)")
    parser.add_argument("--activity", default="",
                        help="точка входа: MainActivity (телевизор) или PhoneActivity "
                             "(телефон); по умолчанию выбирается по пакету")
    parser.add_argument("--package", default="",
                        help="пакет для замеров (по умолчанию ищется сам среди "
                             "семейства: …livetv.debug, базовый …livetv — "
                             "универсальная сборка, …livetv.tv, …livetv.mobile)")
    parser.add_argument("--screen", default="",
                        help="вместо сценария игры мерить один экран Э5: %s"
                             % ", ".join(sorted(SCREENS)))
    parser.add_argument("--extra", default="",
                        help="числовые ключи `Settings.Global` сценария "
                             "(например livetv_switch_hold_ms=1500), через запятую")
    args = parser.parse_args()

    # Профиль проверяется до любого обращения к устройству: неверный аргумент
    # не должен дёргать чужой телевизор запуском активностей.
    profiles = [item.strip() for item in args.profiles.split(",") if item.strip()]
    if profiles != [PROFILE]:
        print("профиль замера один — %s: нативного контура с 1.9 нет, ключи"
              " livetv_rust_*/livetv_gl_* приложение не читает (запрошено: %s)"
              % (PROFILE, ", ".join(profiles) or "пусто"), file=sys.stderr)
        return 1

    serial = args.serial
    if not serial:
        listed = adb_run(args.adb, "", ["devices"])
        if not listed:
            print("adb не отвечает: установите platform-tools или передайте --adb", file=sys.stderr)
            return 1
        devices = [line.split()[0] for line in listed.splitlines()[1:]
                   if line.endswith("\tdevice")]
        if len(devices) != 1:
            print("нужно ровно одно устройство или ANDROID_SERIAL; найдено: %s"
                  % (", ".join(devices) or "нет"), file=sys.stderr)
            return 1
        serial = devices[0]

    if adb_run(args.adb, serial, ["shell", "echo", "ok"]) is None:
        print("устройство %s недоступно" % serial, file=sys.stderr)
        return 1

    package = args.package or resolve_target(args.adb, serial, args.activity)
    if not package:
        print("на устройстве нет запускаемого пакета семейства %s (по умолчанию ждался бы %s)"
              % (BASE_PACKAGE, FALLBACK_PACKAGE), file=sys.stderr)
        return 1
    print("цель: %s · %s · устройство %s"
          % (program_of_package(package), package, serial), flush=True)

    os.makedirs(args.shots, exist_ok=True)
    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M")
    shots = os.path.join(args.shots, stamp)
    os.makedirs(shots, exist_ok=True)

    results = []
    if args.screen and args.screen not in SCREENS:
        print("неизвестный экран: %s (есть %s)"
              % (args.screen, ", ".join(sorted(SCREENS))), file=sys.stderr)
        return 1
    extra = {}
    for item in args.extra.split(","):
        item = item.strip()
        if not item:
            continue
        key, _, value = item.partition("=")
        if not key or not value.lstrip("-").isdigit():
            print("ключ задаётся как имя=число: %s" % item, file=sys.stderr)
            return 1
        extra[key.strip()] = value
    label = PROFILE
    if extra:
        label += "-" + "-".join(
            "%s%s" % (key.replace("livetv_", ""), value)
            for key, value in extra.items())
    if args.screen:
        result = run_screen_profile(args.adb, serial, package, label,
                                    args.screen, args.fly_seconds, shots,
                                    extra or None)
    else:
        result = run_profile(args.adb, serial, package, label, args.fly_seconds,
                             shots, extra or None)
    if result:
        results.append(result)

    # после прогонов возвращаем ключи сценария: релизное поведение не меняется
    apply_extra(args.adb, serial, {key: "0" for key in extra})
    shell(args.adb, serial, "am force-stop %s" % package)

    write_report(args.out, model(args.adb, serial), results, shots)
    print("снимки: %s" % shots)
    return 0


if __name__ == "__main__":
    sys.exit(main())
