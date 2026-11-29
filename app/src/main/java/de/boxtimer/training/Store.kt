package de.boxtimer.training

import android.app.Application
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.net.Uri
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.Room
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class BoxApplication : Application() {
    val store by lazy { Store(this) }
}

class Store(private val context: Context) {
    private val dataStore = PreferenceDataStoreFactory.create {
        context.preferencesDataStoreFile("box_training")
    }
    private val preferencesLock = Any()
    private var cachedPreferences: Preferences? = null
    private fun preferences(): Preferences = synchronized(preferencesLock) {
        cachedPreferences ?: runBlocking(Dispatchers.IO) { dataStore.data.first() }.also { cachedPreferences = it }
    }
    private fun edit(block: MutablePreferences.() -> Unit) {
        synchronized(preferencesLock) {
            cachedPreferences = preferences().toMutablePreferences().apply(block).toPreferences()
            writes.execute { runCatching { runBlocking { dataStore.edit { it.block() } } } }
        }
    }

    private val database by lazy { Room.databaseBuilder(context, TrainingDatabase::class.java, "box-training.db").build() }
    private val dao get() = database.training()
    private val clipsDirectory = File(context.filesDir, "clips").apply { mkdirs() }
    private val writes = Executors.newSingleThreadExecutor()
    private val historyKey = booleanPreferencesKey("history")
    private val selectedKey = stringPreferencesKey("selected")
    private val routeKey = stringPreferencesKey("soundcheckRoute")
    private fun draftKey(id: String) = stringPreferencesKey("draft.$id")

    var historyEnabled: Boolean
        get() = preferences()[historyKey] ?: true
        set(value) { edit { this[historyKey] = value } }

    val selectedId: String get() = preferences()[selectedKey] ?: "partner"
    fun hasTestedRoute(route: String?) = route != null && preferences()[routeKey] == route
    fun confirmRoute(route: String?) {
        edit { if (route == null) remove(routeKey) else this[routeKey] = route }
    }

    fun draft(id: String): Profile? = preferences()[draftKey(id)]?.let {
        runCatching { JSONObject(it).profile() }.getOrNull()
    }
    fun select(id: String) { edit { this[selectedKey] = id } }
    fun saveDraft(profile: Profile) {
        edit { this[draftKey(profile.id)] = profile.json().toString() }
    }
    fun profiles(): List<Profile> = dao.profiles().map { JSONObject(it).profile() }
    fun save(profile: Profile) {
        require(profile.validate() == null)
        dao.save(ProfileRow(profile.id, profile.json().toString()))
        saveDraft(profile)
    }
    fun delete(id: String) {
        dao.delete(id)
        edit { remove(draftKey(id)) }
    }
    fun history(): List<Result> = dao.history().map { JSONObject(it).result() }
    fun clearHistory() { dao.clearHistory() }
    fun checkpoint(result: Result) {
        writes.execute { runCatching { dao.checkpoint(CheckpointRow(payload = result.json().toString())) } }
    }
    fun recover(): Result? = dao.recover()?.let { runCatching { JSONObject(it).result() }.getOrNull() }

    fun finish(result: Result) {
        writes.execute {
            runCatching {
                database.runInTransaction {
                    dao.clearCheckpoint()
                    if (historyEnabled) {
                        dao.record(HistoryRow(result.id, result.startedAt, result.json().toString()))
                        dao.trimHistory()
                    }
                }
            }
        }
    }

    fun clipFile(id: String): File {
        require(isCustomClip(id))
        return File(clipsDirectory, id)
    }

    fun importClip(uri: Uri): Cue =
        context.contentResolver.openInputStream(uri)?.use { importClip(it) } ?: error("audio")

    private fun importClip(input: InputStream): Cue {
        val id = "${UUID.randomUUID()}.audio"
        val file = clipFile(id)
        try {
            file.outputStream().use { copyLimited(input, it, MAX_CLIP_BYTES) }
            val duration = measureClip(file)
            return Cue(clip = id, lengthMs = duration)
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private fun measureClip(file: File): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            require(extractor.trackCount == 1)
            val format = extractor.getTrackFormat(0)
            require(format.getString(MediaFormat.KEY_MIME) in setOf("audio/mpeg", "audio/mp4a-latm", "audio/raw"))
        } finally {
            extractor.release()
        }
        val player = MediaPlayer()
        try {
            player.setDataSource(file.absolutePath)
            player.prepare()
            return player.duration.toLong().also { require(it in 1..3000) }
        } finally {
            player.release()
        }
    }

    fun export(profile: Profile, uri: Uri) {
        require(profile.validate() == null)
        val clips = profile.customClips()
        require(clips.size <= MAX_ARCHIVE_CLIPS)
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("archive")
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("profile.json"))
            zip.write(profile.json().toString().toByteArray())
            zip.closeEntry()
            clips.forEach { cue ->
                zip.putNextEntry(ZipEntry("sounds/${cue.clip}"))
                clipFile(cue.clip).inputStream().use { copyLimited(it, zip, MAX_CLIP_BYTES) }
                zip.closeEntry()
            }
        }
    }

    fun import(uri: Uri): Profile {
        val input = context.contentResolver.openInputStream(uri) ?: error("archive")
        val imported = mutableMapOf<String, Cue>()
        try {
            return ZipInputStream(input).use { zip ->
                val entry = zip.nextEntry ?: error("archive")
                require(entry.name == "profile.json" && !entry.isDirectory)
                val json = java.io.ByteArrayOutputStream()
                copyLimited(zip, json, 512_000)
                val profile = JSONObject(json.toString("UTF-8")).profile()
                require(profile.validate() == null)
                val required = profile.customClips().associateBy { it.clip }
                require(required.size <= MAX_ARCHIVE_CLIPS)
                while (true) {
                    val sound = zip.nextEntry ?: break
                    val id = sound.name.removePrefix("sounds/")
                    require(sound.name == "sounds/$id" && id in required && id !in imported && !sound.isDirectory)
                    val clip = importClip(zip)
                    imported[id] = clip
                    require(clip.lengthMs == required.getValue(id).lengthMs)
                }
                require(imported.keys == required.keys)
                profile.replaceClips(imported).copy(id = UUID.randomUUID().toString(), favorite = false).also(::save)
            }
        } catch (error: Exception) {
            imported.values.forEach { clipFile(it.clip).delete() }
            throw error
        }
    }

    companion object {
        private const val MAX_CLIP_BYTES = 1_048_576L
        private const val MAX_ARCHIVE_CLIPS = 48
        private fun copyLimited(input: InputStream, output: OutputStream, limit: Long) {
            val bytes = ByteArray(8192)
            var written = 0L
            while (true) {
                val read = input.read(bytes)
                if (read < 0) break
                written += read
                require(written <= limit)
                output.write(bytes, 0, read)
            }
        }
    }
}
