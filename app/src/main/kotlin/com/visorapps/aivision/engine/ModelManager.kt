package com.visorapps.aivision.engine

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.visorapps.aivision.domain.AppSettingsStore
import com.visorapps.aivision.domain.ModelFileEntry
import com.visorapps.aivision.domain.ModelPreset
import com.visorapps.aivision.domain.TransferState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import kotlin.coroutines.coroutineContext

/**
 * Manages local `.litertlm` model files stored privately in `context.filesDir/models/`.
 * Supports Storage Access Framework imports, direct/resumable HTTPS downloads with optional
 * Hugging Face Bearer auth (never logged or persisted), and atomic `.tmp` -> `.litertlm` commits.
 */
class ModelManager(
    context: Context,
    private val settingsStore: AppSettingsStore,
    private val liteRtLmEngine: LiteRtLmEngine,
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val modelsDir = File(appContext.filesDir, MODELS_DIR_NAME).apply { mkdirs() }
    private val transferScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val transferLock = Any()
    private var activeTransferJob: Job? = null

    private val _installedModels = MutableStateFlow<List<ModelFileEntry>>(emptyList())
    val installedModels: StateFlow<List<ModelFileEntry>> = _installedModels.asStateFlow()

    private val _transferState = MutableStateFlow<TransferState>(TransferState.Idle)
    val transferState: StateFlow<TransferState> = _transferState.asStateFlow()

    val presets: List<ModelPreset> = CURATED_PRESETS

    fun modelFileFor(fileName: String): File {
        val safeName = sanitizeFileName(fileName)
        return File(modelsDir, safeName)
    }

    suspend fun refreshInstalledModels(): List<ModelFileEntry> = withContext(Dispatchers.IO) {
        if (!modelsDir.exists()) modelsDir.mkdirs()
        val files = modelsDir.listFiles()
            .orEmpty()
            .filter { it.isFile && it.name.endsWith(MODEL_EXT, ignoreCase = true) && it.length() > 0L }
            .sortedBy { it.name.lowercase() }

        val entries = files.map { file ->
            val (vision, maxCtx) = liteRtLmEngine.probeModelMetadata(file)
            ModelFileEntry(
                fileName = file.name,
                sizeBytes = file.length(),
                supportsVision = vision,
                maxContextTokens = maxCtx,
            )
        }
        _installedModels.value = entries
        entries
    }

    suspend fun autoLoadSavedModel() {
        val models = refreshInstalledModels()
        if (liteRtLmEngine.isReady) return

        val savedName = settingsStore.current.activeModelFileName
        val target = models.firstOrNull { it.fileName == savedName }
            ?: models.singleOrNull()
            ?: return

        settingsStore.setActiveModelFileName(target.fileName)
        liteRtLmEngine.loadModel(modelFileFor(target.fileName), settingsStore.current.preferredBackend)
    }

    suspend fun activateModel(fileName: String): Result<Unit> {
        val file = modelFileFor(fileName)
        if (!file.exists()) {
            refreshInstalledModels()
            return Result.failure(IllegalArgumentException("Model file does not exist: $fileName"))
        }
        settingsStore.setActiveModelFileName(file.name)
        return liteRtLmEngine.loadModel(file, settingsStore.current.preferredBackend)
    }

    suspend fun reloadActiveModelWithCurrentBackend() {
        val activeName = settingsStore.current.activeModelFileName ?: liteRtLmEngine.loadedModelName ?: return
        val file = modelFileFor(activeName)
        if (file.exists()) {
            liteRtLmEngine.loadModel(file, settingsStore.current.preferredBackend)
        }
    }

    suspend fun unloadActiveModel() {
        liteRtLmEngine.unloadModel()
    }

    suspend fun deleteModel(fileName: String): Boolean = withContext(Dispatchers.IO) {
        val file = modelFileFor(fileName)
        if (liteRtLmEngine.loadedModelName == file.name) {
            liteRtLmEngine.unloadModel()
        }
        if (settingsStore.current.activeModelFileName == file.name) {
            settingsStore.setActiveModelFileName(null)
        }
        val deleted = if (file.exists()) file.delete() else false
        val tmpFile = File(modelsDir, "${file.name}$TMP_EXT")
        if (tmpFile.exists()) tmpFile.delete()
        refreshInstalledModels()
        deleted
    }

    fun startImportFromUri(uri: Uri) {
        synchronized(transferLock) {
            if (activeTransferJob?.isActive == true) return
            activeTransferJob = transferScope.launch {
                runImport(uri)
            }
        }
    }

    fun startDownloadFromUrl(
        url: String,
        preferredFileName: String? = null,
        bearerToken: String? = null,
    ) {
        val cleanUrl = url.trim()
        if (cleanUrl.isEmpty()) {
            _transferState.value = TransferState.Error("URL is empty")
            return
        }
        synchronized(transferLock) {
            if (activeTransferJob?.isActive == true) return
            activeTransferJob = transferScope.launch {
                runDownload(cleanUrl, preferredFileName, bearerToken?.trim()?.takeIf { it.isNotEmpty() })
            }
        }
    }

    fun cancelActiveTransfer() {
        val job = synchronized(transferLock) {
            activeTransferJob.also { activeTransferJob = null }
        }
        job?.cancel()
        _transferState.value = TransferState.Idle
    }

    fun clearTransferError() {
        if (_transferState.value is TransferState.Error) {
            _transferState.value = TransferState.Idle
        }
    }

    private suspend fun runImport(uri: Uri) {
        var tmpFile: File? = null
        try {
            val (displayName, totalBytes) = queryDocumentMeta(uri)
            val finalName = sanitizeFileName(displayName ?: "imported_model$MODEL_EXT")
            val destFile = File(modelsDir, finalName)
            tmpFile = File(modelsDir, "$finalName$TMP_EXT")
            if (tmpFile.exists()) tmpFile.delete()

            _transferState.value = TransferState.Importing(finalName, 0L, totalBytes)

            val input = appContext.contentResolver.openInputStream(uri)
                ?: throw IOException("Unable to open selected document")

            var copied = 0L
            var lastReportBytes = 0L
            input.use { src ->
                FileOutputStream(tmpFile).use { dst ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = src.read(buffer)
                        if (read < 0) break
                        dst.write(buffer, 0, read)
                        copied += read
                        if (copied - lastReportBytes >= PROGRESS_STEP_BYTES) {
                            lastReportBytes = copied
                            _transferState.value = TransferState.Importing(finalName, copied, totalBytes)
                        }
                    }
                    dst.flush()
                    dst.fd.sync()
                }
            }

            if (copied <= 0L) {
                throw IOException("Selected file is empty")
            }

            atomicMove(tmpFile, destFile)
            tmpFile = null
            _transferState.value = TransferState.Idle
            refreshInstalledModels()
            activateModel(destFile.name)
        } catch (e: CancellationException) {
            tmpFile?.delete()
            _transferState.value = TransferState.Idle
            throw e
        } catch (e: Exception) {
            tmpFile?.delete()
            Log.w(TAG, "SAF import failed: ${e.javaClass.simpleName}: ${e.message}")
            _transferState.value = TransferState.Error(e.message ?: "Import failed")
        }
    }

    private suspend fun runDownload(
        rawUrl: String,
        preferredFileName: String?,
        bearerToken: String?,
    ) {
        var tmpFile: File? = null
        var keepPartialOnFailure = false
        try {
            val parsedUri = URI(rawUrl)
            val scheme = parsedUri.scheme?.lowercase()
            val host = parsedUri.host?.lowercase().orEmpty()
            val isAllowedScheme = scheme == "https" ||
                (scheme == "http" && (host == "127.0.0.1" || host == "localhost"))
            if (!isAllowedScheme || host.isEmpty()) {
                throw IllegalArgumentException("Only HTTPS download URLs are permitted")
            }

            val derivedName = preferredFileName
                ?: parsedUri.path.substringAfterLast('/').takeIf { it.isNotBlank() }
                ?: "downloaded_model$MODEL_EXT"
            val finalName = sanitizeFileName(derivedName)
            val destFile = File(modelsDir, finalName)
            tmpFile = File(modelsDir, "$finalName$TMP_EXT")

            val existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L
            _transferState.value = TransferState.Downloading(finalName, existingBytes, null)

            val connection = openFollowingRedirects(
                initialUrl = rawUrl,
                bearerToken = bearerToken,
                resumeFromBytes = existingBytes,
            )

            try {
                val code = connection.responseCode
                if (code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN) {
                    throw IOException("HTTP $code — model repository requires a valid Bearer token or license acceptance.")
                }
                if (code !in 200..299) {
                    throw IOException("HTTP $code ${connection.responseMessage.orEmpty()}".trim())
                }

                val isResuming = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
                if (!isResuming && tmpFile.exists()) {
                    tmpFile.delete()
                }

                val contentLength = connection.contentLengthLong.takeIf { it > 0L }
                val totalBytes = if (isResuming && contentLength != null) {
                    existingBytes + contentLength
                } else {
                    contentLength
                }

                var downloaded = if (isResuming) existingBytes else 0L
                var lastReportBytes = downloaded
                _transferState.value = TransferState.Downloading(finalName, downloaded, totalBytes)

                keepPartialOnFailure = true
                connection.inputStream.use { src ->
                    FileOutputStream(tmpFile, isResuming).use { dst ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = src.read(buffer)
                            if (read < 0) break
                            dst.write(buffer, 0, read)
                            downloaded += read
                            if (downloaded - lastReportBytes >= PROGRESS_STEP_BYTES) {
                                lastReportBytes = downloaded
                                _transferState.value = TransferState.Downloading(finalName, downloaded, totalBytes)
                            }
                        }
                        dst.flush()
                        dst.fd.sync()
                    }
                }

                if (downloaded <= 0L) {
                    throw IOException("Downloaded file is empty")
                }

                keepPartialOnFailure = false
                atomicMove(tmpFile, destFile)
                tmpFile = null
                _transferState.value = TransferState.Idle
                refreshInstalledModels()
                if (!liteRtLmEngine.isReady) {
                    activateModel(destFile.name)
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            tmpFile?.delete()
            _transferState.value = TransferState.Idle
            throw e
        } catch (e: Exception) {
            if (!keepPartialOnFailure) {
                tmpFile?.delete()
            }
            Log.w(TAG, "Model download failed: ${e.javaClass.simpleName}")
            _transferState.value = TransferState.Error(e.message ?: "Download failed")
        }
    }

    /**
     * Follows redirects manually so the optional Bearer token is NEVER forwarded to a different host
     * (e.g., Hugging Face CDN / S3 pre-signed URLs reject foreign Authorization headers).
     */
    private fun openFollowingRedirects(
        initialUrl: String,
        bearerToken: String?,
        resumeFromBytes: Long,
    ): HttpURLConnection {
        val originHost = URI(initialUrl).host?.lowercase()
        var currentUrl = initialUrl
        repeat(MAX_REDIRECTS) {
            val uriObj = URI(currentUrl)
            val urlObj = uriObj.toURL()
            val conn = (urlObj.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("User-Agent", "VisorAiVision/1.0")
                if (bearerToken != null && urlObj.host.equals(originHost, ignoreCase = true)) {
                    setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                if (resumeFromBytes > 0L) {
                    setRequestProperty("Range", "bytes=$resumeFromBytes-")
                }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect without Location header (HTTP $code)")
                }
                val resolved = uriObj.resolve(location).toString()
                val resolvedScheme = URI(resolved).scheme?.lowercase()
                if (resolvedScheme != "https" && resolvedScheme != "http") {
                    throw IOException("Blocked redirect to unsupported scheme")
                }
                currentUrl = resolved
            } else {
                return conn
            }
        }
        throw IOException("Too many HTTP redirects")
    }

    private fun queryDocumentMeta(uri: Uri): Pair<String?, Long?> {
        var name: String? = null
        var size: Long? = null
        runCatching {
            appContext.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx).takeIf { it > 0L }
                }
            }
        }
        return name to size
    }

    private fun atomicMove(src: File, dst: File) {
        if (dst.exists() && !dst.delete()) {
            throw IOException("Could not replace existing file ${dst.name}")
        }
        if (!src.renameTo(dst)) {
            src.copyTo(dst, overwrite = true)
            src.delete()
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('_')
            .ifEmpty { "model" }
        return if (base.endsWith(MODEL_EXT, ignoreCase = true)) base else "$base$MODEL_EXT"
    }

    override fun close() {
        cancelActiveTransfer()
        transferScope.cancel()
    }

    companion object {
        private const val TAG = "ModelManager"
        private const val MODELS_DIR_NAME = "models"
        private const val MODEL_EXT = ".litertlm"
        private const val TMP_EXT = ".tmp"
        private const val COPY_BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_STEP_BYTES = 512 * 1024
        private const val MAX_REDIRECTS = 8
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 30_000

        val CURATED_PRESETS: List<ModelPreset> = listOf(
            ModelPreset(
                id = "gemma4-e2b",
                displayName = "Gemma 4 E2B IT (Multimodal)",
                fileName = "gemma-4-E2B-it.litertlm",
                url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
                approximateSizeLabel = "~2.6 GB",
                supportsVision = true,
                requiresHfToken = false,
            ),
            ModelPreset(
                id = "qwen25-1.5b",
                displayName = "Qwen2.5 1.5B Instruct (Q8)",
                fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                url = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                approximateSizeLabel = "~1.6 GB",
                supportsVision = false,
                requiresHfToken = false,
            ),
            ModelPreset(
                id = "gemma3-1b",
                displayName = "Gemma 3 1B IT (Q4 Fast)",
                fileName = "Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.litertlm",
                url = "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/Gemma3-1B-IT_multi-prefill-seq_q4_ekv2048.litertlm",
                approximateSizeLabel = "~580 MB",
                supportsVision = false,
                requiresHfToken = true,
            ),
            ModelPreset(
                id = "gemma3n-e2b",
                displayName = "Gemma 3n E2B IT (int4 Vision)",
                fileName = "gemma-3n-E2B-it-int4.litertlm",
                url = "https://huggingface.co/google/gemma-3n-E2B-it-litert-lm/resolve/main/gemma-3n-E2B-it-int4.litertlm",
                approximateSizeLabel = "~3.1 GB",
                supportsVision = true,
                requiresHfToken = true,
            ),
        )
    }
}
