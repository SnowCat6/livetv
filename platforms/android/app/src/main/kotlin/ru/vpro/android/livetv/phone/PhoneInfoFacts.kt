// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Правила панели сведений о канале, которым не нужен Android-вид.
 *
 * Панель собирается из обычных видов, но два её решения — сколько места отдать
 * колонке подписей и какие чипы показывать — считаются здесь, без контекста,
 * ресурсов и разметки. Так их можно проверить юнит-тестом: оба дефекта,
 * которые они закрывают, видны только на живом экране, а стоят одной строки
 * арифметики.
 *
 * Зачем колонка по замеру: подписи «ОБНОВЛЕНО», «ДОРОЖКИ», «СЛУЖБА» стоят
 * мелким кеглем с разрядкой, и фиксированная колонка 42 dp, взятая у списков,
 * на крупном системном шрифте ломала их на две строки посередине слова.
 * Ширина берётся по самой широкой подписи текущего кегля, поэтому подпись
 * переносится только тогда, когда иначе она не влезает в потолок, и тогда —
 * по словам, а не по буквам.
 *
 * Автор: SnowCat.
 */
internal object PhoneInfoFacts {

    /** Минимальная ширина колонки подписи, dp: уже — подпись читается рвано. */
    const val MIN_LABEL_COLUMN_DP = 72

    /** Потолок колонки подписи, dp: выше значение остаётся без места. */
    const val MAX_LABEL_COLUMN_DP = 132

    /** Просвет между колонкой подписи и значением, dp. */
    const val LABEL_GAP_DP = 12

    /**
     * Ширина колонки подписей, px: по самой широкой подписи плюс просвет, но
     * в границах [minWidth]..[maxWidth]. Пустой набор подписей даёт минимум.
     */
    @JvmStatic
    fun labelColumnWidth(labelWidths: IntArray, minWidth: Int, maxWidth: Int, gap: Int): Int {
        var widest = 0
        for (width in labelWidths) {
            if (width > widest) widest = width
        }
        if (widest <= 0) return minWidth
        return (widest + gap).coerceIn(minWidth, maxWidth)
    }

    /**
     * Чипы шапки: вид службы и источник данных. Повтор снимается — на телефоне
     * служба «ТВ» и источник «ТВ» давали рядом два одинаковых чипа, и это
     * читалось опечаткой, а не двумя разными сведениями.
     */
    @JvmStatic
    fun chips(service: String, source: String): List<String> {
        val result = ArrayList<String>(2)
        if (service.isNotEmpty()) result.add(service)
        if (source.isNotEmpty() && !source.equals(service, ignoreCase = true)) {
            result.add(source)
        }
        return result
    }
}
