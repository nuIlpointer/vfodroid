package com.bandscope.sdr

import com.bandscope.sdr.desktop.FolderRecordingStore
import com.bandscope.sdr.service.RecordingExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FolderRecordingStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val store = FolderRecordingStore()

    private fun session(root: File, name: String, vararg files: String): File =
        File(root, name).apply {
            mkdirs()
            files.forEach { File(this, it).writeText(it) }
        }

    @Test
    fun exportsSessionWithoutMarkerAndKeepsExistingFolders() {
        val staging = temp.newFolder("staging")
        val dest = temp.newFolder("保存先")
        val dir = session(staging, "recording-1", "a.wav", "session.json", "INCOMPLETE")

        val first = store.exportSession(dir, dest.path).getOrThrow()
        assertEquals("recording-1", first.sessionName)
        assertEquals(1, first.wavCount)
        assertEquals(setOf("a.wav", "session.json"), File(dest, "recording-1").list()!!.toSet())

        val second = store.exportSession(dir, dest.path).getOrThrow()
        assertEquals("recording-1 (1)", second.sessionName)
        assertEquals(setOf("recording-1", "recording-1 (1)"), dest.list()!!.toSet())
    }

    @Test
    fun bulkExportSkipsExportedAndUnfinishedSessions() {
        val staging = temp.newFolder("staging")
        val dest = temp.newFolder("dest")
        session(staging, "recording-1", "a.wav")
        session(staging, "iq-2", "b.wav")
        session(staging, "recording-3", "c.wav", "INCOMPLETE")
        session(dest, "recording-1", "a.wav")

        val result = RecordingExporter.exportAllSessions(store, staging, dest.path).getOrThrow()
        assertEquals(RecordingExporter.BulkExportSummary(1, 1, 1), result)
        assertTrue(File(dest, "iq-2/b.wav").isFile)
        assertFalse(File(dest, "recording-3").exists())
    }

    @Test
    fun choosingTheStagingFolderItselfDoesNotDuplicate() {
        val staging = temp.newFolder("staging")
        val dir = session(staging, "iq-1", "a.wav")
        assertEquals("iq-1", store.exportSession(dir, staging.path).getOrThrow().sessionName)
        assertEquals(listOf("iq-1"), staging.list()!!.toList())
    }

    @Test
    fun androidTreeUriIsNotAValidFolder() {
        assertFalse(store.isValidLocation("content://com.android.externalstorage.documents/tree/primary%3ADownload"))
        assertFalse(store.isValidLocation(""))
        assertTrue(store.isValidLocation(temp.root.absolutePath))
    }
}
