#!/usr/bin/env python3
"""Семейство пакетов LiveTV — общий источник для инструментов платформы.

Проект собирает четыре отдельных приложения из одного кода: три носят пакет с
окончанием семейства (`tv`, `mobile`, `debug`), а универсальная сборка держит
базовый `applicationId` без суффикса. Классы остаются в namespace
`ru.vpro.android.livetv`. Инструмент замеров (`measure_f21.py`)
берёт отсюда порядок обхода, имена программ и активность входа — чтобы не
разъезжались с `build.sh`, где тот же набор живёт в `LIVETV_PACKAGES`.

Автор: SnowCat.
"""

# Базовый идентификатор семейства. Его носит универсальная сборка; под этим же
# пакетом на устройствах и в магазине живут сборки до перехода на семейства.
BASE_PACKAGE = "ru.vpro.android.livetv"

TV_PACKAGE = BASE_PACKAGE + ".tv"
MOBILE_PACKAGE = BASE_PACKAGE + ".mobile"
UNIVERSE_PACKAGE = BASE_PACKAGE
DEBUG_PACKAGE = BASE_PACKAGE + ".debug"

# Порядок предпочтения: сначала рабочие сборки (отладочная, затем универсальная
# на базовом пакете), затем магазинные.
PACKAGE_FAMILY = (DEBUG_PACKAGE, UNIVERSE_PACKAGE, TV_PACKAGE, MOBILE_PACKAGE)

# Активность входа по пакету: в мобильной сборке MainActivity вырезана
# манифестом (src/phone/AndroidManifest.xml), поэтому у …mobile точка входа —
# PhoneActivity. У базового пакета (универсальная сборка) MainActivity есть.
ACTIVITY_BY_PACKAGE = {MOBILE_PACKAGE: "PhoneActivity"}
DEFAULT_ACTIVITY = "MainActivity"


def program_of_package(package):
    """Имя программы по пакету: …livetv.tv → livetv-tv, базовый пакет →
    livetv-universe."""
    suffix = package[len(BASE_PACKAGE):].lstrip(".")
    return "livetv-" + suffix if suffix else "livetv-universe"


def activity_of_package(package):
    """Активность входа пакета, если она не перебита явным аргументом."""
    return ACTIVITY_BY_PACKAGE.get(package, DEFAULT_ACTIVITY)


def component_of_package(package, activity=None):
    """Полное имя компонента: пакет семейства не совпадает с namespace классов,
    поэтому активность пишется целиком, а не сокращением `.MainActivity`."""
    return "%s/ru.vpro.android.livetv.%s" % (package, activity or activity_of_package(package))


def installed_packages(pm_list_output):
    """Пакеты семейства, установленные на устройстве, в порядке PACKAGE_FAMILY.

    Вход — вывод `adb shell pm list packages` (строки вида `package:<имя>`).
    Неизвестные пакеты с `.livetv` возвращаются после известных: чужая сборка не
    должна мешать разбору, но и не теряется.
    """
    installed = {line.split(":", 1)[-1].strip()
                 for line in pm_list_output.splitlines() if line.strip()}
    preferred = [p for p in PACKAGE_FAMILY if p in installed]
    other = sorted((p for p in installed if ".livetv" in p and p not in preferred),
                   reverse=True)
    return preferred + other
