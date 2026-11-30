// ShootStandImpl.kt — стенд съёмки скриншотов для эмулятора Android TV
// Автор: SnowCat

package ru.vpro.android.livetv.demo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import ru.vpro.android.livetv.MainActivity
import ru.vpro.android.livetv.PhoneData
import ru.vpro.android.livetv.ShootStand
import ru.vpro.android.livetv.TvApi
import ru.vpro.android.livetv.beginChannelSwitch
import ru.vpro.android.livetv.followListSelection
import ru.vpro.android.livetv.hideMessage
import ru.vpro.android.livetv.isAudioChannel
import ru.vpro.android.livetv.refreshInfo
import ru.vpro.android.livetv.startBackgroundAfterPicture
import ru.vpro.android.livetv.tuneAt

/**
 * Стенд съёмки скриншотов.
 *
 * Эмулятор Android TV не имеет ни тюнера, ни TvProvider: главный экран
 * показывает оформленную причину, а список каналов и программа передач пусты.
 * Стенд подкладывает туда демонстрационные данные и подготовленный кадр
 * «как из фильма», чтобы снять магазинные кадры режимов эфира.
 *
 * Класс входит только в сборки `debug` и `universal` (см. sourceSets в
 * `app/build.gradle`), картинка — в `src/demo/assets`. В магазинную сборку не
 * попадает ни код стенда, ни его изображение: основной модуль знает о стенде
 * только интерфейс и развилки, закрытые флагом `isDebuggable`.
 *
 * Демонстрационные каналы и сетка берутся из того же источника, что и у
 * телефонной версии ([PhoneData]), поэтому ТВ- и телефонный наборы съёмки
 * показывают один и тот же состав каналов.
 */
internal class ShootStandImpl : ShootStand {

    // MARK: - Константы

    companion object {
        /**
         * Вход, которому стенд объявляет все свои каналы тюнерными. Хвост после
         * косой черты читается как номер тюнерного входа (HW0), поэтому
         * диагностика и журнал выглядят так же, как на настоящем ТВ.
         */
        private const val DEMO_INPUT_ID = "ru.vpro.android.livetv/.TunerInput/HW0"

        /** Подготовленные кадры в assets стенда.  */
        private const val FRAME_NIGHT = "shoot/film-night.jpg"
        private const val FRAME_DAY = "shoot/film-day.jpg"
    }

    // MARK: - Свойства

    /** Кадры «эфира»: чередуются по каналу, чтобы картинка не была одной на всех. */
    private var frameNight: Bitmap? = null
    private var frameDay: Bitmap? = null

    /** Слой картинки под интерфейсом: остаётся видимым, когда экран канала скрыт. */
    private var pictureLayer: ImageView? = null

    // MARK: - Публичные методы

    override fun start(activity: MainActivity): Boolean {
        val cache = activity.cache
        if (cache == null) {
            Log.w(MainActivity.TAG, "стенд съёмки: кэш ещё не создан")
            return false
        }
        if (!loadFrames(activity)) {
            return false
        }
        // Снимок на диск и очередь чтения провайдера запираются до конца работы
        // экрана: подставные данные не должны пережить запуск стенда.
        cache.standMode = true
        attachPictureLayer(activity)
        arm(activity)
        if (!injectChannels(activity)) {
            return false
        }
        val first = if (activity.tunerIndexes.isEmpty()) 0 else activity.tunerIndexes[0]
        if (!activity.tuneAt(first, true)) {
            Log.w(MainActivity.TAG, "стенд съёмки: первый канал не настроился")
            return false
        }
        // Панели, программа и «О программе» прогреваются тем же путём, что и
        // после настоящей картинки: без этого список и сетка не собраны.
        activity.startBackgroundAfterPicture()
        Log.i(
            MainActivity.TAG,
            "стенд съёмки: каналов " + activity.channels.size + ", кадр "
                    + (frameNight?.width ?: 0) + "×" + (frameNight?.height ?: 0)
        )
        return true
    }

    override fun injectChannels(activity: MainActivity): Boolean {
        val cache = activity.cache ?: return false
        val data = PhoneData.get(activity)
        val source = data.channels()
        if (source.isEmpty()) {
            Log.w(MainActivity.TAG, "стенд съёмки: демонстрационный список пуст")
            return false
        }
        val loaded = ArrayList<TvApi.Channel>(source.size)
        for (channel in source) {
            loaded.add(channel.copy(inputId = DEMO_INPUT_ID))
        }
        val indexes = ArrayList<Int>(loaded.size)
        for (i in loaded.indices) {
            indexes.add(i)
        }
        cache.setChannels(loaded, setOf(DEMO_INPUT_ID), indexes)
        for (channel in loaded) {
            cache.putEpg(channel.id, data.programs(channel.id))
        }
        return true
    }

    override fun hasVideo(activity: MainActivity, index: Int): Boolean {
        val channel = activity.channels.getOrNull(index) ?: return false
        return !activity.isAudioChannel(channel)
    }

    override fun tune(activity: MainActivity, index: Int): Boolean {
        val channel = activity.channels.getOrNull(index) ?: return false
        if (channel.inputId != DEMO_INPUT_ID) {
            // Канал не стендовый: пусть работает обычный путь тюнера.
            return false
        }
        // Сессию TvView пересоздают, и фильтр настройки теряется: ставим его заново.
        arm(activity)
        if (activity.currentIndex >= 0 && activity.currentIndex != index) {
            activity.prevIndex = activity.currentIndex
        }
        activity.currentIndex = index
        activity.lastTuneChannelId = channel.id
        activity.hideMessage()
        activity.listAdapter?.notifyDataSetChanged()
        activity.followListSelection()
        activity.refreshInfo()
        showFrame(activity, index, channel)
        // Экран канала пересобирается штатным путём: подписи, программа и
        // доступность говорят то же, что при настоящей настройке.
        activity.beginChannelSwitch(channel)
        return true
    }

    // MARK: - Приватные методы

    /**
     * Запрещает отправлять tune подставного входа: в эмуляторе сервиса входа
     * нет, и команда только падала бы на onConnectionFailed.
     */
    private fun arm(activity: MainActivity) {
        activity.live?.tuneVeto = { inputId -> inputId == DEMO_INPUT_ID }
    }

    /** Читает подготовленные кадры из assets стенда; false — картинок нет. */
    private fun loadFrames(activity: MainActivity): Boolean {
        frameNight = readBitmap(activity, FRAME_NIGHT)
        frameDay = readBitmap(activity, FRAME_DAY)
        if (frameNight == null && frameDay == null) {
            Log.w(MainActivity.TAG, "стенд съёмки: кадры не найдены в assets")
            return false
        }
        return true
    }

    private fun readBitmap(activity: MainActivity, path: String): Bitmap? = try {
        activity.assets.open(path).use { BitmapFactory.decodeStream(it) }
    } catch (t: Throwable) {
        Log.w(MainActivity.TAG, "стенд съёмки: кадр $path не прочитан: $t")
        null
    }

    /**
     * Кладёт картинку последним ребёнком коробки эфира — то есть поверх слоя
     * тюнера, а не под ним.
     *
     * Порядок здесь важнее цвета. `TvView` — не `SurfaceView`, а `ViewGroup`:
     * картинка эфира ложится в аппаратный слой его **внутреннего** `SurfaceView`,
     * и этот слой пробивает в окне дыру, стирая всё, что нарисовано до него.
     * Кадр, добавленный первым ребёнком, пропадал ровно в тот миг, когда экран
     * канала убирался по обычной выдержке: пока экран открыт, картинку несёт его
     * собственный фон (`demoBackdrop`), а после штатного скрытия от эфира
     * оставалась пустота. Панели и плашки живут соседями выше, поэтому поверх
     * картинки они по-прежнему рисуются.
     */
    private fun attachPictureLayer(activity: MainActivity) {
        val box = activity.liveBox ?: return
        if (pictureLayer != null) {
            return
        }
        val view = ImageView(activity)
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        box.addView(
            view, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        pictureLayer = view
    }

    /** Показывает кадр канала: в слое поверх тюнера и на экране состояния. */
    private fun showFrame(activity: MainActivity, index: Int, channel: TvApi.Channel) {
        val picture = if (activity.isAudioChannel(channel)) null else frameFor(index)
        // Слой поднимается на каждый показ: сессию `TvView` пересоздаёт сторож
        // зависания, а новый view входит в коробку нулевым ребёнком — порядок
        // нужно держать, а не надеяться, что никто не вставился выше.
        pictureLayer?.bringToFront()
        pictureLayer?.setImageBitmap(picture)
        activity.stageView?.demoBackdrop = picture
    }

    /** Кадры чередуются: разные каналы выглядят как разные передачи. */
    private fun frameFor(index: Int): Bitmap? {
        val first = frameNight ?: frameDay
        val second = frameDay ?: frameNight
        return if (index % 2 == 0) first else second
    }
}
