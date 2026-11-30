#!/usr/bin/env python3
# Охранитель публичного состава: проверяет, что дерево клона совпадает с
# манифестом tools/public-tree.txt и не несёт внутреннего — секретов, адресов
# домашней сети, идентификаторов магазинов, чужих материалов и абсолютных путей
# машины разработчика.
#
# Автор: SnowCat
#
# Только стандартная библиотека, нижняя граница Python 3.8.
# Запуск: python3 tools/check-public-tree.py [--root <клон>] [--json]
# Выход: 0 — находок нет; 1 — есть хотя бы одна (печатается файл и строка).

from __future__ import annotations

import argparse
import json
import os
import re
import stat
import sys

MANIFEST_NAME = "tools/public-tree.txt"

# Размер: всё крупнее порога, кроме явно разрешённых (оболочка Gradle и каталог
# дополнения из IPTV — план §8.3).
SIZE_LIMIT = 1 << 20
# Own patterns and the private substitution table are not findings: the checker
# carries them by design, and they must not be read as content of the clone.
SELF_EXEMPT = ("tools/check-public-tree.py", "tools/public-tree.txt")
SIZE_ALLOWED = ("platforms/android/gradle/wrapper/gradle-wrapper.jar",)
SIZE_ALLOWED_DIRS = ("platforms/android/app/src/main/assets/iptv/",)

# Что ни при каких условиях не имеет права лежать в публичном дереве.
# AGENTS.md в этом списке — про внутреннюю доску; публичный «README для агентов»
# разрешён отдельно ниже, только как перенос из витрины (docs/public/).
FORBIDDEN = (
    "AGENTS.md", "AGENTS.locks.yaml", "manifest.yaml",
    "docs/AGENTS-INDEX.md", ".qoder/", ".rsi/", ".mcp.json", ".cursor/",
    ".codex/", ".agents/", ".claude/", "publication/", ".idea/",
    "local.properties", ".jks", ".keystore", "build/", ".gradle/",
    "platforms/android/docs/", "platforms/android/app/src/demo/assets/",
)

# Шаблоны содержимого: секрет, внутренний адрес или идентификатор витрины.
# Проверка идёт по строке, чтобы находка показывала номер.
PATTERNS = (
    (re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY"), "приватный ключ"),
    # Идентификаторы карточек витрины: привязка к аккаунту, в клоне их нет.
    (re.compile(r"\b(?:appId|versionId)\b|\b20\d{8}\b"), "идентификатор карточки магазина"),
    # Домашний /24 владельца — именно он и ищется (сегмент задан в приватном
    # манифесте подмен). Учебные адреса-примеры (192.168.1.x) остаются: они
    # ничего не выдают. Сам сегмент здесь не называется, чтобы охранитель не
    # находил собственный комментарий в публичном клоне.
    (re.compile(r"\b192\.168\.31\.\d+\b"), "адрес домашней сети"),
    (re.compile(r"(?i)\b(password|passwd|secret|api[_-]?key|token)\s*[:=]\s*['\"][^'\"]{6,}"),
     "тайное значение в присваивании"),
    (re.compile(r"file://"), "ссылка file://"),
    (re.compile(r"[A-Za-z0-9._%+-]+@(?:gmail|yandex|mail|icloud|outlook)\.(?:ru|com)", re.I),
     "личный адрес почты"),
    (re.compile(r"\+7[\s(]?\(?\d{3}\)?[\s-]?\d{3}[\s-]?\d{2}[\s-]?\d{2}"), "номер телефона"),
)

# Текстовые абсолюты проверяются только в коде и сборочных файлах: в открытых
# данных (каталог iptv-org) `/home/…` встречается как часть адреса сайта.
PATH_SCAN_SUFFIXES = (".kt", ".kts", ".gradle", ".sh", ".py", ".md", ".xml", ".yaml",
                      ".yml", ".pro", ".properties")
PATH_PATTERNS = (
    (re.compile(r"(?<![\w.])/Users/[A-Za-z0-9._-]+/"), "абсолютный путь macOS"),
    (re.compile(r"(?<![\w.])/home/[A-Za-z0-9._-]+/"), "абсолютный путь Linux"),
    (re.compile(r"(?<![\w.])/Volumes/[A-Za-z0-9._-]+/"), "абсолютный путь тома"),
    (re.compile(r"[A-Za-z]:\\Users\\"), "абсолютный путь Windows"),
)
# Токеноподобная строка ищется в коде: в каталоге каналов такие последовательности
# — часть чужих адресов и названий.
TOKEN_PATTERNS = (
    (re.compile(r"\b[0-9a-f]{32}\b"), "похоже на токен или подпись (32 hex)"),
)

# Файлы, через которые идёт сборка: в них не должно импортов вне stdlib (PIL).
BUILD_PATH_SUFFIXES = (
    "platforms/android/tools/svg_to_vector.py",
    "platforms/android/tools/check_localization.py",
    "platforms/android/tools/measure_f21.py",
    "platforms/android/tools/livetv_family.py",
    "tools/bootstrap.py",
)
THIRD_PARTY_IMPORTS = ("PIL", "numpy", "requests", "cryptography")


def iter_all(root):
    """Один обход дерева: список путей относительно корня клона."""
    paths = []
    for directory, names, files in os.walk(root):
        names[:] = [d for d in names if d not in (".git", "build", ".gradle",
                                                  ".tools", "__pycache__")]
        for name in files:
            paths.append(os.path.relpath(os.path.join(directory, name), root)
                         .replace(os.sep, "/"))
    return paths


def read_manifest(path):
    """Разбор манифеста: (включения, исключения, переносы, подмены)."""
    includes, excludes, renames, substitutes = [], [], {}, []
    if not os.path.exists(path):
        raise SystemExit("манифест не найден: {0}".format(path))
    with open(path, encoding="utf-8") as handle:
        for raw in handle:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            kind, _, body = line.partition(" ")
            if kind == "+":
                includes.append(body.strip())
            elif kind == "-":
                excludes.append(body.strip())
            elif kind == "=":
                target, _, source = body.partition("=")
                renames[target.strip()] = source.strip()
            elif kind == "~":
                _, _, rest = body.partition(" ")
                path_, sep, tail = rest.partition("|")
                if not sep:
                    continue
                find, _, replace = tail.partition("|")
                substitutes.append((path_.strip(), find, replace))
    return includes, excludes, renames, substitutes


def pattern_to_regex(glob):
    """Глоб манифеста в регулярку пути (звёздочка-звёздочка рекурсивна)."""
    out = []
    index = 0
    while index < len(glob):
        if glob.startswith("**/", index):
            out.append("(?:.*/)?")
            index += 3
        elif glob.startswith("**", index):
            out.append(".*")
            index += 2
        elif glob[index] == "*":
            out.append("[^/]*")
            index += 1
        elif glob[index] == "?":
            out.append("[^/]")
            index += 1
        else:
            out.append(re.escape(glob[index]))
            index += 1
    return re.compile("^" + "".join(out) + "$")


def matches(path, globs):
    return any(pattern_to_regex(glob).match(path) for glob in globs)


def check_tree(root, includes, excludes, renames, substitutes):
    """Список находок: (файл, строка, смысл)."""
    findings = []
    present = iter_all(root)
    count = len(present)
    allowed = {path for path in present if matches(path, includes)}
    allowed |= set(renames.keys())   # перенесённая витрина лежит под новым именем
    allowed -= {path for path in present
                if matches(path, excludes) and path not in renames}
    for path in sorted(present):
        # 1. состав
        if path not in allowed:
            findings.append((path, 0, "вне манифеста публичного состава"))
            continue
        # 2. запрещённые пути
        for forbidden in FORBIDDEN:
            if forbidden.endswith("/") and path.startswith(forbidden):
                findings.append((path, 0, "запрещённый путь: {0}".format(forbidden)))
            elif not forbidden.endswith("/") and path == forbidden:
                # Публичный AGENTS.md — только если он пришёл из витрины переносом.
                if path == "AGENTS.md" and path in renames:
                    continue
                findings.append((path, 0, "запрещённый путь: {0}".format(forbidden)))
        # 3. размер
        size = os.path.getsize(os.path.join(root, path))
        if size > SIZE_LIMIT and path not in SIZE_ALLOWED and not path.startswith(
                SIZE_ALLOWED_DIRS):
            findings.append((path, 0, "файл {0} Б крупнее порога 1 МБ".format(size)))
        # 4. содержимое — только для текста
        if not textlike(root, path):
            continue
        if path in SELF_EXEMPT:
            continue
        with open(os.path.join(root, path), encoding="utf-8", errors="replace") as handle:
            patterns = list(PATTERNS)
            if path.endswith(PATH_SCAN_SUFFIXES):
                patterns += PATH_PATTERNS
            if path.endswith((".kt", ".kts", ".gradle", ".sh", ".py", ".xml",
                              ".yaml", ".yml", ".properties")):
                patterns += TOKEN_PATTERNS
            for number, line in enumerate(handle, 1):
                for pattern, meaning in patterns:
                    if pattern.search(line):
                        findings.append((path, number, meaning))
        # 5. PIL на пути сборки
        if path in BUILD_PATH_SUFFIXES:
            for module in THIRD_PARTY_IMPORTS:
                if re.search(r"^\s*(?:import|from)\s+" + re.escape(module),
                             read_text(root, path), re.M):
                    findings.append((path, 0, "импорт {0} на пути сборки".format(module)))
    # 6. обязательные файлы витрины
    for required in ("README.md", "LICENSE", "NOTICE", "build.sh", ".gitignore"):
        if not os.path.exists(os.path.join(root, required)):
            findings.append((required, 0, "обязательный файл публичной ветки отсутствует"))
    # 7. исполнительный бит gradlew
    wrapper = os.path.join(root, "platforms", "android", "gradlew")
    if os.path.exists(wrapper) and not (os.stat(wrapper).st_mode & stat.S_IXUSR):
        findings.append(("platforms/android/gradlew", 0, "нет исполнительного бита"))
    # 8. подмены должны быть применены (иначе в клоне остался домашний адрес)
    for path, find, _ in substitutes:
        if not os.path.exists(os.path.join(root, path)):
            findings.append((path, 0, "файл из манифеста не перенесён"))
        elif find in read_text(root, path):
            findings.append((path, 0, "подмена не применена: встречается {0}".format(find)))
    # 9. неразрешённые относительные ссылки в README
    readme = os.path.join(root, "README.md")
    if os.path.exists(readme):
        for number, line in enumerate(read_text(root, "README.md").splitlines(), 1):
            for link in re.findall(r"\]\((?!https?:|mailto:|#)([^)\s]+)\)", line):
                target = os.path.normpath(os.path.join(root, link.split("#")[0]))
                if not os.path.exists(target):
                    findings.append(("README.md", number,
                                     "неразрешённая ссылка: {0}".format(link)))
    return findings, count


def textlike(root, path):
    if path.endswith((".png", ".jpg", ".jpeg", ".webp", ".gif", ".jar", ".apk",
                      ".aab", ".ttf", ".otf", ".mp4", ".so", ".bin", ".zip", ".icns")):
        return False
    return True


def read_text(root, path):
    with open(os.path.join(root, path), encoding="utf-8", errors="replace") as handle:
        return handle.read()


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Проверка публичного состава дерева клона.")
    parser.add_argument("--root", default=os.getcwd())
    parser.add_argument("--manifest", default=None)
    parser.add_argument("--json", action="store_true")
    args = parser.parse_args(argv)

    root = os.path.abspath(args.root)
    manifest = args.manifest or os.path.join(root, MANIFEST_NAME)
    includes, excludes, renames, substitutes = read_manifest(manifest)
    # Манифест читается из приватного дерева: в публичной ветке его нет.
    if not os.path.exists(manifest):
        manifest = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                                "public-tree.txt")
        includes, excludes, renames, substitutes = read_manifest(manifest)

    findings, count = check_tree(root, includes, excludes, renames, substitutes)
    if args.json:
        print(json.dumps([{"file": p, "line": n, "reason": r}
                          for p, n, r in findings], ensure_ascii=False, indent=2))
    else:
        for path, number, reason in findings:
            print("{0}{1}: {2}".format(path, ":" + str(number) if number else "", reason))
        print("проверено файлов: {0}; находок: {1}".format(count, len(findings)))
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
