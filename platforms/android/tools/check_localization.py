#!/usr/bin/env python3
"""
Проверка полноты локализации LiveTV.

Сверяет базовый набор строк (res/values/strings.xml) с каждым переводом
(res/values-<язык>/strings.xml):

  * каждая переводимая строка существует в переводе и не лишняя;
  * набор позиционных аргументов (%1$s, %2$d …) совпадает;
  * у plurals совпадают имена количеств, которые есть в базе.

Запуск (из корня проекта):  python3 platforms/android/tools/check_localization.py
Запуск (из платформы):      python3 tools/check_localization.py
Код 0 — расхождений нет, 1 — есть (список печатается).

Автор: SnowCat.
"""

import os
import re
import sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
BASE = os.path.join(RES, "values", "strings.xml")

ARG = re.compile(r"%(?:(\d+)\$)?[a-zA-Z]")


def load(path):
    tree = ET.parse(path)
    strings = {}
    plurals = {}
    for node in tree.getroot():
        if node.tag == "string":
            name = node.get("name")
            strings[name] = {
                "text": "".join(node.itertext()),
                "translatable": node.get("translatable") != "false",
            }
        elif node.tag == "plurals":
            name = node.get("name")
            plurals[name] = {
                item.get("quantity"): "".join(item.itertext())
                for item in node
                if item.tag == "item"
            }
    return strings, plurals


def args_of(text):
    """Позиционные аргументы строки: %1$s и %d считаются по индексу появления."""
    result = []
    implicit = 0
    for match in ARG.finditer(text):
        if match.group(1):
            result.append(int(match.group(1)))
        else:
            implicit += 1
            result.append(implicit)
    return sorted(result)


def main():
    problems = []
    base_strings, base_plurals = load(BASE)
    locales = []
    for entry in sorted(os.listdir(RES)):
        if entry.startswith("values-") and os.path.isdir(os.path.join(RES, entry)):
            path = os.path.join(RES, entry, "strings.xml")
            if os.path.isfile(path):
                locales.append((entry, path))
    if not locales:
        problems.append("нет ни одного перевода values-*/strings.xml")

    for locale, path in locales:
        strings, plurals = load(path)
        for name, meta in base_strings.items():
            if not meta["translatable"]:
                continue
            if name not in strings:
                problems.append("%s: нет строки %s" % (locale, name))
                continue
            if args_of(meta["text"]) != args_of(strings[name]["text"]):
                problems.append("%s: у %s разные аргументы (%s vs %s)" % (
                    locale, name, args_of(meta["text"]), args_of(strings[name]["text"])))
        for name in strings:
            if name not in base_strings:
                problems.append("%s: лишняя строка %s" % (locale, name))
        for name, quantities in base_plurals.items():
            if name not in plurals:
                problems.append("%s: нет plurals %s" % (locale, name))
                continue
            for quantity in quantities:
                if quantity not in plurals[name]:
                    problems.append("%s: у plurals %s нет формы %s" % (
                        locale, name, quantity))
        for name in plurals:
            if name not in base_plurals:
                problems.append("%s: лишние plurals %s" % (locale, name))

    if problems:
        print("Локализация: расхождений %d" % len(problems))
        for problem in problems:
            print("  - " + problem)
        return 1
    print("Локализация: языков %d, строк %d, plurals %d — расхождений нет" % (
        len(locales), len(base_strings), len(base_plurals)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
