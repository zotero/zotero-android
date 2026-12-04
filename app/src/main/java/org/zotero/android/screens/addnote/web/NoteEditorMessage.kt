package org.zotero.android.screens.addnote.web

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.zotero.android.translator.data.WebPortResponse

internal sealed class NoteEditorMessage {
    object Initialized : NoteEditorMessage()

    object EditorStarted : NoteEditorMessage()

    data class Update(val value: String?) : NoteEditorMessage()

    data class Subscribe(val id: String, val type: String, val attachmentKey: String?) : NoteEditorMessage()

    data class Unsubscribe(val id: String) : NoteEditorMessage()

    data class ImportImages(val images: List<ImageToImport>) : NoteEditorMessage() {
        data class ImageToImport(val nodeId: String, val src: String)
    }

    data class Log(val text: String) : NoteEditorMessage()

    data class Unknown(val action: String?) : NoteEditorMessage()

    companion object {
        private const val MESSAGE_HANDLER = "messageHandler"
        private const val LOG_HANDLER = "logHandler"

        fun parse(gson: Gson, data: String): NoteEditorMessage {
            return try {
                val response = gson.fromJson(data, WebPortResponse::class.java)
                val message = response.message
                when (response.handlerName) {
                    LOG_HANDLER -> Log(if (message.isJsonPrimitive) message.asString else message.toString())
                    MESSAGE_HANDLER -> parseAction(message.asJsonObject)
                    else -> Unknown(action = null)
                }
            } catch (e: Exception) {
                Unknown(action = null)
            }
        }

        private fun parseAction(body: JsonObject): NoteEditorMessage {
            val action = body.stringOrNull("action")
            val parsed = when (action) {
                "initialized" -> Initialized
                "readerInitialized" -> EditorStarted
                "update" -> Update(value = body.stringOrNull("value"))
                "subscribe" -> parseSubscribe(body)
                "unsubscribe" -> body.stringOrNull("id")?.let { Unsubscribe(id = it) }
                "importImages" -> parseImportImages(body)
                else -> null
            }
            return parsed ?: Unknown(action)
        }

        private fun parseSubscribe(body: JsonObject): NoteEditorMessage? {
            val subscription = body.objectOrNull("subscription") ?: return null
            val id = subscription.stringOrNull("id") ?: return null
            val type = subscription.stringOrNull("type") ?: return null
            val attachmentKey = subscription.objectOrNull("data")?.stringOrNull("attachmentKey")
            return Subscribe(id = id, type = type, attachmentKey = attachmentKey)
        }

        private fun parseImportImages(body: JsonObject): NoteEditorMessage? {
            val rawImages = body.get("images")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
            val images = rawImages.mapNotNull { element ->
                val image = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val nodeId = image.stringOrNull("nodeID") ?: return@mapNotNull null
                val src = image.stringOrNull("src") ?: return@mapNotNull null
                ImportImages.ImageToImport(nodeId = nodeId, src = src)
            }
            return ImportImages(images = images)
        }

        private fun JsonObject.stringOrNull(name: String): String? {
            val element = get(name) ?: return null
            return if (element.isJsonPrimitive) element.asString else null
        }

        private fun JsonObject.objectOrNull(name: String): JsonObject? {
            val element = get(name) ?: return null
            return if (element.isJsonObject) element.asJsonObject else null
        }
    }
}