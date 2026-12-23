package com.inventory.app.server

import com.inventory.app.sync.SyncEngine
import com.inventory.app.sync.SyncResult
import com.inventory.app.sync.SyncSettingsStore
import io.ktor.http.HttpStatusCode
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.net.URI

/** A sync runs in [scope], so it goes on when the browser or the server stops. */
class LanSync(val engine: SyncEngine, val settings: SyncSettingsStore, val scope: CoroutineScope)

@Serializable
data class SyncStatusDto(val configured: Boolean, val host: String?, val running: Boolean, val last: SyncResult?)

private suspend fun LanSync.status(): SyncStatusDto {
    val url = settings.settings().url
    return SyncStatusDto(url != null, url?.let { URI(it).host }, engine.running.value, settings.lastResult())
}

/** Setup, recovery and replacing the mirror are possible only on the phone. */
internal fun Route.syncRoutes(sync: LanSync) {
    route("/sync") {
        get("/status") { call.respond(sync.status()) }

        post("/now") {
            val status = sync.status()
            when {
                !status.configured ->
                    call.respond(HttpStatusCode.UnprocessableEntity, ApiErrorResponse("Set up Web Sync in the Android app first", "not_configured"))
                status.running -> call.respond(HttpStatusCode.Conflict, ApiErrorResponse("A sync is already running", "busy"))
                else -> {
                    sync.scope.launch {
                        try {
                            sync.engine.sync()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // The engine has recorded it for the status.
                        }
                    }
                    call.respond(HttpStatusCode.Accepted, status.copy(running = true))
                }
            }
        }
    }
}
