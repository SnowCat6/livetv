// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.text.TextUtils
import ru.vpro.android.livetv.ProgramTitleMatcher.matchesFavourite
import ru.vpro.android.livetv.ProgramTitleMatcher.normalizeProgramTitle
import ru.vpro.android.livetv.ProgramTitleMatcher.programSignature

/**
 * Единственный владелец избранного.
 *
 * Правило одной строкой: канал или передача избраны, если у них есть личная
 * отметка ИЛИ они входят хотя бы в одну активную группу. Группа, снятая с
 * активности, состав не теряет — её участники просто перестают быть избранными
 * во всём интерфейсе, пока не получат личную отметку.
 *
 * Всё, что раньше считало избранность на месте (три индекса названий, два кэша,
 * ★ и ★★, отдельные проверки «через группу»), собирается здесь. У интерфейса
 * один вопрос — «избрано ли это» — и один значок ответа: ★.
 *
 * Личные отметки хранятся в версионированном наборе `favourites_store` с
 * номером схемы. Старые ключи `favorites` и `favourite_programs` читаются при
 * первом запуске новой версии и продолжают обновляться вместе с новым набором:
 * обновление приложения не теряет отметки, а откат на прежнюю версию видит тот
 * же состав. Состав и активность групп — в JSON у [FavouriteGroups].
 *
 * Автор: SnowCat.
 */
internal class Favourites private constructor(context: Context) {

    // MARK: - Вложенные типы

    /** Слушатель изменений избранного: вызывается на главном потоке. */
    interface Listener {
        fun onFavouritesChanged()
    }

    // MARK: - Свойства

    private val app: Context = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences(
        SettingsStore.PREFS, Context.MODE_PRIVATE
    )
    private val groups: FavouriteGroups = FavouriteGroups.get(app)

    /** Подписчики изменений — экраны, показывающие звёзды избранного. */
    private val listeners = ArrayList<Listener>()

    /** Личные звёзды каналов: id канала. */
    private val personalChannels = LinkedHashSet<String>()

    /** Личные звёзды передач: сигнатура → исходное название. */
    private val personalPrograms = LinkedHashMap<String, String>()

    /** Названия избранных передач, готовые к сравнению: личные плюс активные группы. */
    private val titleIndex = ArrayList<FavouriteTitle>()

    /** Совпадение названия с избранными передачами: названий в эфире больше, чем отметок. */
    private val matchCache = HashMap<String, Boolean>()

    private var indexDirty = true

    // MARK: - Инициализация

    init {
        readPersonalMarks()
    }

    // MARK: - Подписчики

    /** Добавляет слушателя изменений избранного. Повторная подписка игнорируется. */
    fun addListener(listener: Listener?) {
        if (listener == null || listeners.contains(listener)) {
            return
        }
        listeners.add(listener)
    }

    /** Убирает слушателя изменений избранного. */
    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** Уведомляет всех подписчиков об изменении избранного. */
    private fun notifyListeners() {
        for (listener in listeners) {
            listener.onFavouritesChanged()
        }
    }

    // MARK: - Публичный интерфейс

    /** Избран ли канал: личная отметка или участие в активной группе. */
    fun isChannelFavourite(channelId: String?): Boolean {
        if (channelId == null) {
            return false
        }
        if (personalChannels.contains(channelId)) {
            return true
        }
        return isChannelInActiveGroup(channelId)
    }

    /** Избрана ли передача по названию: личные названия и названия активных групп. */
    fun isProgramFavourite(title: String?): Boolean {
        if (TextUtils.isEmpty(title)) {
            return false
        }
        val value = title!!
        val cached = matchCache.get(value)
        if (cached != null) {
            return cached
        }
        val match = matchesFavourite(value, favouriteProgramTitles())
        if (matchCache.size >= MATCH_CACHE_MAX) {
            matchCache.clear()
        }
        matchCache.put(value, match)
        return match
    }

    /** Личная звезда канала — без групп: для чипа ★/☆ на экране канала. */
    fun isPersonalChannel(channelId: String?): Boolean {
        return channelId != null && personalChannels.contains(channelId)
    }

    /** Личная звезда передачи — без групп. */
    fun isPersonalProgram(title: String?): Boolean {
        if (TextUtils.isEmpty(title)) {
            return false
        }
        val value = title!!
        for (stored in personalPrograms.values) {
            if (normalizeProgramTitle(stored) == normalizeProgramTitle(value)) {
                return true
            }
        }
        return matchesFavourite(value, personalTitleIndex())
    }

    /** Есть ли за чем следить: избранные передачи (личные или из активных групп). */
    fun hasProgramsWatch(): Boolean = favouriteProgramTitles().isNotEmpty()

    /**
     * Значок избранного. Один на всё приложение: «личная» и «групповая» избранность
     * ничем не различаются, поэтому двойной звезды в интерфейсе больше нет.
     */
    fun mark(favourite: Boolean): String = if (favourite) STAR else ""

    fun channelMark(channelId: String?): String = mark(isChannelFavourite(channelId))

    fun programMark(title: String?): String = mark(isProgramFavourite(title))

    /** Все избранные названия передач, готовые к сравнению. */
    fun favouriteProgramTitles(): List<FavouriteTitle> {
        if (!indexDirty) {
            return titleIndex
        }
        titleIndex.clear()
        val seen = HashSet<String>()
        for (stored in personalPrograms.values) {
            if (seen.add(normalizeProgramTitle(stored))) {
                titleIndex.add(FavouriteTitle(stored))
            }
        }
        // Участники активных групп попадают в тот же список: отдельного «группового»
        // знака и отдельного слежения за группами больше нет.
        for (title in activeGroupProgramTitles()) {
            if (seen.add(normalizeProgramTitle(title))) {
                titleIndex.add(FavouriteTitle(title))
            }
        }
        matchCache.clear()
        indexDirty = false
        return titleIndex
    }

    /** Сколько всего отметок: личные каналы и личные передачи. */
    fun totalCount(): Int = personalChannels.size + personalPrograms.size

    fun personalChannelIds(): Set<String> = LinkedHashSet(personalChannels)

    /**
     * Все избранные каналы: личные отметки плюс каналы активных групп.
     * Нужен тем, кто получает список целиком — связке с телефоном и переносу.
     */
    fun favouriteChannelIds(): Set<String> {
        val ids = LinkedHashSet(personalChannels)
        for (group in groups.groups()) {
            if (!group.active) {
                continue
            }
            ids.addAll(groups.groupChannelIds(group.id))
        }
        return ids
    }

    fun personalProgramsSnapshot(): Map<String, String> = LinkedHashMap(personalPrograms)

    // MARK: - Личные отметки

    /** Переключает личную звезду канала; возвращает true, если поставлена. */
    fun togglePersonalChannel(channelId: String?): Boolean {
        if (channelId == null) {
            return false
        }
        val added = if (personalChannels.contains(channelId)) {
            personalChannels.remove(channelId)
            false
        } else {
            personalChannels.add(channelId)
            true
        }
        persistPersonal()
        return added
    }

    /**
     * Переключает личную звезду передачи. Ключ — сигнатура названия, поэтому
     * снятие звезды с одной строки не снимает её с другой передачи того же
     * названия в ином дне.
     */
    fun togglePersonalProgram(signature: String?, title: String?): Boolean {
        if (TextUtils.isEmpty(title)) {
            return false
        }
        val value = title!!
        var key = if (TextUtils.isEmpty(signature)) "" else signature!!
        if (key.isEmpty()) {
            key = programSignature(value)
        }
        if (key.isEmpty()) {
            key = normalizeProgramTitle(value)
        }
        if (key.isEmpty()) {
            return false
        }
        val added: Boolean
        if (personalPrograms.containsKey(key)) {
            personalPrograms.remove(key)
            added = false
        } else {
            personalPrograms.put(key, value)
            added = true
        }
        persistPersonal()
        return added
    }

    /** Тот же переключатель по названию: сигнатура считается из него. */
    fun togglePersonalProgramByTitle(title: String?): Boolean {
        if (TextUtils.isEmpty(title)) {
            return false
        }
        val value = title!!.trim()
        return togglePersonalProgram(programSignature(value), value)
    }

    /** Личная звезда по сигнатуре (снимает отметку строки из панели или списка). */
    fun removePersonalProgram(signature: String?): Boolean {
        if (signature == null || !personalPrograms.containsKey(signature)) {
            return false
        }
        personalPrograms.remove(signature)
        persistPersonal()
        return true
    }

    // MARK: - Группы

    fun groups(): FavouriteGroups = groups

    /** Активна ли группа: её участники считаются избранными. */
    fun isGroupActive(groupId: String?): Boolean = groups.isActiveGroup(groupId)

    /** Включает или выключает группу; возвращает true, если она стала активной. */
    fun toggleGroupActive(groupId: String?): Boolean {
        val on = groups.toggleActive(groupId)
        invalidate()
        return on
    }

    /** Состав группы — порядок добавления: он и есть порядок в списке диалога. */
    fun groupChannelIds(groupId: String): List<String> = groups.groupChannelIds(groupId)

    fun groupProgramSignatures(groupId: String): List<String> =
        groups.groupProgramSignatures(groupId)

    fun isChannelInGroup(channelId: String?, groupId: String?): Boolean =
        groups.isChannelInGroup(channelId, groupId)

    fun isProgramInGroup(signature: String?, groupId: String?): Boolean =
        groups.isProgramInGroup(signature, groupId)

    /** Название передачи по её сигнатуре: состав группы пережил выход в эфир. */
    fun programTitle(signature: String?): String = groups.programTitle(signature)

    /** Добавляет или убирает канал из группы; возвращает новое состояние. */
    fun setChannelInGroup(channelId: String?, groupId: String?, on: Boolean): Boolean {
        groups.toggleChannelGroup(channelId, groupId, on)
        invalidate()
        return on
    }

    /** Добавляет или убирает передачу из группы; возвращает новое состояние. */
    fun setProgramInGroup(
        signature: String?, title: String?, groupId: String?, on: Boolean
    ): Boolean {
        groups.toggleProgramGroup(signature, title, groupId, on)
        invalidate()
        return on
    }

    // MARK: - Перенос

    /** Заменяет личные отметки каналов (импорт). */
    fun setPersonalChannels(ids: Set<String>) {
        personalChannels.clear()
        personalChannels.addAll(ids)
        persistPersonal()
    }

    /** Заменяет личные отметки передач (импорт). */
    fun setPersonalPrograms(items: Map<String, String>) {
        personalPrograms.clear()
        personalPrograms.putAll(items)
        persistPersonal()
    }

    /** Заменяет состав и активность групп (импорт). */
    fun replaceGroups(
        importedGroups: List<FavouriteGroups.Group>?,
        channelGroups: Map<String, List<String>>?,
        programGroups: Map<String, List<String>>?,
        programTitles: Map<String, String>?
    ) {
        groups.replaceAll(importedGroups, channelGroups, programGroups, programTitles)
        invalidate()
    }

    /** Снимок состояния для переноса: экспорт пишется в рабочем потоке. */
    fun portSnapshot(): FavouritePort.Snapshot {
        return FavouritePort.Snapshot(
            LinkedHashSet(personalChannels),
            LinkedHashMap(personalPrograms),
            groups.groups(),
            groups.channelAssignments(),
            groups.programAssignments(),
            groups.programTitlesSnapshot()
        )
    }

    /** Перечитать всё с диска: после импорта состав групп уже другой. */
    fun reload() {
        groups.reload()
        readPersonalMarks()
    }

    /** Сброс индексов и кэшей: любое изменение данных проходит через него. */
    fun invalidate(notify: Boolean = true) {
        indexDirty = true
        matchCache.clear()
        if (notify) {
            notifyListeners()
        }
    }

    // MARK: - Приватные методы

    private fun readPersonalMarks() {
        personalChannels.clear()
        personalPrograms.clear()
        if (!readStore()) {
            // Обновление с прежней версии: нового набора ещё нет.
            // Читаем старые ключи и сразу фиксируем перенос на диск.
            readLegacy()
            persistPersonal()
        }
        invalidate(false)
    }

    /**
     * Читает версионированный набор. `false` — его нет или он повреждён:
     * вызывающий переносит данные из старых ключей.
     *
     * Формат: набор строк `c:<id канала>` и `p:<сигнатура>\t<название>`;
     * номер схемы лежит рядом. Так обновление видит структуру, а откат на
     * прежнюю версию — привычные `favorites` и `favourite_programs`.
     */
    private fun readStore(): Boolean {
        val schema = try {
            prefs.getInt(KEY_STORE_SCHEMA, 0)
        } catch (ignored: Throwable) {
            0
        }
        if (schema <= 0 || schema > STORE_SCHEMA) {
            return false
        }
        val entries = try {
            prefs.getStringSet(KEY_STORE, null)
        } catch (ignored: Throwable) {
            null
        } ?: return false
        for (entry in entries) {
            val value = entry ?: continue
            when {
                value.startsWith(ENTRY_CHANNEL) -> {
                    val id = value.substring(ENTRY_CHANNEL.length).trim()
                    if (id.isNotEmpty()) {
                        personalChannels.add(id)
                    }
                }
                value.startsWith(ENTRY_PROGRAM) -> {
                    parseProgramEntry(value.substring(ENTRY_PROGRAM.length), personalPrograms)
                }
            }
        }
        return true
    }

    /** Данные прежних версий: наборы `favorites` и `favourite_programs`. */
    private fun readLegacy() {
        readIdSet(KEY_PERSONAL_CHANNELS, personalChannels)
        readProgramSet(KEY_PERSONAL_PROGRAMS, personalPrograms)
    }

    private fun readIdSet(key: String, target: MutableSet<String>) {
        val saved = try {
            prefs.getStringSet(key, null)
        } catch (ignored: Throwable) {
            null
        } ?: return
        for (item in saved) {
            val id = item?.trim() ?: continue
            if (id.isNotEmpty()) {
                target.add(id)
            }
        }
    }

    private fun readProgramSet(key: String, target: MutableMap<String, String>) {
        val saved = try {
            prefs.getStringSet(key, null)
        } catch (ignored: Throwable) {
            null
        } ?: return
        for (entry in saved) {
            if (entry != null) {
                parseProgramEntry(entry, target)
            }
        }
    }

    /** Строка набора: `сигнатура\tназвание`; без табуляции — само название. */
    private fun parseProgramEntry(entry: String, target: MutableMap<String, String>) {
        val value = entry.trim()
        if (value.isEmpty()) {
            return
        }
        val tab = value.indexOf('\t')
        if (tab > 0 && tab < value.length - 1) {
            val signature = value.substring(0, tab).trim()
            val title = value.substring(tab + 1).trim()
            if (signature.isNotEmpty() && title.isNotEmpty()) {
                target[signature] = title
            }
            return
        }
        val signature = programSignature(value)
        if (signature.isNotEmpty()) {
            target[signature] = value
        }
    }

    /**
     * Пишет новый набор и одновременно старые ключи. Запись синхронная:
     * отметка, поставленная перед выключением телевизора, уже на диске.
     */
    private fun persistPersonal() {
        val legacyChannels = HashSet(personalChannels)
        val legacyPrograms = HashSet<String>()
        val store = HashSet<String>()
        for (id in personalChannels) {
            store.add(ENTRY_CHANNEL + id)
        }
        for (entry in personalPrograms.entries) {
            legacyPrograms.add(entry.key + "\t" + entry.value)
            store.add(ENTRY_PROGRAM + entry.key + "\t" + entry.value)
        }
        prefs.edit()
            .putStringSet(KEY_PERSONAL_CHANNELS, legacyChannels)
            .putStringSet(KEY_PERSONAL_PROGRAMS, legacyPrograms)
            .putStringSet(KEY_STORE, store)
            .putInt(KEY_STORE_SCHEMA, STORE_SCHEMA)
            .commit()
        invalidate(true)
    }

    /** Названия передач всех активных групп. */
    private fun activeGroupProgramTitles(): List<String> {
        val titles = ArrayList<String>()
        for (group in groups.groups()) {
            if (!group.active) {
                continue
            }
            for (signature in groups.groupProgramSignatures(group.id)) {
                val title = groups.programTitle(signature)
                if (!TextUtils.isEmpty(title)) {
                    titles.add(title)
                }
            }
        }
        return titles
    }

    private fun isChannelInActiveGroup(channelId: String): Boolean {
        for (group in groups.groups()) {
            if (group.active && groups.isChannelInGroup(channelId, group.id)) {
                return true
            }
        }
        return false
    }

    /** Индекс только личных названий — для проверки «отметка моя или нет». */
    private fun personalTitleIndex(): List<FavouriteTitle> {
        val index = ArrayList<FavouriteTitle>()
        for (stored in personalPrograms.values) {
            index.add(FavouriteTitle(stored))
        }
        return index
    }

    // MARK: - Статический доступ

    companion object {
        /** Значок избранного во всём приложении: один на личные и групповые отметки. */
        const val STAR: String = "★"

        /** Пустой значок: показывает, что место под избранное свободно и по нему можно попасть. */
        const val HOLLOW_STAR: String = "☆"

        private const val KEY_PERSONAL_CHANNELS = "favorites"
        private const val KEY_PERSONAL_PROGRAMS = "favourite_programs"

        /** Версионированный набор личных отметок; старые ключи остаются. */
        private const val KEY_STORE = "favourites_store"
        private const val KEY_STORE_SCHEMA = "favourites_store_schema"
        private const val STORE_SCHEMA = 2

        /** Метки записей нового набора: канал и передача. */
        private const val ENTRY_CHANNEL = "c:"
        private const val ENTRY_PROGRAM = "p:"

        /** Потолок кэша совпадений: дальше дешевле пересчитать, чем хранить. */
        private const val MATCH_CACHE_MAX = 256

        @Volatile
        private var instance: Favourites? = null

        /** Единый на процесс экземпляр: отметки видны всем панелям сразу. */
        @JvmStatic
        fun get(context: Context): Favourites {
            var current = instance
            if (current == null) {
                synchronized(this) {
                    current = instance
                    if (current == null) {
                        current = Favourites(context)
                        instance = current
                    }
                }
            }
            return current!!
        }
    }
}
