package com.classradar.app.data

import com.classradar.app.core.BoardOcclusionEngine
import com.classradar.app.core.BoardOcclusionEngine.OcclusionBox
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** All files live beside a canonical image in the private captures directory. */
internal object BoardFiles {
    private const val MAX_BYTES = 1_048_576L

    private class Paths(val image: File) {
        val masks = adjacent(".occ.json")
        val staged = adjacent(".board.pending")
        val rollback = adjacent(".occ.rollback")

        private fun adjacent(suffix: String) = File(image.path + suffix).also {
            check(!Files.isSymbolicLink(it.toPath()) && it.canonicalFile == it)
            check(!it.exists() || it.isFile)
        }

        // The atomic rename of staged to image is the commit point. A zero-byte
        // rollback file denotes an absent original sidecar (valid JSON is never empty).
        fun recover() {
            if (rollback.exists()) {
                if (staged.exists()) {
                    if (rollback.length() == 0L) Files.deleteIfExists(masks.toPath())
                    else replace(rollback, masks)
                }
                Files.deleteIfExists(rollback.toPath())
            }
            Files.deleteIfExists(staged.toPath())
        }

        fun readMasks(): List<OcclusionBox> {
            if (Files.notExists(masks.toPath())) return emptyList()
            check(masks.isFile && masks.length() in 1..MAX_BYTES)
            return checkNotNull(BoardOcclusionEngine.parse(masks.readText()))
        }
    }

    private fun replace(from: File, to: File) {
        Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    @Synchronized
    fun load(image: File): List<OcclusionBox> {
        check(image.isFile && image.canonicalFile == image)
        val files = Paths(image)
        files.recover()
        return files.readMasks()
    }

    @Synchronized
    fun save(
        image: File,
        writeImage: ((FileOutputStream) -> Unit)?,
        changedMasks: List<OcclusionBox>?,
        commitImage: (File, File) -> Unit = ::replace
    ) {
        check(image.isFile && image.canonicalFile == image)
        val files = Paths(image)
        files.recover()
        val masks = files.masks
        if (changedMasks != null) files.readMasks()
        try {
            if (writeImage != null) {
                check(files.staged.createNewFile())
                FileOutputStream(files.staged).use {
                    writeImage(it)
                    it.fd.sync()
                }
            }
            if (changedMasks != null) {
                if (writeImage != null) {
                    if (masks.exists()) replace(masks, files.rollback)
                    else check(files.rollback.createNewFile())
                }
                if (changedMasks.isEmpty()) {
                    Files.deleteIfExists(masks.toPath())
                } else {
                    val bytes = BoardOcclusionEngine.toJson(changedMasks).toByteArray()
                    check(bytes.size <= MAX_BYTES)
                    val temp = File.createTempFile("board-", ".json", image.parentFile)
                    try {
                        FileOutputStream(temp).use {
                            it.write(bytes)
                            it.fd.sync()
                        }
                        replace(temp, masks)
                    } finally {
                        temp.delete()
                    }
                }
            }
            if (writeImage != null) commitImage(files.staged, image)
        } catch (failure: Exception) {
            // If recovery itself fails the journal stays in place for the next open.
            files.recover()
            throw failure
        }
        files.rollback.delete()
    }

    @Synchronized
    fun delete(image: File) {
        val files = Paths(image)
        files.masks.delete()
        files.staged.delete()
        files.rollback.delete()
        image.delete()
    }
}
