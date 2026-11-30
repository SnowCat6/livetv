// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Правило «один показ — одно объявление».
 *
 * Начало избранной передачи человек должен увидеть или услышать ровно один раз.
 * Событие живёт в двух местах по-разному: телевизор следит за эфиром живым экраном
 * и показывает плашку, телефон будит себя точным будильником. У обоих один и тот же
 * вопрос — «этот показ уже объявляли?» — и раньше он решался двумя разными
 * хранителями: на телевизоре множество в памяти процесса, на телефоне штамп
 * `firedAt` в записи плана. Оба теряли ответ при перезапуске, а телефон к тому же
 * стирал собственный штамп при каждой пересборке плана.
 *
 * Здесь правило живёт одно, в виде реестра показов: запись — канал, основа названия,
 * начало и конец показа. Реестр переживает перезапуск процесса, поэтому плашка и
 * уведомление не возвращаются для показа, о котором человек уже узнал, сколько раз
 * приложение ни открывалось.
 *
 * Показ считается тем же самым, если провайдер сдвинул его начало не дальше
 * [START_CORRECTION_MS] и новое начало не вышло за конец прежнего показа. Так
 * поправка сетки вещания не превращает идущий фильм во второй сигнал, а передача,
 * показанная дважды подряд (серия, повтор), остаётся двумя разными показами.
 *
 * Автор: SnowCat.
 */
internal object ReminderOnce {

    // MARK: - Константы

    /**
     * Насколько провайдер может сдвинуть начало передачи, не сделав её другим
     * показом: сетка вещания правится получасовыми и десятиминутными шагами.
     */
    const val START_CORRECTION_MS: Long = 30L * 60L * 1000L

    /**
     * Как долго показ хранится после своего конца: за сутки правка сетки уже не
     * найдёт объявленный показ, а реестр не будет расти бесконечно.
     */
    const val KEEP_AFTER_END_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * Сколько времени после начала передачи объявление ещё имеет смысл. Будильник
     * телефона теряется при перезагрузке или при отозванном праве точных
     * пробуждений; поздно приехавшее объявление полезно, а через пять минут
     * человек уже видит передачу на экране.
     */
    const val LATE_GRACE_MS: Long = 5L * 60L * 1000L

    /** Минимальная задержка будильника: система не принимает момент в прошлом. */
    const val MIN_DELAY_MS: Long = 1000L

    // MARK: - Ключ и запись реестра

    /** Идентичность показа: канал, основа названия и начало. */
    @JvmStatic
    fun key(channelId: Long, signature: String, startMs: Long): String =
        "$channelId|$signature|$startMs"

    /** Запись реестра: показ, объявленный один раз, вместе со своим концом. */
    @JvmStatic
    fun entry(channelId: Long, signature: String, startMs: Long, endMs: Long): String =
        key(channelId, signature, startMs) + "|" + endMs

    /** Основа названия из записи реестра: по ней забывают показы одной передачи. */
    @JvmStatic
    fun signatureOf(raw: String): String? {
        val parts = raw.split('|')
        return if (parts.size >= 3) parts[1] else null
    }

    // MARK: - Решение об объявлении

    /**
     * Объявлен ли уже этот показ. Тем же показом считается начало, попавшее в уже
     * объявленный промежуток с запасом на поправку сетки слева.
     */
    @JvmStatic
    fun shown(
        registry: Collection<String>,
        channelId: Long,
        signature: String,
        startMs: Long
    ): Boolean {
        for (raw in registry) {
            val parts = raw.split('|')
            if (parts.size < 4) continue
            if (parts[0].toLongOrNull() != channelId) continue
            if (parts[1] != signature) continue
            val from = parts[2].toLongOrNull() ?: continue
            val to = parts[3].toLongOrNull() ?: continue
            if (startMs >= from - START_CORRECTION_MS && startMs < to) return true
        }
        return false
    }

    /**
     * Добавляет показ в реестр, сливая его с прежними записями того же показа:
     * поправка сетки расширяет промежуток, а не заводит второй знак на ту же
     * передачу. Показ, начавшийся ровно в конце прежнего, остаётся отдельным —
     * так серия и повтор не теряются.
     */
    @JvmStatic
    fun mark(
        registry: MutableSet<String>,
        channelId: Long,
        signature: String,
        startMs: Long,
        endMs: Long
    ) {
        var from = startMs
        var to = endMs
        val overlapping = mutableListOf<String>()
        for (raw in registry) {
            val parts = raw.split('|')
            if (parts.size < 4) continue
            if (parts[0].toLongOrNull() != channelId) continue
            if (parts[1] != signature) continue
            val oldFrom = parts[2].toLongOrNull() ?: continue
            val oldTo = parts[3].toLongOrNull() ?: continue
            // Пересекающиеся промежутки одной передачи — это тот же показ.
            if (startMs < oldTo && oldFrom < endMs) {
                overlapping.add(raw)
                from = minOf(from, oldFrom)
                to = maxOf(to, oldTo)
            }
        }
        registry.removeAll(overlapping.toSet())
        registry.add(entry(channelId, signature, from, to))
    }

    /**
     * Забывает показы одной передачи: снятая и снова поставленная звезда, а также
     * включённая группа должны объявить идущий показ заново, чужие же показы
     * остаются отмеченными.
     */
    @JvmStatic
    fun forgetSignature(registry: MutableSet<String>, signature: String?): Int {
        if (signature.isNullOrEmpty()) return 0
        val before = registry.size
        val doomed = registry.filter { signatureOf(it) == signature }
        registry.removeAll(doomed.toSet())
        return before - registry.size
    }

    /**
     * Убирает показы, закончившиеся больше суток назад: реестр читается с диска,
     * поэтому без чистки он рос бы всю жизнь приложения.
     */
    @JvmStatic
    fun prune(registry: MutableSet<String>, nowMs: Long): Int {
        val before = registry.size
        val doomed = registry.filter { raw ->
            val parts = raw.split('|')
            if (parts.size < 4) return@filter true
            val end = parts[3].toLongOrNull() ?: return@filter true
            end + KEEP_AFTER_END_MS <= nowMs
        }
        registry.removeAll(doomed.toSet())
        return before - registry.size
    }

    // MARK: - Будильник

    /**
     * Через сколько миллисекунд будить телефон по этому показу, или −1, если момент
     * упущен и объявление уже ничего не меняет.
     *
     * Просрочка считается от момента срабатывания — начала передачи плюс опережение.
     * У мобильных записей опережение нулевое: телефон объявляет старт, а не готовится
     * к нему.
     */
    @JvmStatic
    fun armDelayMs(startMs: Long, leadMinutes: Int, nowMs: Long): Long {
        val trigger = startMs - leadMinutes * 60_000L
        if (nowMs >= trigger + LATE_GRACE_MS) return -1L
        return maxOf(MIN_DELAY_MS, trigger - nowMs)
    }

    /** Нужен ли будильник: показ ещё не объявлялся, и его момент не упущен. */
    @JvmStatic
    fun shouldArm(
        registry: Collection<String>,
        channelId: Long,
        signature: String,
        startMs: Long,
        leadMinutes: Int,
        nowMs: Long
    ): Boolean = !shown(registry, channelId, signature, startMs) &&
        armDelayMs(startMs, leadMinutes, nowMs) >= 0L

    /** Момент пробуждения: система не принимает время в прошлом. */
    @JvmStatic
    fun triggerMs(delayMs: Long, nowMs: Long): Long = nowMs + maxOf(MIN_DELAY_MS, delayMs)
}
