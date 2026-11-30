// Автор: SnowCat.
package ru.vpro.android.livetv.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.vpro.android.livetv.ReminderOnce
import ru.vpro.android.livetv.ReminderStore

/**
 * Правило «один показ — одно объявление».
 *
 * Начало избранной передачи человек должен увидеть или услышать ровно один раз.
 * Проверяется то, из-за чего правило раньше сбивалось: показ уже объявлен, передача
 * идёт ещё два часа, сетка вещания успела поправить её начало, приложение
 * перезапустилось, звезда снялась и вернулась. Ни одно из этого не превращает один
 * показ во второе уведомление — и ни одно не отнимает объявление у показа, о котором
 * человек ещё не узнал.
 *
 * Автор: SnowCat.
 */
class ReminderOnceTest {

    // MARK: - Помощники

    private val channel = 7L
    private val minute = 60_000L

    /** Условное «сейчас» и условное начало передачи, чтобы не зависеть от часов. */
    private val now = 1_000_000_000L
    private val start = now
    private val end = now + 120L * minute

    private fun registry(): MutableSet<String> = LinkedHashSet()

    // MARK: - Один показ — одно объявление

    @Test
    fun freshShowingIsNotAnnouncedYet() {
        assertFalse(ReminderOnce.shown(registry(), channel, "фильм сегодня", start))
    }

    @Test
    fun announcedShowingIsNeverAnnouncedAgain() {
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        assertTrue(ReminderOnce.shown(registry, channel, "фильм сегодня", start))
        // Будильник по объявленному показу не вставала бы ни при каком запасе
        // времени: правило одно для плашки телевизора и уведомления телефона.
        assertFalse(
            ReminderOnce.shouldArm(registry, channel, "фильм сегодня", start, 0, start - 60L * minute)
        )
    }

    @Test
    fun correctedStartIsTheSameShowing() {
        // Провайдер сдвигает начало идущего фильма на десять минут: это тот же
        // показ, и второй раз будить телефон незачем.
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        assertTrue(ReminderOnce.shown(registry, channel, "фильм сегодня", start + 10L * minute))
    }

    @Test
    fun startShiftedBeyondHalfAnHourIsAnotherShowing() {
        // Запас на поправку сетки — получасовой шаг: показ, начавшийся на сорок
        // минут раньше уже объявленного, это другая строка сетки, а не правка.
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        assertFalse(ReminderOnce.shown(registry, channel, "фильм сегодня", start - 40L * minute))
    }

    @Test
    fun backToBackAiringIsAnotherShowing() {
        // Серия за серией: следующая начинается ровно в конце прежней — и это
        // отдельный показ, его объявить надо.
        val registry = registry()
        ReminderOnce.mark(registry, channel, "новости сегодня", start, start + 30L * minute)
        assertFalse(
            ReminderOnce.shown(registry, channel, "новости сегодня", start + 30L * minute)
        )
    }

    @Test
    fun otherChannelOrProgramIsNotTheSameShowing() {
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        assertFalse(ReminderOnce.shown(registry, 8L, "фильм сегодня", start))
        assertFalse(ReminderOnce.shown(registry, channel, "сериал сегодня", start))
    }

    // MARK: - Слияние, забвение и чистка

    @Test
    fun correctionMergesIntoOneWindow() {
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        ReminderOnce.mark(registry, channel, "фильм сегодня", start + 15L * minute, end + 15L * minute)
        assertEquals(1, registry.size)
        val entry = registry.first().split('|')
        assertEquals(start.toString(), entry[2])
        assertEquals((end + 15L * minute).toString(), entry[3])
    }

    /**
     * Показы одной передачи забываются, чужие остаются отмеченными: так снятая и
     * снова поставленная звезда объявляет идущий показ заново, а всё остальное
     * молчит, как молчало.
     */
    @Test
    fun forgettingTouchesOnlyOneProgram() {
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        ReminderOnce.mark(registry, channel, "новости сегодня", start, start + 30L * minute)
        assertEquals(1, ReminderOnce.forgetSignature(registry, "фильм сегодня"))
        assertEquals(1, registry.size)
        assertFalse(ReminderOnce.shown(registry, channel, "фильм сегодня", start))
        assertTrue(ReminderOnce.shown(registry, channel, "новости сегодня", start))
    }

    @Test
    fun pruningDropsOnlyDayOldShowings() {
        val registry = registry()
        ReminderOnce.mark(registry, channel, "фильм сегодня", start, end)
        val longAgo = start - 3L * 24L * 60L * minute
        ReminderOnce.mark(registry, channel, "старый фильм", longAgo, longAgo + 60L * minute)
        assertEquals(1, ReminderOnce.prune(registry, start + 10L * minute))
        assertEquals(1, registry.size)
        assertTrue(ReminderOnce.shown(registry, channel, "фильм сегодня", start))
    }

    // MARK: - Будильник телефона

    @Test
    fun alarmIsSetForTheStartItself() {
        val delay = ReminderOnce.armDelayMs(start + 2L * 60L * minute, 0, start)
        assertEquals(2L * 60L * minute, delay)
        assertEquals(start + 2L * 60L * minute, ReminderOnce.triggerMs(delay, start))
    }

    @Test
    fun alarmNeverStandsInThePast() {
        // До начала оставалась меньше секунды: система момент в прошлом не
        // принимает, и пробуждение встаёт на ближайшую секунду.
        assertEquals(1000L, ReminderOnce.armDelayMs(start + 500L, 0, start))
    }

    @Test
    fun lostMomentIsNotArmed() {
        // Передача идёт пятнадцатую минуту: объявление о её начале уже ничего не
        // меняет, а прежний будильник вставал «через секунду» и шумел повторно.
        assertEquals(-1L, ReminderOnce.armDelayMs(start - 15L * minute, 0, start))
        assertEquals(-1L, ReminderOnce.armDelayMs(start - ReminderOnce.LATE_GRACE_MS, 0, start))
    }

    @Test
    fun slightlyLateAlarmStillWakes() {
        // Будильник потерялся при перезагрузке, а человек вернулся через две
        // минуты: показ ещё не объявлен, и запоздалое уведомление полезно.
        assertEquals(1000L, ReminderOnce.armDelayMs(start - 2L * minute, 0, start))
        assertTrue(
            ReminderOnce.shouldArm(registry(), channel, "фильм сегодня", start - 2L * minute, 0, start)
        )
    }

    @Test
    fun upcomingShowingIsArmedExactlyOnce() {
        val registry = registry()
        val upcoming = start + 60L * minute
        assertTrue(ReminderOnce.shouldArm(registry, channel, "фильм сегодня", upcoming, 0, start))
        ReminderOnce.mark(registry, channel, "фильм сегодня", upcoming, upcoming + 60L * minute)
        assertFalse(ReminderOnce.shouldArm(registry, channel, "фильм сегодня", upcoming, 0, start))
    }

    // MARK: - Живое напоминание

    @Test
    fun reminderLivesUntilTheProgramEnds() {
        val wallNow = System.currentTimeMillis()
        val reminder = ReminderStore.Reminder()
        reminder.startMs = wallNow - 40L * minute
        reminder.endMs = wallNow + 20L * minute
        reminder.firedAt = 0L
        assertTrue(reminder.isPending())
        // Передача кончилась — напоминание больше не живое: будильник по нему не
        // вставал бы «сразу» после любого перезапуска.
        reminder.endMs = wallNow - 1000L
        assertFalse(reminder.isPending())
        reminder.endMs = wallNow + 20L * minute
        reminder.firedAt = wallNow
        assertFalse("объявленный показ не оживает", reminder.isPending())
    }

    @Test
    fun keyCarriesChannelProgramAndStart() {
        assertEquals("$channel|фильм сегодня|$start", ReminderOnce.key(channel, "фильм сегодня", start))
        assertEquals(
            "$channel|фильм сегодня|$start|$end",
            ReminderOnce.entry(channel, "фильм сегодня", start, end)
        )
        assertEquals("фильм сегодня", ReminderOnce.signatureOf(ReminderOnce.entry(channel, "фильм сегодня", start, end)))
    }
}
