package com.inventory.app.server

import com.inventory.app.backup.BackupEngine
import com.inventory.app.backup.BackupException
import com.inventory.app.backup.BackupLastResult
import com.inventory.app.backup.BackupManifest
import com.inventory.app.backup.BackupSettingsStore
import com.inventory.app.backup.copyInterruptibly
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.jvm.javaio.toOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class LanBackups(val engine: BackupEngine, val settings: BackupSettingsStore)

@Serializable
data class BackupStatusDto(
    val enabled: Boolean, val frequency: String, val chargingOnly: Boolean,
    val retentionCount: Int, val encrypted: Boolean, val destinations: Int,
    /** How many destinations failed their last backup. */
    val failed: Int,
    /** The newest result of any destination. */
    val last: BackupLastResult?,
)

@Serializable
data class BackupRestoreResponse(val restored: Boolean, val createdAt: Long, val missingFiles: Int)

internal fun BackupException.httpStatus(): HttpStatusCode = when (reason) {
    BackupException.Reason.BUSY -> HttpStatusCode.Conflict
    BackupException.Reason.LOW_STORAGE -> HttpStatusCode.InsufficientStorage
    else -> HttpStatusCode.UnprocessableEntity
}

/** Cuts the connection when writing fails, so the browser reports a failed download instead of a short file. */
private class AbortingDownload(private val write: suspend (OutputStream) -> Unit) : OutgoingContent.WriteChannelContent() {
    override val contentType = ContentType.Application.OctetStream

    override suspend fun writeTo(channel: ByteWriteChannel) {
        try {
            write(channel.toOutputStream())
            channel.flush()
        } catch (e: Throwable) {
            channel.cancel(e)
            throw e
        }
    }
}

internal fun Route.backupRoutes(backups: LanBackups, clock: () -> Long, onRestored: (ApplicationCall) -> Unit) {
    route("/backups") {
        get("/status") {
            val s = backups.settings.settings()
            val results = s.destinations.mapNotNull { backups.settings.lastResult(it.id) }
            call.respond(
                BackupStatusDto(
                    s.enabled, s.frequency.name, s.chargingOnly, s.retentionCount,
                    s.encrypt, s.destinations.size, results.count { !it.success }, results.maxByOrNull { it.at },
                ),
            )
        }

        post("/export") {
            val passphrase = call.receiveParameters()["passphrase"]?.takeIf { it.isNotEmpty() }?.toCharArray()
            val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(clock()))
            val extension = if (passphrase != null) "invbackup" else "zip"
            // The sink runs after the snapshot succeeds, so earlier failures still produce a normal error response.
            backups.engine.export(passphrase) { _, write ->
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"inventory-$stamp.$extension\"")
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(AbortingDownload(write))
            }
        }

        post("/restore") {
            var confirmed = false
            var passphrase: CharArray? = null
            var manifest: BackupManifest? = null
            var failure: Exception? = null
            call.receiveMultipart(formFieldLimit = MULTIPART_PART_LIMIT).forEachPart { part ->
                try {
                    when (part) {
                        is PartData.FormItem -> when (part.name) {
                            "confirm" -> confirmed = part.value == "true"
                            "passphrase" -> passphrase = part.value.takeIf { it.isNotEmpty() }?.toCharArray()
                        }
                        is PartData.FileItem -> if (manifest == null && failure == null) {
                            val upload = part.provider().toInputStream()
                            try {
                                require(confirmed) { "Send confirm=true before the file to replace the inventory" }
                                manifest = backups.engine.restore(upload, passphrase)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                failure = e
                            }
                            // Stopping mid-upload makes Ktor replace the real error with its own, so read to the end.
                            runInterruptible(Dispatchers.IO) { upload.copyInterruptibly { _, _ -> } }
                        }
                        else -> Unit
                    }
                } finally {
                    part.dispose()
                }
            }
            failure?.let { throw it }
            val done = manifest ?: throw IllegalArgumentException("Multipart file part is required")
            onRestored(call)
            call.respond(BackupRestoreResponse(true, done.createdAt, done.missingBlobs.size))
        }
    }
}
