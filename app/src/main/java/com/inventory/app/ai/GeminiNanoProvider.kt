package com.inventory.app.ai

import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.inventory.app.ai.AiException.Reason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map

/** Thin wrapper over ML Kit. The model lives in Android's AICore, not in this app. */
class GeminiNanoProvider : OnDeviceProvider {
    override val id = "nano"
    override val displayName = "Gemini Nano"

    // Checked on a Galaxy Z Fold7 (Android 17): ten questions with 8,770 random characters. This app, AICore and Private
    // Compute Services sent 0 bytes, and Play services sent no more than when idle. ML Kit's terms still allow diagnostics.
    override val privacy = "On-device, Google may collect usage diagnostics"
    override val maxPromptTokens = 2_800

    private val model: GenerativeModel by lazy { Generation.getClient() }

    override suspend fun availability(): Availability = try {
        when (model.checkStatus()) {
            FeatureStatus.AVAILABLE -> Availability.Ready
            FeatureStatus.DOWNLOADABLE -> Availability.Downloadable
            FeatureStatus.DOWNLOADING -> Availability.Unavailable("The model is still downloading")
            else -> Availability.Unavailable("This phone does not support it")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Availability.Unavailable("This phone does not support it")
    }

    /** Asks Android to fetch the model and waits for it. */
    suspend fun download() {
        val end = model.download().first { it is DownloadStatus.DownloadCompleted || it is DownloadStatus.DownloadFailed }
        if (end is DownloadStatus.DownloadFailed) throw AiException(Reason.FAILED, "Gemini Nano could not be downloaded. Try again later.")
    }

    override fun generate(prompt: PlainPrompt): Flow<String> = flow {
        emitAll(model.generateContentStream(prompt.system + "\n\n" + prompt.user).map { it.candidates.firstOrNull()?.text.orEmpty() })
    }.catch { throw if (it is GenAiException) it.explained() else it }

    private fun GenAiException.explained() = when (errorCode) {
        GenAiException.ErrorCode.BUSY -> AiException(Reason.BUSY, "Gemini Nano is busy. Try again in a moment.")
        GenAiException.ErrorCode.PER_APP_BATTERY_USE_QUOTA_EXCEEDED ->
            AiException(Reason.RATE_LIMITED, "Android has paused Gemini Nano for this app to save battery. Try again later.")
        GenAiException.ErrorCode.BACKGROUND_USE_BLOCKED ->
            AiException(Reason.BUSY, "Gemini Nano works only while the Inventory app is open on the phone")
        GenAiException.ErrorCode.REQUEST_TOO_LARGE -> AiException(Reason.TOO_LARGE, "The question and its items are too long for Gemini Nano")
        else -> AiException(Reason.FAILED, "Gemini Nano could not answer. Try again.")
    }
}
