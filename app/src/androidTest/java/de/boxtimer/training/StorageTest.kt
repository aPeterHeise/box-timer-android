package de.boxtimer.training

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class StorageTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = (context.applicationContext as BoxApplication).store

    @Test fun archiveRoundTripsOverridesAndImportedAudio() {
        val audio = File.createTempFile("cue", ".wav", context.cacheDir)
        val archive = File.createTempFile("profile", ".zip", context.cacheDir)
        var originals: List<Cue> = emptyList()
        var restored: Profile? = null
        try {
            audio.outputStream().use { output -> context.resources.openRawResource(R.raw.cue).use { it.copyTo(output) } }
            val cue = store.importClip(Uri.fromFile(audio)).copy(label = "Winkel")
            originals = listOf(cue)
            val source = Profile(name = "Test", overrides = mapOf(1 to RoundSettings(work = 75, cues = originals)))
            store.export(source, Uri.fromFile(archive))
            val imported = store.import(Uri.fromFile(archive))
            restored = imported
            assertNotEquals(source.id, imported.id)
            assertEquals(75, imported.round(1).work)
            val copy = imported.round(1).cues.single()
            assertEquals("Winkel", copy.label)
            assertEquals(cue.lengthMs, copy.lengthMs)
            assertNotEquals(cue.clip, copy.clip)
            assertArrayEquals(store.clipFile(cue.clip).readBytes(), store.clipFile(copy.clip).readBytes())
        } finally {
            restored?.let { p -> store.delete(p.id); p.customClips().forEach { store.clipFile(it.clip).delete() } }
            originals.forEach { store.clipFile(it.clip).delete() }
            archive.delete()
            audio.delete()
        }
    }

    @Test fun unexpectedArchivePathIsRejectedWithoutCreatingAProfile() {
        val existing = store.profiles().map { it.id }
        val archive = File.createTempFile("invalid", ".zip", context.cacheDir)
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("profile.json"))
                zip.write(Profile(name = "Invalid archive").json().toString().toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("sounds/../unexpected"))
                zip.write(1)
                zip.closeEntry()
            }
            assertTrue(runCatching { store.import(Uri.fromFile(archive)) }.isFailure)
            assertEquals(existing, store.profiles().map { it.id })
        } finally {
            archive.delete()
        }
    }
}
