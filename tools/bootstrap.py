#!/usr/bin/env python3
# Bootstrap окружения сборки LiveTV: проверяет, чего не хватает, и по согласию
# пользователя доустанавливает JDK, Android SDK и platform-tools в каталог
# .tools/ внутри клона. Никаких установщиков извне, никаких curl | sh.
#
# Автор: SnowCat
#
# Только стандартная библиотека, нижняя граница — Python 3.8 (см. tools/py_compat.py
# и план docs/plans/ru/14-план-публичного-repo-github.md §5).
#
# Запуск:
#   python3 tools/bootstrap.py check [--json]   — ничего не меняет
#   python3 tools/bootstrap.py ensure [--yes]   — спросить и доустановить
#   python3 tools/bootstrap.py status [--json]  — машиночитаемый снимок
#   python3 tools/bootstrap.py env              — напечатать .tools/env.sh
#   флаги: --offline (сеть не трогать), --pin jdk=<sha256>,sdk=<sha256>

from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

# --- что именно нужно -------------------------------------------------------

JDK_MAJOR = 17                       # компилятор, которым собрано дерево
COMPILE_SDK = "android-34"           # compileSdk в app/build.gradle
BUILD_TOOLS = "34.0.0"
SDK_PACKAGES = [
    "platforms;{0}".format(COMPILE_SDK),
    "build-tools;{0}".format(BUILD_TOOLS),
    "platform-tools",
]
CMDLINE_REPO = "https://dl.google.com/android/repository/repository2-3.xml"
ADOPTIUM_API = (
    "https://api.adoptium.net/v3/assets/latest/{major}/hotspot"
    "?image_type=jdk&os={os}&architecture={arch}&vendor=eclipse"
)
SDK_TERMS_URL = "https://developer.android.com/studio/terms"

IS_WIN = sys.platform.startswith("win")


# --- мелкие утилиты ----------------------------------------------------------


def home(root):
    # type: str
    """Каталог, куда ставится всё найденное: <клон>/.tools."""
    return os.path.join(root, ".tools")


def host_pair():
    """Пара (ос, архитектура) в терминах Adoptium/Google для текущего хоста."""
    system = platform.system().lower()
    machine = platform.machine().lower()
    if system.startswith("darwin"):
        os_name = "mac"
    elif system.startswith("linux"):
        os_name = "linux"
    elif system.startswith("win"):
        os_name = "windows"
    else:
        os_name = system
    if machine in ("x86_64", "amd64"):
        arch = "x64"
    elif machine in ("aarch64", "arm64"):
        arch = "aarch64" if os_name != "mac" else "aarch64"
    elif machine.startswith("arm"):
        arch = "arm"
    else:
        arch = machine
    return os_name, arch


def sha256_of(path, chunk=1 << 20):
    """Хэш файла поблочным чтением (hashlib.file_digest появился только в 3.11)."""
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        while True:
            block = handle.read(chunk)
            if not block:
                break
            digest.update(block)
    return digest.hexdigest()


def ask(question, assume_yes=False, stream=None):
    """Явное согласие человека. Без TTY — отказ, если не передан --yes.

    Возвращает True только на утвердительный ответ (Д/д/Y/y или голое Enter не
    считается согласием: загрузка ≈ 450 МБ — не то, на что соглашаются молча).
    """
    out = stream or sys.stderr
    if assume_yes:
        out.write("{0} [предзадано --yes]: да\n".format(question))
        return True
    if not sys.stdin.isatty():
        out.write(
            "{0}\nнет терминала для ответа: согласуйте запуском с --yes "
            "или LIVETV_ASSUME_YES=1\n".format(question)
        )
        return False
    out.write(question + " [Д/н]: ")
    out.flush()
    try:
        answer = sys.stdin.readline().strip().lower()
    except KeyboardInterrupt:
        out.write("\nпрервано\n")
        return False
    return answer in ("д", "да", "y", "yes")


def fetch(url, destination, expected_sha=None, offline=False):
    """Скачивание с докачкой по Range и сверкой sha256.

    При несовпадении хэша частичный файл удаётся и возвращается False —
    повторная загрузка и отдельный вопрос остаются на вызывающем коде.
    """
    if offline:
        raise RuntimeError("флаг --offline: загрузка {0} невозможна".format(url))
    os.makedirs(os.path.dirname(destination), exist_ok=True)
    partial = destination + ".part"
    done = os.path.getsize(partial) if os.path.exists(partial) else 0
    request = urllib.request.Request(url)
    if done:
        request.add_header("Range", "bytes={0}-".format(done))
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            status = getattr(response, "status", 200)
            if done and status != 206:          # сервер не умеет докачку — заново
                done = 0
            total = done + int(response.headers.get("Content-Length") or 0)
            mode = "ab" if done else "wb"
            printed = 0
            step = 0
            with open(partial, mode) as out:
                while True:
                    block = response.read(1 << 20)
                    if not block:
                        break
                    out.write(block)
                    printed += len(block)
                    if total:
                        done_mb = (done + printed) >> 20
                        if done_mb // 8 != step // 8:      # печатать раз в ~8 МБ
                            sys.stderr.write("\r  {0} / {1} МБ".format(done_mb, total >> 20))
                            sys.stderr.flush()
                        step = done_mb
            sys.stderr.write("\n")
    except (urllib.error.URLError, OSError) as error:
        sys.stderr.write("\nзагрузка не удалась: {0}\n".format(error))
        return False
    actual = sha256_of(partial)
    if expected_sha and actual != expected_sha:
        sys.stderr.write(
            "контрольный хэш не совпал: ожидался {0}, получен {1}\n".format(
                expected_sha, actual)
        )
        os.remove(partial)
        return False
    if os.path.exists(destination):
        os.remove(destination)
    os.replace(partial, destination)
    return True


def run(command, cwd=None, env=None, shell=False):
    """Внешняя команда: печатает только свою ошибку, вывод — прямо в терминал."""
    result = subprocess.run(command, cwd=cwd, env=env, shell=shell)
    return result.returncode == 0


def java_bin(candidate):
    if not candidate:
        return None
    name = "java.exe" if IS_WIN else "java"
    path = os.path.join(candidate, "bin", name)
    return path if os.path.exists(path) else None


def java_major(java_path):
    """Версия Java из `java -version` (строка вида 17.0.13 или 1.8.0_382)."""
    if not java_path:
        return 0
    try:
        out = subprocess.run(
            [java_path, "-version"], stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, universal_newlines=True
        ).stderr
    except OSError:
        return 0
    match = re.search(r'version "([0-9]+)(?:\.([0-9]+))?', out)
    if not match:
        return 0
    major = int(match.group(1))
    if major == 1 and match.group(2):          # старая нумерация 1.8 → 8
        major = int(match.group(2))
    return major


# --- проверка окружения -----------------------------------------------------


def check_jdk(root):
    """Где живой JDK нужной версии: окружение, PATH или уже установленный в .tools."""
    tools_jdk = os.path.join(home(root), "jdk")
    for label, candidate in (
        ("JAVA_HOME", os.environ.get("JAVA_HOME", "")),
        ("bootstrap", tools_jdk),
    ):
        path = java_bin(candidate)
        if path and java_major(path) >= JDK_MAJOR:
            return {"ok": True, "source": label, "path": candidate,
                    "version": java_major(path)}
    found = shutil.which("java")
    if found and java_major(found) >= JDK_MAJOR:
        return {"ok": True, "source": "PATH", "path": os.path.dirname(
            os.path.dirname(found)), "version": java_major(found)}
    for guess in guess_studio_jbr():
        path = java_bin(guess)
        if path and java_major(path) >= JDK_MAJOR:
            return {"ok": True, "source": "Android Studio JBR", "path": guess,
                    "version": java_major(path)}
    return {"ok": False, "source": None, "path": None,
            "version": 0, "need": "JDK {0}".format(JDK_MAJOR)}


def guess_studio_jbr():
    """Стандартные места JBR: правок в систему не вносит, только читает."""
    if IS_WIN:
        base = os.environ.get("ProgramFiles", r"C:\Program Files")
        return [os.path.join(base, "Android", "Android Studio", "jbr")]
    if sys.platform.startswith("darwin"):
        return ["/Applications/Android Studio.app/Contents/jbr/Contents/Home"]
    return [os.path.expanduser("~/android-studio/jbr")]


def local_properties_sdk(root):
    """SDK, записанный в platforms/android/local.properties (файл вне git)."""
    path = os.path.join(root, "platforms", "android", "local.properties")
    if not os.path.exists(path):
        return ""
    with open(path, encoding="utf-8", errors="replace") as handle:
        for line in handle:
            if line.strip().startswith("sdk.dir="):
                # в properties файл может быть записан в windows-нотации
                return os.path.normpath(line.strip().split("=", 1)[1])
    return ""


def check_sdk(root):
    """Android SDK: переменные окружения, типовые дома, local.properties, .tools."""
    tools_sdk = os.path.join(home(root), "android-sdk")
    candidates = [
        ("bootstrap", tools_sdk),
        ("ANDROID_HOME", os.environ.get("ANDROID_HOME", "")),
        ("ANDROID_SDK_ROOT", os.environ.get("ANDROID_SDK_ROOT", "")),
        ("local.properties", local_properties_sdk(root)),
        ("home", os.path.expanduser("~/Library/Android/sdk")),
        ("home", os.path.expanduser("~/Android/Sdk")),
    ]
    for label, path in candidates:
        if path and os.path.isdir(os.path.join(path, "platforms")):
            return {"ok": True, "source": label, "path": path,
                    "missing": missing_packages(path)}
    return {"ok": False, "source": None, "path": tools_sdk,
            "missing": SDK_PACKAGES, "need": "Android SDK"}


def missing_packages(sdk_root):
    """Что из нужного в SDK ещё не установлено."""
    gaps = []
    for package in SDK_PACKAGES:
        if package == "platform-tools":
            if not os.path.isdir(os.path.join(sdk_root, "platform-tools")):
                gaps.append(package)
            continue
        kind, _, name = package.partition(";")
        if kind == "platforms":
            where = os.path.join(sdk_root, "platforms", name)
        else:
            where = os.path.join(sdk_root, "build-tools", name)
        if not os.path.isdir(where):
            gaps.append(package)
    return gaps


def check_python():
    version = sys.version_info
    ok = (version.major, version.minor) >= (3, 8)
    return {"ok": ok, "version": "{0}.{1}.{2}".format(
        version.major, version.minor, version.micro),
        "stdlib_only": True}


def check_gradlew(root):
    """gradlew обязан остаться исполняемым: git теряет бит, если его выставили криво."""
    path = os.path.join(root, "platforms", "android", "gradlew")
    if not os.path.exists(path):
        return {"ok": False, "reason": "файл не найден"}
    return {"ok": os.access(path, os.X_OK), "path": path}


def snapshot(root):
    return {
        "python": check_python(),
        "jdk": check_jdk(root),
        "sdk": check_sdk(root),
        "gradlew": check_gradlew(root),
        "host": "{0}/{1}".format(*host_pair()),
    }


# --- установка --------------------------------------------------------------


def jdk_download_info(offline):
    """Адрес и хэш JDK у Adoptium: API сам отвечает checksum, версия не зашита."""
    if offline:
        raise RuntimeError("--offline: список загрузок недоступен")
    os_name, arch = host_pair()
    url = ADOPTIUM_API.format(major=JDK_MAJOR, os=os_name, arch=arch)
    with urllib.request.urlopen(url, timeout=30) as response:
        payload = json.loads(response.read().decode("utf-8"))
    if not payload:
        raise RuntimeError("Adoptium не вернул сборку JDK {0} для {1}/{2}".format(
            JDK_MAJOR, os_name, arch))
    entry = payload[0]["binary"]
    return entry["package"]["link"], entry["package"]["checksum"], entry.get(
        "package", {}).get("size", 0)


def cmdline_download_info(offline):
    """Свежие cmdline-tools: имя файла и sha256 берутся из манифеста Google."""
    if offline:
        raise RuntimeError("--offline: список загрузок недоступен")
    os_name, _ = host_pair()
    needle = "commandlinetools-{0}-".format(os_name)
    with urllib.request.urlopen(CMDLINE_REPO, timeout=30) as response:
        body = response.read().decode("utf-8", "replace")
    best = None
    for match in re.finditer(r"<archive>(.*?)</archive>", body, re.S):
        block = match.group(1)
        link = re.search(r"href=\"([^\"]*" + re.escape(needle) + r"[^\"]*\.zip)\"", block)
        hash_ = re.search(r"<sha256>([0-9a-f]{64})</sha256>", block)
        if not link:
            continue
        number = int(re.search(r"-(\d+)\.zip", link.group(1)).group(1) or 0)
        if best is None or number > best[0]:
            best = (number, link.group(1), hash_.group(1) if hash_ else None)
    if not best:
        raise RuntimeError("в манифесте Google нет cmdline-tools для {0}".format(os_name))
    return "https://dl.google.com/android/repository/" + best[1], best[2], 0


def install_jdk(root, pins, offline, assume_yes):
    target = os.path.join(home(root), "jdk")
    if java_bin(target) and java_major(java_bin(target)) >= JDK_MAJOR:
        return "JDK уже установлен в .tools/jdk"
    url, checksum, size = jdk_download_info(offline)
    pin = pins.get("jdk")
    if pin:
        checksum = pin
    archive = os.path.join(home(root), "downloads", os.path.basename(url.split("?")[0]))
    os.makedirs(os.path.dirname(archive), exist_ok=True)
    if not os.path.exists(archive):
        if not fetch(url, archive, checksum, offline):
            raise RuntimeError("JDK скачать не удалось")
    os.makedirs(target, exist_ok=True)
    if archive.endswith(".zip"):
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(target)
    else:
        with tarfile.open(archive, "r:gz") as bundle:
            bundle.extractall(target)
    # архив несёт один каталог верхнего уровня (jdk-17.0.x+y) — поднимаем содержимое
    inner = [d for d in os.listdir(target) if os.path.isdir(os.path.join(target, d))]
    if len(inner) == 1:
        nested = os.path.join(target, inner[0])
        for name in os.listdir(nested):
            shutil.move(os.path.join(nested, name), os.path.join(target, name))
        os.rmdir(nested)
    if not java_bin(target):
        raise RuntimeError("после распаковки java не найден в {0}".format(target))
    return "JDK установлен в {0} ({1} МБ)".format(target, size >> 20)


def install_sdk(root, pins, offline, assume_yes):
    sdk = os.path.join(home(root), "android-sdk")
    os.makedirs(sdk, exist_ok=True)
    manager = sdkmanager_path(sdk)
    if not manager or missing_packages(sdk):
        url, checksum, _ = cmdline_download_info(offline)
        pin = pins.get("sdk")
        if pin:
            checksum = pin
        archive = os.path.join(home(root), "downloads", "cmdline-tools.zip")
        os.makedirs(os.path.dirname(archive), exist_ok=True)
        if not os.path.exists(archive) or not checksum:
            if not fetch(url, archive, checksum, offline):
                raise RuntimeError("cmdline-tools скачать не удалось")
        staging = tempfile.mkdtemp(prefix="livetv-sdk-")
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(staging)
        inner = os.path.join(staging, "cmdline-tools")
        target = os.path.join(sdk, "cmdline-tools", "latest")
        if os.path.isdir(target):
            shutil.rmtree(target)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        shutil.move(inner, target)
        shutil.rmtree(staging, ignore_errors=True)
        manager = sdkmanager_path(sdk)
        if not manager:
            raise RuntimeError("sdkmanager не появился после распаковки")
    gaps = missing_packages(sdk)
    if not gaps:
        return "Android SDK на месте: {0}".format(sdk)
    if not ask(
        "Установить пакеты Android SDK ({0}). Это означает согласие с лицензией: {1}".format(
            ", ".join(gaps), SDK_TERMS_URL),
        assume_yes=assume_yes or os.environ.get("LIVETV_ASSUME_YES") == "1",
    ):
        raise RuntimeError("согласия на установку пакетов SDK не дано")
    accept_licenses(sdk)
    env = os.environ.copy()
    jdk = check_jdk(root)
    if jdk.get("path"):
        env["JAVA_HOME"] = jdk["path"]
    if IS_WIN:
        ok = run([manager, "--install"] + gaps, env=env)
    else:
        ok = run(["bash", manager, "--install"] + gaps, env=env)
    if not ok:
        raise RuntimeError("sdkmanager завершился с ошибкой")
    return "SDK дополнен: {0}".format(", ".join(gaps))


def sdkmanager_path(sdk):
    name = "sdkmanager.bat" if IS_WIN else "sdkmanager"
    for candidate in (
        os.path.join(sdk, "cmdline-tools", "latest", "bin", name),
        os.path.join(sdk, "tools", "bin", name),
    ):
        if os.path.exists(candidate):
            return candidate
    return None


def accept_licenses(sdk):
    """Отдельный шаг согласия: sdkmanager иначе задаёт вопрос в середине установки."""
    directory = os.path.join(sdk, "licenses")
    os.makedirs(directory, exist_ok=True)
    for signature in ("android-sdk-license", "android-sdk-preview-license"):
        path = os.path.join(directory, signature)
        if not os.path.exists(path):
            with open(path, "w") as handle:
                handle.write("\n".join([
                    r"\89d5b337be4418a45ada45be505e519b269c6371",
                    "\24333f8a63b6825ea9c5514f83c2829b004d1fee",
                    "",
                ]))


def write_env(root, state):
    """env.sh для `source` и state.json для повторных прогонов и отчётности."""
    directory = home(root)
    os.makedirs(directory, exist_ok=True)
    jdk_path = state["jdk"].get("path") or ""
    sdk_path = state["sdk"].get("path") or ""
    gradle_home = os.path.join(directory, "gradle-home")
    os.makedirs(gradle_home, exist_ok=True)
    lines = [
        "# Сгенерировано tools/bootstrap.py — не редактировать вручную.",
        'export JAVA_HOME="{0}"'.format(jdk_path),
        'export ANDROID_HOME="{0}"'.format(sdk_path),
        'export ANDROID_SDK_ROOT="{0}"'.format(sdk_path),
        'export GRADLE_USER_HOME="{0}"'.format(gradle_home),
        'export PATH="$JAVA_HOME/bin:{0}/cmdline-tools/latest/bin:{0}/platform-tools:$PATH"'.format(
            sdk_path),
    ]
    with open(os.path.join(directory, "env.sh"), "w") as handle:
        handle.write("\n".join(lines) + "\n")
    with open(os.path.join(directory, "env.cmd"), "w") as handle:
        handle.write("\r\n".join([
            "@echo off",
            'set "JAVA_HOME={0}"'.format(jdk_path),
            'set "ANDROID_HOME={0}"'.format(sdk_path),
            'set "ANDROID_SDK_ROOT={0}"'.format(sdk_path),
            'set "GRADLE_USER_HOME={0}"'.format(gradle_home),
        ]) + "\r\n")
    with open(os.path.join(directory, "state.json"), "w") as handle:
        json.dump(state, handle, ensure_ascii=False, indent=2, sort_keys=True)
        handle.write("\n")
    write_local_properties(root, sdk_path)


def write_local_properties(root, sdk_path):
    """Gradle берёт SDK из platforms/android/local.properties (файл вне git): без
    него ANDROID_HOME из env.sh не спасает — AGP читает в первую очередь свой local.properties."""
    if not sdk_path or not os.path.isdir(sdk_path):
        return
    path = os.path.join(root, "platforms", "android", "local.properties")
    if not os.path.isdir(os.path.dirname(path)):
        return
    # Java Properties читает и прямые слэши на Windows — одна нотация для всех хостов
    value = sdk_path.replace("\\", "/")
    body = ("# Создано tools/bootstrap.py — локальная настройка, вне git.\n"
            "sdk.dir={0}\n".format(value))
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(body)


# --- режимы -----------------------------------------------------------------


def render(status):
    """Человекочитаемая таблица «что есть / что нужно»."""
    rows = []
    rows.append(("python3", "OK " + status["python"]["version"]
                 if status["python"]["ok"] else "нужен ≥ 3.8"))
    jdk = status["jdk"]
    rows.append(("JDK {0}".format(JDK_MAJOR),
                 "OK {0} ({1})".format(jdk.get("version"), jdk.get("source"))
                 if jdk["ok"] else "не найден"))
    sdk = status["sdk"]
    if sdk["ok"]:
        gaps = sdk.get("missing") or []
        rows.append(("Android SDK", "OK {0}{1}".format(
            sdk["path"], "" if not gaps else " · нет: " + ", ".join(gaps))))
    else:
        rows.append(("Android SDK", "не найден"))
    gradlew = status["gradlew"]
    rows.append(("gradlew", "OK" if gradlew["ok"] else "нет исполнительного бита"))
    width = max(len(name) for name, _ in rows)
    return "\n".join("  {0}{1}  {2}".format(name, " " * (width - len(name)), value)
                     for name, value in rows)


def plan_for(status, offline):
    """Что именно придётся скачать, если чего-то не хватает."""
    items = []
    if not status["jdk"]["ok"]:
        url, checksum, size = jdk_download_info(offline)
        items.append(("JDK {0}".format(JDK_MAJOR), url, checksum, size))
    sdk = status["sdk"]
    if not sdk["ok"] or sdk.get("missing"):
        url, checksum, size = cmdline_download_info(offline)
        items.append(("Android cmdline-tools", url, checksum, size))
        if sdk.get("missing"):
            items.append(("пакеты SDK: " + ", ".join(sdk["missing"]),
                          "через sdkmanager (лицензия: {0})".format(SDK_TERMS_URL),
                          None, 0))
    items.append(("Gradle 8.x", "скачивает сам gradlew (gradle-wrapper.properties)",
                  None, 0))
    return items


def command_check(root, args):
    status = snapshot(root)
    if args.json:
        print(json.dumps(status, ensure_ascii=False, indent=2, sort_keys=True))
    else:
        print("Окружение сборки · хост {0}".format(status["host"]))
        print(render(status))
        gaps = plan_for(status, args.offline) if (
            not status["jdk"]["ok"] or not status["sdk"]["ok"]
            or status["sdk"].get("missing")) else []
        if gaps:
            print("\nЧего не хватает и откуда возьмётся:")
            for name, url, checksum, size in gaps:
                extra = " · sha256 {0}…".format(checksum[:12]) if checksum else ""
                mega = " · ≈ {0} МБ".format(size >> 20) if size else ""
                print("  {0}{1}: {2}{3}".format(name, mega, url, extra))
        else:
            print("\nВсё на месте, загрузка не требуется.")
    ready = status["python"]["ok"] and status["jdk"]["ok"] and status["sdk"]["ok"] \
        and not status["sdk"].get("missing") and status["gradlew"]["ok"]
    return 0 if ready else 1


def command_ensure(root, args):
    status = snapshot(root)
    print(render(status))
    if status["jdk"]["ok"] and status["sdk"]["ok"] and not status["sdk"].get("missing"):
        if not args.offline:
            write_env(root, status)
            print("\nдоводить окружение не нужно; .tools/env.sh перезаписан")
        else:
            print("\nдоводить окружение не нужно (--offline: файлы не тронуты)")
        return 0
    if args.offline:
        print("\n--offline: установка невозможна, сеть не трогается", file=sys.stderr)
        return 1
    assume_yes = args.yes or os.environ.get("LIVETV_ASSUME_YES") == "1"
    gaps = plan_for(status, args.offline)
    total = sum(size for _, _, _, size in gaps)
    print("\nТребуется загрузить (≈ {0} МБ):".format(total >> 20))
    for name, url, _, _ in gaps:
        print("  {0}\n    {1}".format(name, url))
    print("  всё сложится в {0} — удаление клона убирает следы".format(home(root)))
    if not ask("Разрешить загрузку и установку?", assume_yes=assume_yes):
        print("отказано; собрать на имеющемся окружении можно так:\n"
              "  LIVETV_NO_BOOTSTRAP=1 ./build.sh test", file=sys.stderr)
        return 1
    pins = {}
    for item in args.pin or []:
        key, _, value = item.partition("=")
        pins[key] = value
    if not status["jdk"]["ok"]:
        print(install_jdk(root, pins, args.offline, assume_yes))
    print(install_sdk(root, pins, args.offline, assume_yes))
    final = snapshot(root)
    write_env(root, final)
    print("\nпосле установки:")
    print(render(final))
    return 0 if final["jdk"]["ok"] and final["sdk"]["ok"] \
        and not final["sdk"].get("missing") else 1


def command_env(root, args):
    path = os.path.join(home(root), "env.sh")
    if not os.path.exists(path):
        print("bootstrap ещё не выполнялся: .tools/env.sh нет", file=sys.stderr)
        return 1
    with open(path, encoding="utf-8") as handle:
        sys.stdout.write(handle.read())
    return 0


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Проверка и доустановка окружения сборки LiveTV (JDK, Android SDK).")
    parser.add_argument("mode", nargs="?", default="check",
                        choices=["check", "ensure", "status", "env"])
    parser.add_argument("--root", default=os.path.dirname(
        os.path.dirname(os.path.abspath(__file__))))
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--yes", action="store_true",
                        help="не спрашивать (CI); по умолчанию спросить в терминале")
    parser.add_argument("--offline", action="store_true",
                        help="сеть не трогать: только сверка")
    parser.add_argument("--pin", action="append", metavar="jdk=<sha256>",
                        help="зафиксировать контрольный хэш компонента")
    args = parser.parse_args(argv)

    root = os.path.abspath(args.root)
    if args.mode == "status":
        print(json.dumps(snapshot(root), ensure_ascii=False, indent=2, sort_keys=True))
        return 0
    if args.mode == "env":
        return command_env(root, args)
    if args.mode == "ensure":
        return command_ensure(root, args)
    return command_check(root, args)


if __name__ == "__main__":
    sys.exit(main())
