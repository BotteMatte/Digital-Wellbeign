package com.example.digitalwellbeign.data.parser

import com.example.digitalwellbeign.data.local.UserInterestEntity

/**
 * Non-PII stage-level telemetry for GDPR archive import performance verification.
 */
data class ImportTelemetry(
    val compressedSizeBytes: Long,
    val stageCopyMs: Long,
    val entryLookupMs: Long,
    val parseMs: Long,
    val compactorMs: Long,
    val totalMs: Long,
    val matchedEntries: Int,
    val skippedEntries: Int,
    val failedEntries: Int,
    val decompressedBytesRead: Long
)

/**
 * Typed outcome of an Instagram GDPR ZIP import operation.
 */
sealed interface GdprImportResult {
    data class Success(
        val interests: List<UserInterestEntity>,
        val telemetry: ImportTelemetry
    ) : GdprImportResult

    data class ArchiveTooLarge(
        val sizeBytes: Long?,
        val limitBytes: Long
    ) : GdprImportResult

    data class UnsupportedOrEmptyArchive(
        val hasHtmlEntries: Boolean
    ) : GdprImportResult

    data class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long
    ) : GdprImportResult

    data class CorruptArchive(
        val message: String
    ) : GdprImportResult

    data class ReadError(
        val message: String
    ) : GdprImportResult
}
