// Автор: SnowCat.
@file:Suppress("unused")

package ru.vpro.android.livetv

/**
 * Нормализация и сверка названий передач для избранного: регистр, пунктуация,
 * скобки, служебные слова и устойчивые ключи «основа передачи».
 *
 * Вынесено из MainActivity — это чистые функции без состояния активности и без
 * обращений к Android: поэтому они покрыты обычными unit-тестами
 * (`app/src/test/…/ProgramTitleMatcherTest.kt`), а не только живым прогоном.
 *
 * Автор: SnowCat.
 */
internal object ProgramTitleMatcher {

    // MARK: - Static Properties

    @JvmField
    val PROGRAM_STOP_WORDS = arrayOf(
        "и", "в", "во", "на", "с", "со", "по", "для", "от", "до", "из", "к",
        "о", "об", "а", "но", "или", "не", "что", "как", "это", "при", "у",
        "за", "без", "под", "над", "the", "of", "and", "to", "in", "on",
        "with", "a", "an"
    )

    /** Служебные пометки выпуска: не делают передачу другой. */
    @JvmField
    val PROGRAM_NOISE_WORDS = arrayOf(
        "прямая", "прямой", "прямое", "трансляция", "премьера", "новый",
        "новая", "новое", "выпуск", "повтор", "серия", "сезон", "часть",
        "фильм", "телепередача", "телепрограмма", "программа", "передача",
        "субтитры", "субтитрами", "стерео", "эфир", "сегодня", "завтра",
        "вчера"
    )

    // MARK: - Public Interface

    /** Название без регистра, пунктуации, скобок и служебных пометок. */
    @JvmStatic
    fun normalizeProgramTitle(title: String?): String {
        if (title.isNullOrEmpty()) return ""
        var text = title.lowercase(java.util.Locale.US).replace('ё', 'е')
        text = text.replace(Regex("\\([^)]*\\)"), " ")
        text = text.replace(Regex("\\[[^\\]]*\\]"), " ")
        text = text.replace(Regex("[^a-zа-я0-9]+"), " ")
        return text.trim()
    }

    /** Значимые слова названия: основа для поиска вариаций передачи. */
    @JvmStatic
    fun programTokens(title: String?): List<String> =
        programTokensNormalized(normalizeProgramTitle(title))

    /** Значимые слова уже нормализованного названия. */
    @JvmStatic
    fun programTokensNormalized(normalized: String?): List<String> {
        val out = mutableListOf<String>()
        if (normalized.isNullOrEmpty()) return out
        val parts = normalized.split(Regex("\\s+"))
        for (part in parts) {
            if (part.length < 3 || part.matches(Regex("\\d+"))
                || isListed(part, PROGRAM_STOP_WORDS)
                || isListed(part, PROGRAM_NOISE_WORDS)
            ) continue
            if (part !in out) out.add(part)
        }
        return out
    }

    @JvmStatic
    fun isListed(word: String, list: Array<String>): Boolean {
        for (item in list) {
            if (item == word) return true
        }
        return false
    }

    /** Стабильный ключ из первых значимых слов. */
    @JvmStatic
    fun programSignature(title: String?): String {
        val tokens = programTokens(title)
        if (tokens.isEmpty()) return normalizeProgramTitle(title)
        val sb = StringBuilder()
        val count = minOf(3, tokens.size)
        for (i in 0 until count) {
            if (i > 0) sb.append(' ')
            sb.append(tokens[i])
        }
        return sb.toString()
    }

    /** Совпадение передачи с избранной: основа или большая часть значимых слов. */
    @JvmStatic
    fun programTitleMatches(title: String?, favourite: FavouriteTitle): Boolean {
        val normalized = normalizeProgramTitle(title)
        return programTitleMatchesNormalized(
            normalized, programTokensNormalized(normalized),
            favourite.normalized, favourite.tokens
        )
    }

    /** Сверка уже подготовленных названий. */
    @JvmStatic
    fun programTitleMatchesNormalized(
        normalizedTitle: String,
        current: List<String>,
        normalizedFavourite: String,
        favourite: List<String>
    ): Boolean {
        if (normalizedTitle.isNotEmpty() && normalizedFavourite.isNotEmpty()
            && (normalizedFavourite.startsWith(normalizedTitle + " ")
                    || normalizedTitle.startsWith(normalizedFavourite + " "))
        ) {
            return true
        }
        if (current.isEmpty() || favourite.isEmpty()) {
            return normalizedTitle.isNotEmpty() && normalizedTitle == normalizedFavourite
        }
        if (favourite.size == 1) {
            return favourite[0] in current
        }
        var common = 0
        for (token in favourite) {
            if (token in current) common++
        }
        if (common < 2) return false
        val union = (current.size + favourite.size - common).toDouble()
        val jaccard = if (union <= 0) 0.0 else common / union
        val cover = common / favourite.size.toDouble()
        return jaccard >= 0.55 || cover >= 0.8
    }

    /** Есть ли среди подготовленных избранных совпадение с названием. */
    @JvmStatic
    fun matchesFavourite(title: String?, favourites: List<FavouriteTitle>?): Boolean {
        if (favourites.isNullOrEmpty() || title.isNullOrEmpty()) return false
        val normalized = normalizeProgramTitle(title)
        val tokens = programTokensNormalized(normalized)
        for (favourite in favourites) {
            if (programTitleMatchesNormalized(normalized, tokens,
                    favourite.normalized, favourite.tokens)
            ) return true
        }
        return false
    }
}
