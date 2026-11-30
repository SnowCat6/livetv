// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.content.SharedPreferences
import android.text.TextUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * Группы избранного: заранее зашитые наборы каналов и передач.
 *
 * Названия вводить не нужно — набор групп предопределён (Новости, Спорт,
 * Фильмы и так далее), пользователь только выбирает группу и наполняет её.
 * Канал или передача могут состоять в нескольких группах. Группа помечается
 * как избранная: тогда все её участники ведут себя как избранные, включая
 * автопереключение на начало избранной передачи. Снятие отметки оставляет
 * состав группы нетронутым. Старые пользовательские группы из прошлых версий
 * сохраняются, но новые не создаются.
 *
 * Хранение локальное, в JSON рядом с избранным; сеть не используется.
 *
 * Автор: SnowCat.
 */
class FavouriteGroups private constructor(context: Context) {

    // MARK: - Вложенные типы

    /** Группа каналов/передач. Поля доступны из Kotlin-расширений напрямую. */
    class Group @JvmOverloads constructor(
        @JvmField val id: String,
        @JvmField var name: String,
        @JvmField var order: Int,
        @JvmField val builtin: Boolean = false
    ) {
        /**
         * Группа активна: её участники считаются избранными. Снятая активность
         * состав не трогает — участники просто перестают давать признак
         * избранного во всём интерфейсе, пока не получат личную отметку.
         */
        @JvmField var active: Boolean = false
    }

    // MARK: - Свойства

    private val app: Context = context.applicationContext
    private val prefs: SharedPreferences = app
        .getSharedPreferences(SettingsStore.PREFS, Context.MODE_PRIVATE)
    private val customs = mutableListOf<Group>()
    private val channelGroups = LinkedHashMap<String, MutableSet<String>>()
    private val programGroups = LinkedHashMap<String, MutableSet<String>>()
    private val programTitles = LinkedHashMap<String, String>()
    private val activeIds = LinkedHashSet<String>()

    // MARK: - Чтение

    /** Все группы: зашитые по порядку, затем старые пользовательские. */
    fun groups(): List<Group> {
        val result = ArrayList<Group>()
        for (i in PRESET_IDS.indices) {
            val id = PRESET_IDS[i]
            val nameRes = PRESET_NAMES[i]
            val group = Group(id, app.getString(nameRes), i, true)
            group.active = activeIds.contains(id)
            result.add(group)
        }
        for (group in customs) {
            val copy = Group(group.id, group.name, group.order, false)
            copy.active = activeIds.contains(group.id)
            result.add(copy)
        }
        result.sortWith(compareBy({ it.order }, { it.name.lowercase() }))
        return result
    }

    fun byId(id: String?): Group? {
        if (id == null) return null
        for (group in groups()) {
            if (id == group.id) return group
        }
        return null
    }

    /** Первый канал группы для совместимости с одиночной фильтрацией. */
    fun channelGroup(channelId: String): Group? {
        val ids = channelGroupIds(channelId)
        return if (ids.isEmpty()) null else byId(ids[0])
    }

    fun programGroup(signature: String): Group? {
        val ids = programGroupIds(signature)
        return if (ids.isEmpty()) null else byId(ids[0])
    }

    fun channelGroupName(channelId: String): String {
        val group = channelGroup(channelId)
        return group?.name ?: ""
    }

    fun channelGroupIds(channelId: String?): List<String> {
        if (channelId == null) return ArrayList()
        val ids = channelGroups[channelId] ?: return ArrayList()
        return ArrayList(ids)
    }

    fun programGroupIds(signature: String?): List<String> {
        if (signature == null) return ArrayList()
        val ids = programGroups[signature] ?: return ArrayList()
        return ArrayList(ids)
    }

    fun isChannelInGroup(channelId: String?, groupId: String?): Boolean {
        if (channelId == null || groupId == null) return false
        val ids = channelGroups[channelId]
        return ids != null && ids.contains(groupId)
    }

    fun isProgramInGroup(signature: String?, groupId: String?): Boolean {
        if (signature == null || groupId == null) return false
        val ids = programGroups[signature]
        return ids != null && ids.contains(groupId)
    }

    fun groupChannelIds(groupId: String): List<String> {
        val result = ArrayList<String>()
        for ((key, ids) in channelGroups) {
            if (ids.contains(groupId)) result.add(key)
        }
        return result
    }

    fun groupProgramSignatures(groupId: String): List<String> {
        val result = ArrayList<String>()
        for ((key, ids) in programGroups) {
            if (ids.contains(groupId)) result.add(key)
        }
        return result
    }

    fun programTitle(signature: String?): String {
        if (signature == null) return ""
        val title = programTitles[signature]
        return title ?: ""
    }

    fun channelAssignments(): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        for ((key, ids) in channelGroups) result[key] = ArrayList(ids)
        return result
    }

    fun programAssignments(): Map<String, List<String>> {
        val result = LinkedHashMap<String, List<String>>()
        for ((key, ids) in programGroups) result[key] = ArrayList(ids)
        return result
    }

    fun programTitlesSnapshot(): Map<String, String> = LinkedHashMap(programTitles)

    // MARK: - Активность группы

    /** Активна ли группа: участники избранны, пока она включена. */
    fun isActiveGroup(groupId: String?): Boolean {
        if (groupId == null) return false
        return activeIds.contains(groupId)
    }

    /** Переключает активность; состав группы не меняется. */
    fun toggleActive(groupId: String?): Boolean {
        if (groupId == null || byId(groupId) == null) return false
        val nowActive = if (activeIds.contains(groupId)) {
            activeIds.remove(groupId)
            false
        } else {
            activeIds.add(groupId)
            true
        }
        persist()
        return nowActive
    }

    fun activeGroupCount(): Int = activeIds.size

    /**
     * Сигнатуры передач активных групп. «Избранность» из этого списка считается
     * одним местом — в [Favourites], здесь только состав.
     */
    fun activeGroupProgramSignatures(): List<String> {
        val result = ArrayList<String>()
        if (activeIds.isEmpty()) return result
        for ((signature, ids) in programGroups) {
            for (id in ids) {
                if (activeIds.contains(id)) {
                    result.add(signature)
                    break
                }
            }
        }
        return result
    }

    // MARK: - Запись

    fun toggleChannelGroup(channelId: String?, groupId: String?, on: Boolean) {
        if (TextUtils.isEmpty(channelId) || groupId == null || byId(groupId) == null) return
        var ids = channelGroups[channelId!!]
        if (ids == null) {
            ids = LinkedHashSet()
            channelGroups[channelId] = ids
        }
        if (on) ids.add(groupId) else ids.remove(groupId)
        if (ids.isEmpty()) channelGroups.remove(channelId)
        persist()
    }

    fun toggleProgramGroup(signature: String?, title: String?, groupId: String?, on: Boolean) {
        if (TextUtils.isEmpty(signature) || groupId == null || byId(groupId) == null) return
        var ids = programGroups[signature!!]
        if (ids == null) {
            ids = LinkedHashSet()
            programGroups[signature] = ids
        }
        if (on) {
            ids.add(groupId)
            if (!TextUtils.isEmpty(title)) programTitles[signature] = title!!
        } else {
            ids.remove(groupId)
        }
        if (ids.isEmpty()) {
            programGroups.remove(signature)
            programTitles.remove(signature)
        }
        persist()
    }

    /** Одиночное назначение «первого» канала: очищает прочие и ставит группу. */
    fun setChannelGroup(channelId: String?, groupId: String?) {
        if (TextUtils.isEmpty(channelId)) return
        if (groupId == null || byId(groupId) == null) {
            channelGroups.remove(channelId!!)
        } else {
            val ids = LinkedHashSet<String>()
            ids.add(groupId)
            channelGroups[channelId!!] = ids
        }
        persist()
    }

    /** Заменить всё содержимое после импорта; проверка схемы уже сделана. */
    fun replaceAll(
        importedGroups: List<Group>?,
        importedChannelGroups: Map<String, List<String>>?,
        importedProgramGroups: Map<String, List<String>>?,
        importedProgramTitles: Map<String, String>?
    ) {
        customs.clear()
        channelGroups.clear()
        programGroups.clear()
        programTitles.clear()
        activeIds.clear()
        if (importedGroups != null) {
            for (group in importedGroups) {
                if (TextUtils.isEmpty(group.id)) continue
                if (isPreset(group.id)) {
                    if (group.active) activeIds.add(group.id)
                    continue
                }
                val clean = cleanName(group.name)
                if (clean.isEmpty()) continue
                val copy = Group(group.id, clean, group.order, false)
                customs.add(copy)
                if (group.active) activeIds.add(group.id)
            }
        }
        customs.sortBy { it.order }
        for (i in customs.indices) customs[i].order = i
        if (importedChannelGroups != null) {
            for ((key, ids) in importedChannelGroups) {
                val clean = LinkedHashSet<String>()
                for (id in ids) {
                    if (byId(id) != null) clean.add(id)
                }
                if (key.isNotEmpty() && clean.isNotEmpty()) channelGroups[key] = clean
            }
        }
        if (importedProgramGroups != null) {
            for ((key, ids) in importedProgramGroups) {
                val clean = LinkedHashSet<String>()
                for (id in ids) {
                    if (byId(id) != null) clean.add(id)
                }
                if (key.isNotEmpty() && clean.isNotEmpty()) programGroups[key] = clean
            }
        }
        if (importedProgramTitles != null) {
            for ((key, title) in importedProgramTitles) {
                if (programGroups.containsKey(key) && !TextUtils.isEmpty(title)) {
                    programTitles[key] = title
                }
            }
        }
        persist()
    }

    // MARK: - Приватные методы

    /** Перечитать JSON с диска: состав мог измениться из другого места. */
    fun reload() {
        load()
    }

    private fun load() {
        customs.clear()
        channelGroups.clear()
        programGroups.clear()
        programTitles.clear()
        activeIds.clear()
        val raw = prefs.getString(KEY, "")
        if (TextUtils.isEmpty(raw)) return
        try {
            val root = JSONObject(raw!!)
            val schema = root.optInt("schema", 0)
            if (schema != SCHEMA && schema != LEGACY_SCHEMA) {
                return
            }
            if (schema == LEGACY_SCHEMA) {
                // Старая схема читается без потерь; следующая запись уже в v2.
                readLegacy(root)
            } else {
                readActive(root.optJSONArray("active"))
                readCustoms(root.optJSONArray("custom"))
                readAssignments(root.optJSONObject("channels"), channelGroups)
                readAssignments(root.optJSONObject("programs"), programGroups)
                readTitles(root.optJSONObject("programTitles"))
            }
        } catch (_: Throwable) {
            customs.clear()
            channelGroups.clear()
            programGroups.clear()
            programTitles.clear()
            activeIds.clear()
        }
    }

    /** Схема 1: группы с именами, по одной группе на канал и передачу. */
    private fun readLegacy(root: JSONObject) {
        val groupArray = root.optJSONArray("groups")
        if (groupArray != null) {
            for (i in 0 until groupArray.length()) {
                val item = groupArray.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                val name = cleanName(item.optString("name", ""))
                if (id.isEmpty() || name.isEmpty()) continue
                if (isPreset(id)) continue
                customs.add(Group(id, name, item.optInt("order", i), false))
            }
        }
        customs.sortBy { it.order }
        for (i in customs.indices) customs[i].order = i
        readAssignments(root.optJSONObject("channels"), channelGroups)
        readAssignments(root.optJSONObject("programs"), programGroups)
    }

    private fun readActive(array: JSONArray?) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val id = array.optString(i, "")
            if (id.isNotEmpty()) activeIds.add(id)
        }
    }

    private fun readCustoms(array: JSONArray?) {
        if (array == null) return
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id", "")
            val name = cleanName(item.optString("name", ""))
            if (id.isEmpty() || name.isEmpty() || isPreset(id)) continue
            customs.add(Group(id, name, item.optInt("order", i), false))
        }
        customs.sortBy { it.order }
        for (i in customs.indices) customs[i].order = i
    }

    /** Значение — строка (схема 1) или массив идентификаторов (схема 2). */
    private fun readAssignments(obj: JSONObject?, target: MutableMap<String, MutableSet<String>>) {
        if (obj == null) return
        val names = obj.names() ?: return
        for (i in 0 until names.length()) {
            val key = names.optString(i, "")
            if (key.isEmpty()) continue
            val ids = LinkedHashSet<String>()
            val raw = obj.opt(key)
            if (raw is JSONArray) {
                for (j in 0 until raw.length()) {
                    val id = raw.optString(j, "")
                    if (id.isNotEmpty()) ids.add(id)
                }
            } else if (raw != null) {
                val id = raw.toString()
                if (id.isNotEmpty()) ids.add(id)
            }
            val clean = LinkedHashSet<String>()
            for (id in ids) {
                if (isPreset(id) || customById(id) != null) clean.add(id)
            }
            if (clean.isNotEmpty()) target[key] = clean
        }
    }

    private fun readTitles(obj: JSONObject?) {
        if (obj == null) return
        val names = obj.names() ?: return
        for (i in 0 until names.length()) {
            val key = names.optString(i, "")
            val title = obj.optString(key, "")
            if (key.isNotEmpty() && title.isNotEmpty() && programGroups.containsKey(key)) {
                programTitles[key] = title
            }
        }
    }

    private fun persist() {
        try {
            val root = JSONObject()
            root.put("schema", SCHEMA)
            val active = JSONArray()
            for (id in activeIds) active.put(id)
            root.put("active", active)
            val custom = JSONArray()
            for (group in customs) {
                val item = JSONObject()
                item.put("id", group.id)
                item.put("name", group.name)
                item.put("order", group.order)
                custom.put(item)
            }
            root.put("custom", custom)
            root.put("channels", writeAssignments(channelGroups))
            root.put("programs", writeAssignments(programGroups))
            val titles = JSONObject()
            for ((key, title) in programTitles) titles.put(key, title)
            root.put("programTitles", titles)
            prefs.edit().putString(KEY, root.toString()).commit()
        } catch (_: Throwable) {
            // повреждённая запись не должна ломать избранное
        }
    }

    private fun writeAssignments(source: Map<String, MutableSet<String>>): JSONObject {
        val obj = JSONObject()
        try {
            for ((key, ids) in source) {
                val array = JSONArray()
                for (id in ids) array.put(id)
                obj.put(key, array)
            }
        } catch (_: Throwable) {
            // пропускаем некорректный ключ
        }
        return obj
    }

    private fun customById(id: String?): Group? {
        if (id == null) return null
        for (group in customs) {
            if (id == group.id) return group
        }
        return null
    }

    // MARK: - Компаньон

    companion object {
        private const val KEY = "favourite_groups_v1"
        private const val SCHEMA = 2
        private const val LEGACY_SCHEMA = 1

        /** Зашитые группы: порядок и названия задаются здесь. */
        private val PRESET_IDS = arrayOf(
            "p_news", "p_sport", "p_movie", "p_series",
            "p_kids", "p_doc", "p_music", "p_fun"
        )
        private val PRESET_NAMES = arrayOf(
            R.string.groups_preset_news, R.string.groups_preset_sport,
            R.string.groups_preset_movie, R.string.groups_preset_series,
            R.string.groups_preset_kids, R.string.groups_preset_doc,
            R.string.groups_preset_music, R.string.groups_preset_fun
        )

        fun isPreset(id: String?): Boolean {
            if (id == null) return false
            for (preset in PRESET_IDS) {
                if (preset == id) return true
            }
            return false
        }

        @Volatile
        private var instance: FavouriteGroups? = null

        @JvmStatic
        @Synchronized
        fun get(context: Context): FavouriteGroups {
            return instance ?: FavouriteGroups(context).also { instance = it }
        }

        private fun cleanName(name: String?): String = name?.trim() ?: ""
    }

    // MARK: - Инициализация

    init {
        load()
    }
}
