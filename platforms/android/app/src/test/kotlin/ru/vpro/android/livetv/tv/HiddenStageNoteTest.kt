// Автор: SnowCat.
package ru.vpro.android.livetv.tv

import org.junit.Assert.assertEquals
import org.junit.Test
import ru.vpro.android.livetv.HiddenStageNote

/**
 * Подпись сигнала в состоянии связки на момент, когда экран канала скрыт.
 *
 * Регресс, ради которого правило и появилось: после короткого сбоя сигнала
 * экран гас, а подпись оставалась «Сигнал потерян · ждём восстановления» —
 * и телефон до следующей смены канала показывал её, хотя эфир уже шёл.
 * Второе требование к правилу — обратное: подпись не выдумывается, «Видеосигнал
 * получен» говорится только по готовому кадру.
 *
 * Автор: SnowCat.
 */
class HiddenStageNoteTest {

    @Test
    fun pictureReplacesStaleLostWordingAfterHide() {
        // Сбой был, сигнал вернулся, экран канала спрятался: телефону нужна
        // подпись про картинку, а не прежняя фраза про потерю.
        assertEquals(
            HiddenStageNote.VIDEO,
            HiddenStageNote.kind(
                problem = false, error = false, hasChannel = true,
                audio = false, videoReady = true
            )
        )
    }

    @Test
    fun audioChannelKeepsItsOwnWording() {
        assertEquals(
            HiddenStageNote.AUDIO,
            HiddenStageNote.kind(
                problem = false, error = false, hasChannel = true,
                audio = true, videoReady = false
            )
        )
    }

    @Test
    fun errorsAndProblemScreenAreNotRewritten() {
        // Сигнал в ошибке: экран не прячется, подпись уже правильная.
        assertEquals(
            HiddenStageNote.KEEP,
            HiddenStageNote.kind(
                problem = false, error = true, hasChannel = true,
                audio = false, videoReady = true
            )
        )
        // Экран проблемы говорит сам за себя.
        assertEquals(
            HiddenStageNote.KEEP,
            HiddenStageNote.kind(
                problem = true, error = false, hasChannel = true,
                audio = false, videoReady = true
            )
        )
    }

    @Test
    fun withoutChannelThereIsNothingToRewrite() {
        assertEquals(
            HiddenStageNote.KEEP,
            HiddenStageNote.kind(
                problem = false, error = false, hasChannel = false,
                audio = false, videoReady = true
            )
        )
    }

    @Test
    fun pictureIsNeverPromisedWithoutAReadyFrame() {
        // Картинки нет и ошибки ещё нет — прежняя подпись честнее обещания.
        assertEquals(
            HiddenStageNote.KEEP,
            HiddenStageNote.kind(
                problem = false, error = false, hasChannel = true,
                audio = false, videoReady = false
            )
        )
    }
}
