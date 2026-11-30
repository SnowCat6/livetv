#!/usr/bin/env python3
# Статический сканер нижней границы Python для скриптов публичной ветки.
#
# Автор: SnowCat
#
# Зачем: гейт «дерево собирается на Python 3.8» нельзя доказать через py_compile —
# компилятор только разбирает синтаксис, он не видит ни отсутствующего метода
# (str.removeprefix появился в 3.9), ни вычисления аннотаций во время работы.
# Этот сканер обходит файлы через ast и находит:
#   • вызовы и атрибуты, которых не было в заявленной версии;
#   • импорты модулей, появившихся позже заявленной версии;
#   • синтаксис более новой версии (match — 3.10, except*(A,B) — 3.11);
#   • аннотации вида `dict[str, str]` и `str | None` без
#     `from __future__ import annotations` — они вычисляются во время импорта.
#
# Запуск: python3 tools/py_compat.py --max 3.8 [путь ...]
# Выход: 0 — граница держится; 1 — найдено нарушение (печатается файл и строка).

from __future__ import annotations

import argparse
import ast
import os
import sys

# Модули стандартной библиотеки: когда появился сам модуль.
MODULE_MIN = {
    "zoneinfo": (3, 9), "graphlib": (3, 9), "tomllib": (3, 11),
    "exc": None,
}
# Атрибуты и функции: когда они появились. Проверка по имени — сознательно
# грубая: ложное срабатывание читается в отчёте, пропущенное ломает сборку.
ATTR_MIN = {
    "removeprefix": (3, 9), "removesuffix": (3, 9),
    "pairwise": (3, 10), "cache": (3, 9), "file_digest": (3, 11),
    "is_relative_to": (3, 9), "dirs_exist_ok": (3, 8),
    "anext": (3, 10), "aiter": (3, 10), "fromisoformat": (3, 7),
    "walk": (3, 12), "StrEnum": (3, 11), "ExceptionGroup": (3, 11),
    "tomllib": (3, 11),
}
# except* (PEP 654) — 3.11; `except (A, B)` легален давно и не находка.
# Встроенные обобщённые типы (list[str]) в аннотациях живут с 3.9.
BUILTIN_GENERIC_MIN = (3, 9)
# Союз через `|` в аннотациях (PEP 604) — с 3.10.
UNION_OPERATOR_MIN = (3, 10)
# match/case — 3.10; групповой except — 3.11; f-string с кавычками внутри — 3.12.
MATCH_MIN = (3, 10)
EXCEPT_STAR_MIN = (3, 11)
# Точечные адреса функций и параметров, появившихся позже базовой версии:
# имя само по себе ничего не значит (walk бывает и своим).
QUALIFIED_MIN = {
    "hashlib.file_digest": (3, 11),
    "functools.cache": (3, 9), "functools.pairwise": (3, 10),
    "functools.singleton": (3, 11),
    "pathlib.Path.walk": (3, 12),
    "itertools.pairwise": (3, 10),
    "math.lcm": (3, 9), "math.nextafter": (3, 9),
    "str.removeprefix": (3, 9), "str.removesuffix": (3, 9),
}
QUALIFIED_KEYWORD = {
    "shutil.copytree": "dirs_exist_ok",
    "subprocess.run": "capture_output",
}


def future_annotations(tree):
    """Есть ли в файле `from __future__ import annotations`."""
    for node in tree.body:
        if isinstance(node, ast.ImportFrom) and node.module == "__future__":
            for alias in node.names:
                if alias.name == "annotations":
                    return True
    return False


def dotted_name(node):
    """Имя вида a.b.c из цепочки атрибутов, либо пустая строка."""
    parts = []
    while isinstance(node, ast.Attribute):
        parts.append(node.attr)
        node = node.value
    if isinstance(node, ast.Name):
        parts.append(node.id)
        return ".".join(reversed(parts))
    return ""


class Checker(ast.NodeVisitor):
    def __init__(self, limit, has_future):
        self.limit = limit
        self.has_future = has_future
        self.findings = []

    def note(self, node, message):
        self.findings.append((getattr(node, "lineno", 0), message))

    def too_new(self, minimum):
        return tuple(minimum) > self.limit

    # --- импорты ---
    def visit_Import(self, node):
        for alias in node.names:
            top = alias.name.split(".")[0]
            minimum = MODULE_MIN.get(top)
            if minimum and self.too_new(minimum):
                self.note(node, "import {0} появился в {1}.{2}".format(
                    alias.name, minimum[0], minimum[1]))
        self.generic_visit(node)

    def visit_ImportFrom(self, node):
        top = (node.module or "").split(".")[0]
        minimum = MODULE_MIN.get(top)
        if minimum and self.too_new(minimum):
            self.note(node, "из модуля {0} (появился в {1}.{2})".format(
                top, minimum[0], minimum[1]))
        if node.module == "functools":
            for alias in node.names:
                minimum = ATTR_MIN.get(alias.name)
                if minimum and self.too_new(minimum):
                    self.note(node, "functools.{0} — с {1}.{2}".format(
                        alias.name, minimum[0], minimum[1]))
        if node.module == "enum":
            for alias in node.names:
                minimum = ATTR_MIN.get(alias.name)
                if minimum and self.too_new(minimum):
                    self.note(node, "enum.{0} — с {1}.{2}".format(
                        alias.name, minimum[0], minimum[1]))
        self.generic_visit(node)

    # --- вызовы и атрибуты ---
    def visit_Call(self, node):
        func = node.func
        name = None
        if isinstance(func, ast.Attribute):
            name = func.attr
        elif isinstance(func, ast.Name):
            name = func.id
        dotted = dotted_name(func)
        minimum = QUALIFIED_MIN.get(dotted)
        if minimum and self.too_new(minimum):
            self.note(node, "{0} — с Python {1}.{2}".format(
                dotted, minimum[0], minimum[1]))
            return self.generic_visit(node)
        for keyword in node.keywords:
            owner = QUALIFIED_KEYWORD.get(dotted)
            if owner and keyword.arg == owner and self.too_new(QUALIFIED_MIN.get(
                    dotted + "." + owner, (3, 9))):
                self.note(node, "{0}({1}=) — с Python {2}.{3}".format(
                    dotted, owner, QUALIFIED_MIN.get(dotted + "." + owner, (3, 9))[0],
                    QUALIFIED_MIN.get(dotted + "." + owner, (3, 9))[1]))
        self.generic_visit(node)

    def visit_Attribute(self, node):
        dotted = dotted_name(node)
        minimum = QUALIFIED_MIN.get(dotted)
        already = any(line == getattr(node, "lineno", 0) for line, _ in self.findings)
        if minimum and self.too_new(minimum) and not already:
            self.note(node, "{0} — с Python {1}.{2}".format(
                dotted, minimum[0], minimum[1]))
        elif node.attr in ("removeprefix", "removesuffix") and self.too_new((3, 9)):
            # строковый метод у любого выражения: адрес не выводится, а граница есть
            self.note(node, ".{0}() — с Python 3.9".format(node.attr))
        self.generic_visit(node)

    # --- синтаксис более новой версии ---
    def visit_Match(self, node):
        if self.too_new(MATCH_MIN):
            self.note(node, "оператор match — с Python 3.10")
        self.generic_visit(node)

    # --- аннотации, вычисляемые во время импорта ---
    def visit_BinOp(self, node):
        if isinstance(node.op, ast.BitOr) and self.in_annotation and \
                self.too_new(UNION_OPERATOR_MIN) and not self.has_future:
            self.note(node, "`X | Y` в живой аннотации — с Python 3.10")
        self.generic_visit(node)

    def visit_Subscript(self, node):
        value = node.value
        if self.in_annotation and not self.has_future and isinstance(value, ast.Name) \
                and value.id in ("list", "dict", "set", "tuple", "type", "frozenset") \
                and self.too_new(BUILTIN_GENERIC_MIN):
            self.note(node, "встроенный дженерик {0}[...] без "
                            "`from __future__ import annotations` — с Python 3.9".format(
                                value.id))
        self.generic_visit(node)

    def visit_TryStar(self, node):
        if self.too_new(EXCEPT_STAR_MIN):
            self.note(node, "except* (PEP 654) — с Python 3.11")
        self.generic_visit(node)

    def _visit_annotation(self, node):
        previous = self.in_annotation
        self.in_annotation = True
        self.visit(node)
        self.in_annotation = previous

    def visit_AnnAssign(self, node):
        if node.annotation is not None:
            self._visit_annotation(node.annotation)
        if node.value is not None:
            self.visit(node.value)

    def visit_arg(self, node):
        if node.annotation is not None:
            self._visit_annotation(node.annotation)

    def visit_FunctionDef(self, node):
        for decorator in node.decorator_list:
            self.visit(decorator)
        for argument in list(node.args.posonlyargs) + list(node.args.args) + \
                list(node.args.kwonlyargs):
            self.visit_arg(argument)
        if node.args.vararg is not None:
            self.visit_arg(node.args.vararg)
        if node.args.kwarg is not None:
            self.visit_arg(node.args.kwarg)
        if node.returns is not None:
            self._visit_annotation(node.returns)
        for statement in node.body:
            self.visit(statement)

    visit_AsyncFunctionDef = visit_FunctionDef


def check_file(path, limit):
    """Список находок в одном файле; пустой список — граница держится."""
    try:
        with open(path, encoding="utf-8") as handle:
            source = handle.read()
    except OSError as error:
        return [(0, "не читается: {0}".format(error))]
    try:
        tree = ast.parse(source, filename=path)
    except SyntaxError as error:
        # Синтаксис новее интерпретатора, который его разбирает, — это и находка.
        return [(error.lineno or 0, "не разбирается этим Python: {0}".format(error.msg))]
    checker = Checker(limit, future_annotations(tree))
    checker.in_annotation = False
    checker.visit(tree)
    return sorted(checker.findings)


def iter_python(paths):
    for start in paths:
        if os.path.isfile(start):
            yield start
            continue
        for directory, names, files in os.walk(start):
            names[:] = [d for d in names if d not in (".git", "build", ".gradle",
                                                      ".tools", "__pycache__")]
            for name in files:
                if name.endswith(".py"):
                    yield os.path.join(directory, name)


def main(argv=None):
    parser = argparse.ArgumentParser(
        description="Проверка, что скрипты укладываются в заявленную версию Python.")
    parser.add_argument("paths", nargs="*", default=["."],
                        help="файлы или каталоги (по умолчанию — всё дерево)")
    parser.add_argument("--max", dest="limit", default="3.8",
                        help="нижняя граница, для которой обязано работать (3.8)")
    args = parser.parse_args(argv)

    try:
        major, minor = args.limit.split(".")[:2]
        limit = (int(major), int(minor))
    except ValueError:
        print("--max ждёт вид 3.8", file=sys.stderr)
        return 2

    total = 0
    scanned = 0
    for path in sorted(iter_python(args.paths)):
        scanned += 1
        findings = check_file(path, limit)
        if not findings:
            continue
        total += len(findings)
        for line, message in findings:
            print("{0}:{1}: {2}".format(path, line, message))
    print("просканировано файлов: {0}; находок: {1}; граница: {2}.{3}".format(
        scanned, total, limit[0], limit[1]))
    return 1 if total else 0


if __name__ == "__main__":
    sys.exit(main())
