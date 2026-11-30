#!/usr/bin/env python3
# platforms/android/tools/svg_to_vector.py — SVG игры → Android VectorDrawable
# Автор: SnowCat
#
# Источники лежат в platforms/android/assets/svg: ship.svg, cat.svg, dog.svg.
# Дополнительные SVG-библиотеки с <symbol> (например, livetv-icons.svg)
# конвертируются тем же инструментом на сборке: каждый symbol становится
# отдельным VectorDrawable. В Kotlin-коде SVG не разбирается — Android
# рисует готовый ресурс системными средствами.
#
# Использование:
#   svg_to_vector.py <каталог svg> <каталог drawable> [библиотека.svg ...]
#
# Конвертер поддерживает только то, что реально есть в ассетах:
# path/circle/ellipse/rect/line/polyline/polygon, заливку и обводку. Любой
# transform или неизвестный элемент — ошибка, чтобы сборка не выпустила
# молча неверную картинку.

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

SVG = "{http://www.w3.org/2000/svg}"
OUTPUTS = {
    "ship": "game_ship",
    "cat": "game_cat",
    "dog": "game_dog",
}
NAMED = {
    "black": "#000000",
    "white": "#FFFFFF",
    "red": "#FF0000",
    "none": None,
}


def fail(message: str) -> None:
    raise ValueError(message)


def style_of(node: ET.Element) -> dict[str, str]:
    """Атрибуты + inline style; inline сильнее, как в SVG."""
    style = {key: value.strip() for key, value in node.attrib.items()}
    inline = style.pop("style", "")
    for part in inline.split(";"):
        if ":" not in part:
            continue
        key, value = part.split(":", 1)
        style[key.strip()] = value.strip()
    return style


def num(style: dict[str, str], key: str, default: float = 0.0) -> float:
    raw = style.get(key)
    if raw is None:
        return default
    match = re.match(r"^\s*(-?\d+(?:\.\d+)?)", raw)
    if not match:
        fail(f"не число: {key}={raw!r}")
    return float(match.group(1))


def color(value: str, opacity: float, extra: float) -> str | None:
    """Цвет SVG → #AARRGGBB с учётом opacity и *-opacity."""
    value = value.strip()
    if value in NAMED:
        value = NAMED[value]
        if value is None:
            return None
    if value.startswith("#"):
        raw = value[1:]
        if len(raw) == 3:
            raw = "".join(ch * 2 for ch in raw)
        if len(raw) != 6:
            fail(f"неподдерживаемый цвет: {value}")
        red, green, blue = (int(raw[i : i + 2], 16) for i in (0, 2, 4))
    elif value.startswith("rgb("):
        inside = value[4:-1].replace("%", "")
        parts = [p.strip() for p in inside.split(",")]
        if len(parts) != 3:
            fail(f"неподдерживаемый цвет: {value}")
        red, green, blue = (max(0, min(255, round(float(p)))) for p in parts)
    else:
        fail(f"неподдерживаемый цвет: {value}")
    alpha = max(0.0, min(1.0, opacity * extra))
    return f"#{round(alpha * 255):02X}{red:02X}{green:02X}{blue:02X}"


def paint(style: dict[str, str], fill: bool) -> tuple[str | None, str | None]:
    opacity = num(style, "opacity", 1.0)
    key = "fill" if fill else "stroke"
    value = style.get(key, "#000000" if fill else None)
    if value is None or value == "none":
        return None, None
    extra = num(style, "fill-opacity" if fill else "stroke-opacity", 1.0)
    return color(value, opacity, extra), value


def path_attrs(style: dict[str, str], data: str) -> dict[str, str]:
    attrs = {"android:pathData": data}
    fill_color, _ = paint(style, True)
    stroke_color, _ = paint(style, False)
    if fill_color is not None:
        attrs["android:fillColor"] = fill_color
    elif stroke_color is not None:
        # У открытой линии заливки нет; явный прозрачный цвет не даёт
        # Android достроить её до чёрного полигона.
        attrs["android:fillColor"] = "#00000000"
    if stroke_color is not None:
        attrs["android:strokeColor"] = stroke_color
        attrs["android:strokeWidth"] = f"{num(style, 'stroke-width', 1.0):g}"
        linecap = style.get("stroke-linecap")
        if linecap:
            attrs["android:strokeLineCap"] = linecap
        linejoin = style.get("stroke-linejoin")
        if linejoin:
            attrs["android:strokeLineJoin"] = linejoin
        miter = style.get("stroke-miterlimit")
        if miter:
            attrs["android:strokeMiterLimit"] = miter
    return attrs


def ellipse_path(cx: float, cy: float, rx: float, ry: float) -> str:
    return (
        f"M{cx - rx:g},{cy:g}"
        f"a{rx:g},{ry:g} 0,1 1,{rx * 2:g},0"
        f"a{rx:g},{ry:g} 0,1 1,{-rx * 2:g},0Z"
    )


def rect_path(x: float, y: float, w: float, h: float, rx: float, ry: float) -> str:
    if rx <= 0.0 and ry <= 0.0:
        return f"M{x:g},{y:g}h{w:g}v{h:g}h{-w:g}Z"
    rx = min(rx, w * 0.5)
    ry = min(ry, h * 0.5)
    return (
        f"M{x + rx:g},{y:g}H{x + w - rx:g}"
        f"Q{x + w:g},{y:g} {x + w:g},{y + ry:g}"
        f"V{y + h - ry:g}Q{x + w:g},{y + h:g} {x + w - rx:g},{y + h:g}"
        f"H{x + rx:g}Q{x:g},{y + h:g} {x:g},{y + h - ry:g}"
        f"V{y + ry:g}Q{x:g},{y:g} {x + rx:g},{y:g}Z"
    )


def points_path(raw: str, close: bool) -> str:
    values = [float(v) for v in re.findall(r"-?\d+(?:\.\d+)?", raw)]
    if len(values) < 4 or len(values) % 2:
        fail(f"плохие points: {raw!r}")
    pairs = list(zip(values[0::2], values[1::2]))
    data = f"M{pairs[0][0]:g},{pairs[0][1]:g}" + "".join(
        f"L{x:g},{y:g}" for x, y in pairs[1:]
    )
    return data + ("Z" if close else "")


def convert_shape(node: ET.Element) -> dict[str, str] | None:
    # Срез вместо str.removeprefix: метод появился в 3.9, а нижняя граница
    # сборки заявлена 3.8 (план публичной ветки, §5.1 и Э3.4).
    tag = node.tag[len(SVG):] if node.tag.startswith(SVG) else node.tag
    style = style_of(node)
    if "transform" in style:
        fail(f"transform не поддержан в <{tag}>")
    if tag == "path":
        data = style.get("d")
        if not data:
            fail("path без d")
        return path_attrs(style, data)
    if tag == "circle":
        r = num(style, "r")
        return path_attrs(style, ellipse_path(num(style, "cx"), num(style, "cy"), r, r))
    if tag == "ellipse":
        return path_attrs(
            style,
            ellipse_path(
                num(style, "cx"),
                num(style, "cy"),
                num(style, "rx"),
                num(style, "ry"),
            ),
        )
    if tag == "rect":
        return path_attrs(
            style,
            rect_path(
                num(style, "x"),
                num(style, "y"),
                num(style, "width"),
                num(style, "height"),
                num(style, "rx"),
                num(style, "ry", num(style, "rx")),
            ),
        )
    if tag == "line":
        stroke, _ = paint(style, False)
        if stroke is None:
            return None
        data = (
            f"M{num(style, 'x1'):g},{num(style, 'y1'):g}"
            f"L{num(style, 'x2'):g},{num(style, 'y2'):g}"
        )
        return path_attrs(style, data)
    if tag in ("polyline", "polygon"):
        data = points_path(style.get("points", ""), tag == "polygon")
        return path_attrs(style, data)
    if tag in ("title", "desc", "defs", "metadata"):
        return None
    fail(f"неподдерживаемый элемент <{tag}>")


def write_symbol(
    source: Path,
    symbol: ET.Element,
    output: Path,
    view_box: str,
) -> None:
    parts = view_box.replace(",", " ").split()
    if len(parts) != 4:
        fail(f"{source.name}: плохой viewBox {view_box!r}")
    width, height = parts[2], parts[3]
    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        "<!-- Сгенерировано platforms/android/tools/svg_to_vector.py",
        f"     из {source}; не редактировать. -->",
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        '    android:width="14dp"',
        '    android:height="14dp"',
        f'    android:viewportWidth="{width}"',
        f'    android:viewportHeight="{height}">',
    ]
    for child in list(symbol):
        attrs = convert_shape(child)
        if attrs is None:
            continue
        rendered = " ".join(f'{key}="{value}"' for key, value in attrs.items())
        lines.append(f"    <path {rendered} />")
    lines.append("</vector>")
    output.write_text("\n".join(lines) + "\n", encoding="utf-8")


def convert_file(source: Path, destination: Path, output_name: str) -> None:
    root = ET.parse(source).getroot()
    symbol = root.find(f"{SVG}symbol")
    if symbol is None:
        fail(f"{source.name}: нет <symbol>")
    view_box = symbol.get("viewBox") or root.get("viewBox") or "0 0 100 100"
    write_symbol(source, symbol, destination / f"{output_name}.xml", view_box)


def symbol_name(value: str) -> str:
    """Android resource name: только строчные латинские, цифры и _."""
    clean = re.sub(r"[^0-9a-zA-Z]+", "_", value).strip("_").lower()
    if not clean:
        fail(f"пустой symbol id: {value!r}")
    if clean[0].isdigit():
        clean = "icon_" + clean
    return "icon_" + clean


def convert_library(source: Path, destination: Path) -> list[Path]:
    root = ET.parse(source).getroot()
    symbols = root.findall(f"{SVG}symbol")
    if not symbols:
        fail(f"{source.name}: нет <symbol>")
    written: list[Path] = []
    for symbol in symbols:
        identifier = symbol.get("id")
        if not identifier:
            fail(f"{source.name}: symbol без id")
        view_box = symbol.get("viewBox") or root.get("viewBox") or "0 0 100 100"
        output = destination / f"{symbol_name(identifier)}.xml"
        write_symbol(source, symbol, output, view_box)
        written.append(output)
    return written

def main() -> int:
    if len(sys.argv) < 3:
        print("usage: svg_to_vector.py <svg-dir> <drawable-dir> [library.svg ...]",
              file=sys.stderr)
        return 2
    source = Path(sys.argv[1])
    destination = Path(sys.argv[2])
    destination.mkdir(parents=True, exist_ok=True)
    try:
        for stem, output in OUTPUTS.items():
            svg = source / f"{stem}.svg"
            if not svg.is_file():
                fail(f"нет исходника: {svg}")
            convert_file(svg, destination, output)
        for library in sys.argv[3:]:
            path = Path(library)
            if not path.is_file():
                fail(f"нет библиотеки: {path}")
            for written in convert_library(path, destination):
                print(f"svg_to_vector: {written.name}")
    except (ValueError, ET.ParseError) as error:
        print(f"svg_to_vector: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
