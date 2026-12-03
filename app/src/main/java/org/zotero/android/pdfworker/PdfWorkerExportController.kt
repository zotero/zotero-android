package org.zotero.android.pdfworker

import android.content.Context
import android.util.Base64
import android.webkit.WebMessage
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.zotero.android.BuildConfig
import org.zotero.android.architecture.coroutines.Dispatchers
import org.zotero.android.files.FileStore
import org.zotero.android.pdfworker.web.PdfWorkerWebViewHandler
import org.zotero.android.translator.data.WebPortResponse
import timber.log.Timber
import java.io.File
import java.util.UUID
import javax.inject.Inject

class PdfWorkerExportController @Inject constructor(
    private val context: Context,
    private val dispatchers: Dispatchers,
    private val gson: Gson,
    private val fileStore: FileStore,
) {
    class ExportException(message: String) : Exception(message)

    private companion object {
        const val EXPORT_TIMEOUT_MS = 3 * 60 * 1000L
    }

    suspend fun exportWithAnnotations(file: File, annotationsJson: String): File {
        val bytes = withTimeout(EXPORT_TIMEOUT_MS) { runWorker(file, annotationsJson) }
        return withContext(dispatchers.io) {
            val directory = fileStore.pdfExportDirectory()
            directory.listFiles()?.forEach { it.deleteRecursively() }
            val result = File(directory, file.name)
            result.writeBytes(bytes)
            result
        }
    }

    private suspend fun runWorker(file: File, annotationsJson: String): ByteArray {
        val handler = PdfWorkerWebViewHandler(dispatchers = dispatchers, context = context)
        val pageLoaded = CompletableDeferred<Unit>()
        val result = CompletableDeferred<ByteArray>()
        val requestId = UUID.randomUUID().toString()
        val chunks = HashMap<Int, String>()

        fun receive(message: WebMessage) {
            try {
                val decoded: WebPortResponse = gson.fromJson(
                    message.data,
                    object : TypeToken<WebPortResponse>() {}.type
                )
                val body = decoded.message
                when (decoded.handlerName) {
                    "exportChunk" -> {
                        val obj = body.asJsonObject
                        if (obj["requestId"].asString == requestId) {
                            chunks[obj["index"].asInt] = obj["bytes"].asString
                        }
                    }

                    "exportResult" -> {
                        val obj = body.asJsonObject
                        if (obj["requestId"].asString == requestId) {
                            val count = obj["chunkCount"].asInt
                            val output = java.io.ByteArrayOutputStream()
                            for (i in 0 until count) {
                                val chunk = chunks[i]
                                    ?: throw ExportException("Missing chunk $i of $count")
                                output.write(Base64.decode(chunk, Base64.DEFAULT))
                            }
                            result.complete(output.toByteArray())
                        }
                    }

                    "exportError" -> {
                        val obj = body.asJsonObject
                        if (obj["requestId"].asString == requestId) {
                            result.completeExceptionally(
                                ExportException(obj["message"]?.asString ?: "Failed to export PDF")
                            )
                        }
                    }

                    "logHandler" -> {
                        Timber.d("JSLOG(pdf-worker export): $body")
                    }
                }
            } catch (e: Exception) {
                result.completeExceptionally(e)
            }
        }

        try {
            val indexHtml = File(fileStore.pdfWorkerDirectory(), "index.html")
            handler.load(
                url = "file://" + indexHtml.absolutePath,
                onWebViewLoadPage = { pageLoaded.complete(Unit) },
                processWebViewResponses = ::receive,
            )
            pageLoaded.await()
            val script = "javascript:exportPdf(${BuildConfig.DEBUG}, " +
                    "${gson.toJson(requestId)}, " +
                    "${gson.toJson("file://" + file.absolutePath)}, " +
                    "${gson.toJson(annotationsJson)})"
            handler.evaluateJavascript(script) {}
            return result.await()
        } finally {
            handler.destroy()
        }
    }
}