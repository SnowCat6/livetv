# LiveTV · модуль Android

> Автор: SnowCat

Один Gradle-модуль `:app` носит и телевизионное, и телефонное приложение: код
общий, экран выбирается сборкой. Весь код — Kotlin, `.java` и нативных `.so` в
дереве нет.

## Где что лежит

```
app/
  build.gradle               варианты сборки, пакеты, имена артефактов, R8
  src/main/kotlin/…/livetv/
    MainActivity.kt, MainActivity*.kt   экран телевизора: эфир, программа, настройки
    PhoneActivity.kt                    экран телефона: эфир-копия, каналы, пульт
    core/ media/                        объявления, звук, озвучка
    tv/                                 тюнер (TvView, TIF), настройка, зависание, ритм команды
    link/                               связка ТВ ↔ телефон: сервер, клиент, WebSocket, сопряжение
    phone/                              панели и адаптеры телефона
    store/                              настройки, избранное, напоминания, кэш, IPTV-дополнение
    ui/                                 панели, список, сетка программы, темы
    game/ gl/ sim/ scene/               игра «О программе» и её слой GLES
    app/                                вход в приложение, снимок состояния
  src/main/res/                        ресурсы, значки, векторы, словари строк
    values/strings.xml, values-ru/strings.xml
  src/main/assets/iptv/                открытый каталог iptv-org (CC0, см. NOTICE)
  src/{phone,demo,spike,universal,debug}/  исходники одного варианта сборки
  src/test/kotlin/…/livetv/            юнит-проверки чистой логики (257)
  src/*/AndroidManifest.xml            разрешения и экраны варианта
gradle/wrapper/                        Gradle 8.3 (jar под git)
tools/*.py                             конвертер SVG, проверка переводов, замер кадра
assets/svg/                            векторы, из которых на сборке делаются Android-векторы
```

## Варианты сборки

| Вариант | Пакет | Артефакт | Чем отличается |
|---|---|---|---|
| `release` | `ru.vpro.android.livetv.tv` | `livetv-tv.apk`, `livetv-tv.aab` | телевизор: Leanback-запуск, без шторки телефона |
| `phone` | `ru.vpro.android.livetv.mobile` | `livetv-mobile.apk` | телефон: `PhoneActivity`, права уведомлений и камеры |
| `universal` | `ru.vpro.android.livetv` | `livetv-universe.apk` | один APK на оба экрана, стенд съёмки |
| `debug` | `ru.vpro.android.livetv.debug` | `livetv-debug.apk` | без R8, стенд съёмки и отладочные экраны |

## Сборка

Из корня клона — только `./build.sh` (`build`, `test`, `release`, `mobile`,
`universal`, `install`, `check-localization`, `clean`). Он же доводит окружение
до нужного состояния: JDK 17 и Android SDK ставятся в `.tools/` внутри клона,
с спросом (см. [README](../README.md) в корне и `tools/bootstrap.py`).

Промежуточные файлы пишутся в системный temp (`$TMPDIR/livetv`), а не в дерево:
проект лежит на медленном внешнем диске, и `build.gradle` переносит
`layout.buildDirectory` оттуда же, откуда его задаёт `build.sh` (переменная
`LIVETV_BUILD_ROOT`). Поэтому `git status` после сборки остаётся чистым, а
`./build.sh clean` убирает temp.

## Зависимости от инструментов

`app/build.gradle` объявляет задачу `syncGameVectors`, которая перед каждой
задачей ресурсов гоняет `python3 tools/svg_to_vector.py`: сгенерированные
`game_*.xml` и `icon_stage_*.xml` сознательно не лежат в git. Отсюда —
требование `python3 ≥ 3.8` (нижняя граница проверяется
`python3 tools/py_compat.py --max 3.8`) и отсутствие сторонних библиотек вроде
PIL на пути сборки.

## Что где искать по смыслу

- правила настройки тюнера и её ритма — `tv/TuneSurface.kt`, `tv/TuneCadence.kt`,
  `tv/TuneStall.kt`;
- правило номера канала (ведущие нули) — `tv/ChannelNumber.kt`;
- связка, сопряжение и его перезапуск — `link/LinkDevices.kt`, `link/LinkDiscovery.kt`,
  `link/TvLinkServer.kt`, `link/TvLinkClient.kt`, `link/LinkStatus.kt`;
- IPTV-дополнение и правило «дополняет, не замещает» — `tv/IptvMerge.kt`,
  `store/IptvRetention.kt`, `store/IptvSource.kt`, `store/IptvSync.kt`;
- напоминания и «один показ — одно объявление» — `store/ReminderStore.kt`,
  `store/ReminderOnce.kt`, `phone/PhoneReminders.kt`;
- экраны телефона и его состояния — `phone/Phone*.kt`, `ui/*Panel.kt`.

Тексты интерфейса живут в `res/values/strings.xml` и `res/values-ru/strings.xml`;
в коде строка берётся константой, а не литералом. Полноту словарей проверяет
`./build.sh check-localization`.
