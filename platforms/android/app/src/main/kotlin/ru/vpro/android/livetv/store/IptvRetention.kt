// Автор: SnowCat.
package ru.vpro.android.livetv

/**
 * Что публиковать после прохода синхронизации дополнения из IPTV.
 *
 * Открытый источник отвечает не всегда: сеть пропадает, сервер отдаёт пустой
 * список, часть каналов не приходит. Проход в таком случае возвращает пустые
 * карты — и прежняя публикация, если бы её заменили пустой, стёрла бы из
 * открытого диалога программы передач и сведения о канале на целый час, до
 * следующего повтора ([IptvSync.FAILURE_TTL_MS]). Снимок на диске при этом
 * цел, поэтому потеря была бы обидной: данные у приложения есть, а на экране
 * их нет.
 *
 * Правило одно и оно про приоритет уже показанного: **свежие данные заменяют
 * прежние только там, где они действительно пришли**. Отказ прохода не
 * доказывает ничего о каталоге — сопоставление могло не сработать из-за
 * пустого ответа, а не из-за смены названий каналов, поэтому пара «канал →
 * каталог» тоже остаётся прежней. Канал, которого в свежем сопоставлении нет,
 * прежних передач не получает: его могли убрать из списка тюнера.
 *
 * Логика чистая и живёт отдельно от [IptvSync], чтобы её можно было проверить
 * без сети и без телевизора.
 *
 * Автор: SnowCat.
 */
internal object IptvRetention {

    /**
     * Итог прохода.
     *
     * [pairs] и [programs] — то, что публикуется в кэш; [keptPrevious] —
     * сколько-то прежних данных оставлено (это видно в журнале);
     * [freshPrograms] — проход принёс хотя бы одну новую передачу, а значит,
     * его результат стоит записать в снимок на диске.
     */
    internal class Outcome(
        @JvmField val pairs: Map<Long, IptvChannel>,
        @JvmField val programs: Map<Long, List<TvApi.Program>>,
        @JvmField val keptPrevious: Boolean,
        @JvmField val freshPrograms: Boolean
    )

    /**
     * Сводит прежнюю публикацию с результатом прохода.
     *
     * @param previousPairs что сопоставлено сейчас (память или снимок с диска)
     * @param previousPrograms передачи, которые уже показаны зрителю
     * @param freshPairs сопоставление этого прохода (пусто — не сопоставилось)
     * @param freshPrograms передачи этого прохода (пусто — источник не ответил)
     * @param error причина отказа прохода; пустая строка — отказа не было
     */
    fun resolve(
        previousPairs: Map<Long, IptvChannel>,
        previousPrograms: Map<Long, List<TvApi.Program>>,
        freshPairs: Map<Long, IptvChannel>,
        freshPrograms: Map<Long, List<TvApi.Program>>,
        error: String
    ): Outcome {
        // Отказ и пустое сопоставление — не приговор каталогу: держим прежние
        // пары. Свежие пары при отказе берутся только тогда, когда прежних нет.
        val holdPairs = error.isNotEmpty() || freshPairs.isEmpty()
        val pairsFromPrevious = holdPairs && previousPairs.isNotEmpty()
        val pairs = if (pairsFromPrevious) previousPairs else freshPairs
        if (pairs.isEmpty()) {
            // Публиковать нечего: первый проход и тот не удался.
            return Outcome(emptyMap(), emptyMap(), false, false)
        }
        var keptPrevious = pairsFromPrevious
        val programs = LinkedHashMap<Long, List<TvApi.Program>>(pairs.size * 2)
        for (channelId in pairs.keys) {
            val fresh = freshPrograms[channelId]
            if (fresh != null && fresh.isNotEmpty()) {
                programs[channelId] = fresh
                continue
            }
            val previous = previousPrograms[channelId]
            if (previous != null && previous.isNotEmpty()) {
                programs[channelId] = previous
                keptPrevious = true
            }
        }
        return Outcome(pairs, programs, keptPrevious, freshPrograms.isNotEmpty())
    }
}
