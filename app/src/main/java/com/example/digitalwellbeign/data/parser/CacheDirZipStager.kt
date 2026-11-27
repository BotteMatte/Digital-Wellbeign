package com.example.digitalwellbeign.data.parser

import android.content.ContentResolver
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

/**
 * Android SAF adapter that validates URI scheme/authority, enforces the 100 MiB compressed-size gate
 * (both via metadata pre-check and streaming byte counter), checks available storage headroom, sweeps
 * orphaned temp files safely under active-path tracking, stages the ZIP into app-private [cacheDir],
 * and guarantees cleanup in `finally`.
 */
class CacheDirZipStager(
    private val contentResolver: ContentResolver,
    private val cacheDir: File,
    private val packageName: String
) {

    companion object {
        const val MAX_ARCHIVE_BYTES = 100L * 1024L * 1024L // 100 MiB
        const val STORAGE_HEADROOM_BYTES = 20L * 1024L * 1024L // 20 MiB
        private const val COPY_BUFFER_BYTES = 65_536 // 64 KiB
        private const val TEMP_PREFIX = "gdpr_import_"
        private const val TEMP_SUFFIX = ".zip"

        private val activeTempPaths = ConcurrentHashMap.newKeySet<String>()

        fun cleanupOrphanedTempFiles(cacheDir: File) {
            val files = cacheDir.listFiles() ?: return
            for (file in files) {
                if (file.isFile &&
                    file.name.startsWith(TEMP_PREFIX) &&
                    file.name.endsWith(TEMP_SUFFIX) &&
                    file.absolutePath !in activeTempPaths
                ) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    suspend fun stageAndParse(
        uri: Uri,
        parse: (file: File, compressedSizeBytes: Long, stageCopyMs: Long) -> GdprImportResult
    ): GdprImportResult = withContext(Dispatchers.IO) {
        // 1. Guard against confused-deputy file:// or self-package URIs from exported intents
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority == packageName) {
            return@withContext GdprImportResult.ReadError("URI scheme or authority not permitted")
        }

        // 2. Pre-flight metadata size check (normalize <= 0 / SQL NULL to null)
        val knownSize = queryArchiveSize(uri)
        if (knownSize != null && knownSize > MAX_ARCHIVE_BYTES) {
            return@withContext GdprImportResult.ArchiveTooLarge(
                sizeBytes = knownSize,
                limitBytes = MAX_ARCHIVE_BYTES
            )
        }

        // 3. Ensure cacheDir exists and verify available storage headroom
        cacheDir.mkdirs()
        val requiredBytes = (knownSize ?: 0L) + STORAGE_HEADROOM_BYTES
        val availableBytes = try {
            StatFs(cacheDir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        if (availableBytes < requiredBytes) {
            return@withContext GdprImportResult.InsufficientStorage(
                requiredBytes = requiredBytes,
                availableBytes = availableBytes
            )
        }

        // 4. Sweep stale orphaned temp files before creating a new staged file
        cleanupOrphanedTempFiles(cacheDir)

        val tempFile = File(cacheDir, "$TEMP_PREFIX${UUID.randomUUID()}$TEMP_SUFFIX")
        val tempPath = tempFile.absolutePath
        activeTempPaths.add(tempPath)

        try {
            val copyStartNs = System.nanoTime()
            var writtenBytes = 0L

            val inputStream = try {
                contentResolver.openInputStream(uri)
            } catch (e: SecurityException) {
                return@withContext GdprImportResult.ReadError(e.message ?: "Permesso negato per l'archivio")
            } catch (e: FileNotFoundException) {
                return@withContext GdprImportResult.ReadError(e.message ?: "Archivio non trovato")
            } catch (e: IOException) {
                return@withContext GdprImportResult.ReadError(e.message ?: "Errore di lettura dell'archivio")
            } ?: return@withContext GdprImportResult.ReadError("Impossibile aprire lo stream dell'archivio")

            inputStream.use { input ->
                BufferedOutputStream(FileOutputStream(tempFile), COPY_BUFFER_BYTES).use { out ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        coroutineContext.ensureActive()
                        writtenBytes += read
                        if (writtenBytes > MAX_ARCHIVE_BYTES) {
                            return@withContext GdprImportResult.ArchiveTooLarge(
                                sizeBytes = knownSize,
                                limitBytes = MAX_ARCHIVE_BYTES
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
            }

            val stageCopyMs = (System.nanoTime() - copyStartNs) / 1_000_000L
            parse(tempFile, writtenBytes, stageCopyMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            if (msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space left", ignoreCase = true)) {
                GdprImportResult.InsufficientStorage(
                    requiredBytes = requiredBytes,
                    availableBytes = 0L
                )
            } else {
                GdprImportResult.ReadError(msg.ifBlank { "Errore di I/O durante la copia dell'archivio" })
            }
        } catch (e: SecurityException) {
            GdprImportResult.ReadError(e.message ?: "Permesso negato durante la lettura dell'archivio")
        } finally {
            runCatching { tempFile.delete() }
            activeTempPaths.remove(tempPath)
        }
    }

    private fun queryArchiveSize(uri: Uri): Long? {
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) {
                        val size = cursor.getLong(idx)
                        if (size > 0L) return size
                    }
                }
            }
        } catch (_: Exception) {
            // Fallback to ParcelFileDescriptor.statSize
        }

        return try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val statSize = pfd.statSize
                if (statSize > 0L) statSize else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
