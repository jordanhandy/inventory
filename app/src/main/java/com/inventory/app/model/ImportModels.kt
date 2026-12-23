package com.inventory.app.model

enum class ImportFormat {
    HOMEBOX_CSV,
    HOMEBOX_SQLITE_BACKUP,
    HOMEBOX_EXPORT,
}

enum class ConflictMode {
    SKIP,
    UPDATE,
}

data class ImportRowWarning(
    val rowNumber: Int,
    val field: String? = null,
    val message: String,
)

data class ImportPreview(
    val importToken: String,
    val format: ImportFormat,
    val locationsToCreate: Int,
    val labelsToCreate: Int,
    val itemsToCreate: Int,
    val itemsExisting: Int,
    val attachmentsToImport: Int,
    val warnings: List<ImportRowWarning> = emptyList(),
)

data class ImportReport(
    val format: ImportFormat,
    val conflictMode: ConflictMode,
    val locationsCreated: Int,
    val labelsCreated: Int,
    val itemsCreated: Int,
    val itemsUpdated: Int,
    val itemsSkipped: Int,
    val attachmentsImported: Int,
    val errors: List<ImportRowWarning> = emptyList(),
)
