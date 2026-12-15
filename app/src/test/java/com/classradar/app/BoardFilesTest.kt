package com.classradar.app

import com.classradar.app.core.BoardOcclusionEngine.OcclusionBox
import com.classradar.app.data.BoardFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class BoardFilesTest {
    @get:Rule val dir = TemporaryFolder()
    private val image by lazy { dir.newFile("photo.jpg").canonicalFile.apply { writeText("before") } }
    private val masks get() = File("$image.occ.json")
    private val old = listOf(OcclusionBox("a", 0f, 0f, 1f, 1f))
    private val next = listOf(old.single().copy(id = "b"))

    @Test fun rollbackOnFinalRenameFailureForCreateReplaceAndClear() {
        for (previous in listOf(emptyList(), old)) {
            for (change in listOf(next, emptyList())) {
                BoardFiles.save(image, null, previous)
                assertThrows(IOException::class.java) {
                    BoardFiles.save(image, { it.write(42) }, change) { _, _ ->
                        throw IOException("injected rename failure")
                    }
                }
                assertEquals("before", image.readText())
                assertEquals(previous, BoardFiles.load(image))
                assertEquals(previous.isNotEmpty(), masks.exists())
            }
        }
    }

    @Test fun reopenRecoversInterruptedWriteAndKeepsCommittedVersion() {
        BoardFiles.save(image, null, old)
        val backup = File("$image.occ.rollback")
        val staged = File("$image.board.pending")
        masks.copyTo(backup)
        staged.writeText("after")
        masks.writeText("[]")
        assertEquals(old, BoardFiles.load(image))
        assertFalse(staged.exists())
        BoardFiles.save(image, { it.write("after".toByteArray()) }, next)
        backup.writeText("[]")
        assertEquals(next, BoardFiles.load(image))
        assertEquals("after", image.readText())
        assertFalse(backup.exists())
    }

    @Test fun unreadableOrPartialMasksCannotBeMistakenForAnEmptySelection() {
        for (bad in listOf("", "[", "[{}]", "[null]", "[]junk", "x".repeat(1048577))) {
            masks.writeText(bad)
            assertThrows(IllegalStateException::class.java) { BoardFiles.load(image) }
            assertThrows(IllegalStateException::class.java) { BoardFiles.save(image, null, emptyList()) }
            assertEquals(bad, masks.readText())
        }
    }

    @Test fun imageOnlySaveLeavesSidecarUntouchedAndExplicitClearDeletesIt() {
        BoardFiles.save(image, null, old)
        val original = " " + masks.readText()
        masks.writeText(original)
        BoardFiles.save(image, { it.write(42) }, null)
        assertEquals(original, masks.readText())
        BoardFiles.save(image, { it.write(43) }, emptyList())
        assertFalse(masks.exists())
        assertArrayEquals(byteArrayOf(43), image.readBytes())
    }
}
