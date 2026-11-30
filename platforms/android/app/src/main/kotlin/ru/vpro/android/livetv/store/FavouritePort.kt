// Автор: SnowCat.
package ru.vpro.android.livetv

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Перенос избранного между устройствами одним JSON-файлом.
 *
 * Основной путь — системный файловый диалог (SAF): пользователь сам выбирает
 * место и файл. Если DocumentsUI на телевизоре нет, остаётся запись в доступный
 * каталог приложения. Сеть и аккаунт не используются. Импорт проверяет схему и
 * при ошибке ничего не меняет.
 *
 * Автор: SnowCat.
 */
internal object FavouritePort {

    // MARK: - Вложенные типы

    /** Результат импорта: прочитанные данные и текст ошибки. */
    class Result {
        @JvmField val channels: MutableSet<String> = HashSet()
        @JvmField val programs: MutableMap<String, String> = HashMap()
        @JvmField val groups: MutableList<FavouriteGroups.Group> = ArrayList()
        @JvmField val channelGroups: MutableMap<String, MutableList<String>> = LinkedHashMap()
        @JvmField val programGroups: MutableMap<String, MutableList<String>> = LinkedHashMap()
        @JvmField val programTitles: MutableMap<String, String> = LinkedHashMap()
        @JvmField var error: String? = null
        @JvmField var path: String? = null

        fun ok(): Boolean = error == null
    }

    /**
     * Снимок избранного для записи: [Favourites] не потокобезопасен, а экспорт
     * идёт в рабочем потоке, поэтому состояние снимается одним куском в главном.
     */
    class Snapshot(
        @JvmField val channels: Set<String>,
        @JvmField val programs: Map<String, String>,
        @JvmField val groups: List<FavouriteGroups.Group>,
        @JvmField val channelGroups: Map<String, List<String>>,
        @JvmField val programGroups: Map<String, List<String>>,
        @JvmField val programTitles: Map<String, String>
    )

    // MARK: - Константы

    private const val TAG = "LiveTvFavourites"
    private const val FILE_NAME = "livetv-favourites.json"
    private const val SCHEMA = 2
    private const val LEGACY_SCHEMA = 1
    private const val MAX_BYTES = 512 * 1024
    private val UTF8 = Charsets.UTF_8

    // MARK: - Файл приложения (запасной путь)

    @JvmStatic
    fun export(context: Context, snapshot: Snapshot): String? {
        val dir = context.getExternalFilesDir("export")
        if (dir == null || (!dir.isDirectory && !dir.mkdirs())) return null
        val file = File(dir, FILE_NAME)
        var out: BufferedOutputStream? = null
        try {
            out = BufferedOutputStream(FileOutputStream(file))
            val error = exportTo(out, snapshot)
            if (error != null) return null
            Log.i(TAG, "экспорт: $file")
            return file.absolutePath
        } catch (e: Throwable) {
            Log.w(TAG, "экспорт не удался: ${e.message}")
            return null
        } finally {
            close(out)
        }
    }

    @JvmStatic
    fun importFrom(context: Context): Result {
        val dir = context.getExternalFilesDir("export")
        val file = dir?.let { File(it, FILE_NAME) }
        if (file == null || !file.isFile) {
            return Result().apply { error = "файл не найден" }
        }
        var result: Result = Result()
        var input: BufferedInputStream? = null
        try {
            input = BufferedInputStream(FileInputStream(file))
            result = importFrom(input)
        } catch (e: Throwable) {
            result = Result()
            result.error = e.message?.toString()
        } finally {
            close(input)
        }
        result.path = file.absolutePath
        return result
    }

    // MARK: - Потоки (SAF и запасной путь)

    /** Пишет JSON в поток; возвращает null при успехе или текст ошибки. */
    @JvmStatic
    fun exportTo(out: OutputStream, snapshot: Snapshot): String? {
        return try {
            val root = buildJson(snapshot)
            out.write(root.toString().toByteArray(UTF8))
            out.flush()
            null
        } catch (e: Throwable) {
            Log.w(TAG, "экспорт не удался: ${e.message}")
            e.message?.toString()
        }
    }

    /** Читает JSON из потока; при ошибке данные не применяются. */
    @JvmStatic
    fun importFrom(input: InputStream): Result {
        val result = Result()
        try {
            val buffer = ByteArray(8192)
            val text = StringBuilder()
            var read: Int
            while (input.read(buffer).also { read = it } >= 0) {
                text.append(String(buffer, 0, read, UTF8))
                if (text.length > MAX_BYTES) {
                    result.error = "файл слишком большой"
                    return result
                }
            }
            val root = JSONObject(text.toString())
            readRoot(root, result)
            return result
        } catch (e: Throwable) {
            result.error = e.message?.toString()
            return result
        }
    }

    // MARK: - Приватные методы

    /**
     * Файл пишет то, что видит пользователь: личные отметки и состав групп с их
     * активностью. Активность — признак группы, а не производная избранного.
     */
    private fun buildJson(snapshot: Snapshot): JSONObject {
        val channels = snapshot.channels
        val programs = snapshot.programs
        val root = JSONObject()
        root.put("schema", SCHEMA)
        root.put("exportedAt", System.currentTimeMillis())
        val groupArray = JSONArray()
        for (group in snapshot.groups) {
            val item = JSONObject()
            item.put("id", group.id)
            item.put("name", group.name)
            item.put("order", group.order)
            item.put("active", group.active)
            groupArray.put(item)
        }
        root.put("groups", groupArray)
        val channelArray = JSONArray()
        for (id in channels) {
            channelArray.put(id)
        }
        root.put("channels", channelArray)
        val programArray = JSONArray()
        for ((key, value) in programs) {
            val item = JSONObject()
            item.put("signature", key)
            item.put("title", value)
            programArray.put(item)
        }
        root.put("programs", programArray)
        // Назначения групп — отдельно от избранного: группа сама знает состав.
        val channelGroups = JSONObject()
        for ((id, ids) in snapshot.channelGroups) {
            val array = JSONArray()
            for (groupId in ids) array.put(groupId)
            channelGroups.put(id, array)
        }
        root.put("channelGroups", channelGroups)
        val programGroups = JSONObject()
        for ((signature, ids) in snapshot.programGroups) {
            val array = JSONArray()
            for (groupId in ids) array.put(groupId)
            programGroups.put(signature, array)
        }
        root.put("programGroups", programGroups)
        val titles = JSONObject()
        for ((signature, title) in snapshot.programTitles) {
            titles.put(signature, title)
        }
        root.put("programTitles", titles)
        return root
    }

    private fun readRoot(root: JSONObject, result: Result) {
        val schema = root.optInt("schema", 0)
        if (schema != SCHEMA && schema != LEGACY_SCHEMA) {
            result.error = "неподдерживаемая схема"
            return
        }
        val groupArray = root.optJSONArray("groups")
        if (groupArray != null) {
            for (i in 0 until groupArray.length()) {
                val item = groupArray.optJSONObject(i) ?: continue
                val id = item.optString("id", "")
                val name = item.optString("name", "").trim()
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    val group = FavouriteGroups.Group(
                        id, name, item.optInt("order", i),
                        FavouriteGroups.isPreset(id)
                    )
                    // «favourite» — имя того же признака в файлах до 1.9:
                    // активность группы читается из обоих, чтобы перенос
                    // не терял отметку.
                    group.active = item.optBoolean("active",
                        item.optBoolean("favourite", false))
                    result.groups.add(group)
                }
            }
        }
        val channels = root.optJSONArray("channels")
        if (channels != null) {
            for (i in 0 until channels.length()) {
                val raw = channels.opt(i)
                var id = ""
                var legacyGroup = ""
                if (raw is JSONObject) {
                    id = raw.optString("id", "")
                    legacyGroup = raw.optString("group", "")
                } else if (raw != null) {
                    id = raw.toString()
                }
                if (id.isEmpty()) continue
                result.channels.add(id)
                if (legacyGroup.isNotEmpty()) {
                    addGroup(result.channelGroups, id, legacyGroup)
                }
            }
        }
        val programs = root.optJSONArray("programs")
        if (programs != null) {
            for (i in 0 until programs.length()) {
                val item = programs.optJSONObject(i) ?: continue
                val signature = item.optString("signature", "")
                val title = item.optString("title", "")
                if (signature.isEmpty() || title.isEmpty()) continue
                result.programs[signature] = title
                val legacyGroup = item.optString("group", "")
                if (legacyGroup.isNotEmpty()) {
                    addGroup(result.programGroups, signature, legacyGroup)
                    result.programTitles[signature] = title
                }
            }
        }
        if (schema != LEGACY_SCHEMA) {
            readAssignments(root.optJSONObject("channelGroups"), result.channelGroups)
            readAssignments(root.optJSONObject("programGroups"), result.programGroups)
            val titles = root.optJSONObject("programTitles")
            if (titles != null) {
                val names = titles.names() ?: return
                for (i in 0 until names.length()) {
                    val key = names.optString(i, "")
                    val title = titles.optString(key, "")
                    if (key.isNotEmpty() && title.isNotEmpty()) {
                        result.programTitles[key] = title
                    }
                }
            }
        }
    }

    private fun readAssignments(
        obj: JSONObject?,
        target: MutableMap<String, MutableList<String>>
    ) {
        if (obj == null) return
        val names = obj.names() ?: return
        for (i in 0 until names.length()) {
            val key = names.optString(i, "")
            if (key.isEmpty()) continue
            val raw = obj.opt(key)
            if (raw is JSONArray) {
                for (j in 0 until raw.length()) {
                    val id = raw.optString(j, "")
                    if (id.isNotEmpty()) addGroup(target, key, id)
                }
            } else if (raw != null && raw.toString().isNotEmpty()) {
                addGroup(target, key, raw.toString())
            }
        }
    }

    private fun addGroup(
        target: MutableMap<String, MutableList<String>>,
        key: String,
        groupId: String
    ) {
        val ids = target.getOrPut(key) { ArrayList() }
        if (!ids.contains(groupId)) ids.add(groupId)
    }

    private fun close(stream: Closeable?) {
        if (stream == null) return
        try {
            stream.close()
        } catch (_: Throwable) {
            // поток уже закрыт
        }
    }
}
