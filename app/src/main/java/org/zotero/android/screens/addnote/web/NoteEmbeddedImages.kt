package org.zotero.android.screens.addnote.web

import android.util.Base64
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.zotero.android.architecture.Defaults
import org.zotero.android.architecture.coroutines.Dispatchers
import org.zotero.android.attachmentdownloader.AttachmentDownloader
import org.zotero.android.attachmentdownloader.AttachmentDownloaderEventStream
import org.zotero.android.database.DbWrapperMain
import org.zotero.android.database.objects.Attachment
import org.zotero.android.database.objects.ItemTypes
import org.zotero.android.database.requests.CreateAttachmentsDbRequest
import org.zotero.android.database.requests.ReadItemDbRequest
import org.zotero.android.files.FileStore
import org.zotero.android.sync.AttachmentCreator
import org.zotero.android.sync.KeyGenerator
import org.zotero.android.sync.LibraryIdentifier
import org.zotero.android.sync.SchemaController
import timber.log.Timber
import java.io.File
import javax.inject.Inject

internal data class ImportedImage(val nodeId: String, val attachmentKey: String)

@ViewModelScoped
internal class NoteEmbeddedImages @Inject constructor(
    private val dispatchers: Dispatchers,
    private val dbWrapperMain: DbWrapperMain,
    private val fileStore: FileStore,
    private val schemaController: SchemaController,
    private val defaults: Defaults,
    private val attachmentDownloader: AttachmentDownloader,
    private val attachmentDownloaderEventStream: AttachmentDownloaderEventStream,
    private val createAttachmentsDbRequestFactory: CreateAttachmentsDbRequest.Factory,
) {
    suspend fun loadDataUrl(libraryId: LibraryIdentifier, attachmentKey: String, noteKey: String): String? =
        withContext(dispatchers.io) {
            val attachment = readAttachment(libraryId = libraryId, key = attachmentKey)
            if (attachment == null) {
                Timber.w("NoteEmbeddedImages: image $attachmentKey is not an attachment")
                return@withContext null
            }
            val fileType = attachment.type as? Attachment.Kind.file
            if (fileType == null) {
                Timber.w("NoteEmbeddedImages: image $attachmentKey is not a file")
                return@withContext null
            }

            val file = fileStore.attachmentFile(libraryId = libraryId, key = attachmentKey, filename = fileType.filename)
            if (!file.exists() && !download(attachment = attachment, parentKey = noteKey)) {
                Timber.w("NoteEmbeddedImages: image $attachmentKey could not be downloaded")
                return@withContext null
            }
            if (!file.exists()) {
                Timber.w("NoteEmbeddedImages: file of image $attachmentKey is missing")
                return@withContext null
            }
            try {
                val base64Data = Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                EmbeddedImageSource(mimeType = fileType.contentType, base64Data = base64Data).toDataUrl()
            } catch (e: Exception) {
                Timber.e(e, "NoteEmbeddedImages: can't read image $attachmentKey")
                null
            }
        }

    suspend fun download(attachment: Attachment, parentKey: String?): Boolean = coroutineScope {
        val update = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) {
                attachmentDownloaderEventStream.flow().first {
                    it.key == attachment.key
                            && it.libraryId == attachment.libraryId
                            && it.kind !is AttachmentDownloader.Update.Kind.progress
                }
            }
        }
        attachmentDownloader.downloadIfNeeded(attachment = attachment, parentKey = parentKey)
        update.await()?.kind is AttachmentDownloader.Update.Kind.ready
    }

    suspend fun import(
        libraryId: LibraryIdentifier,
        noteKey: String,
        images: List<NoteEditorMessage.ImportImages.ImageToImport>
    ): List<ImportedImage> = withContext(dispatchers.io) {
        val toCreate = mutableListOf<Pair<String, Attachment>>()
        for (image in images) {
            val source = EmbeddedImageSource.parse(image.src) ?: continue
            val bytes = try {
                Base64.decode(source.base64Data, Base64.DEFAULT)
            } catch (e: IllegalArgumentException) {
                continue
            }

            val key = KeyGenerator.newKey()
            val file = fileStore.attachmentFile(libraryId = libraryId, key = key, filename = IMAGE_FILENAME)
            try {
                file.writeBytes(bytes)
            } catch (e: Exception) {
                Timber.e(e, "NoteEmbeddedImages: can't write image file")
                continue
            }

            val attachment = Attachment(
                type = Attachment.Kind.file(
                    filename = IMAGE_FILENAME,
                    contentType = source.mimeType,
                    location = Attachment.FileLocation.local,
                    linkType = Attachment.FileLinkType.embeddedImage,
                ),
                title = IMAGE_FILENAME,
                key = key,
                libraryId = libraryId,
            )
            toCreate.add(image.nodeId to attachment)
        }
        if (toCreate.isEmpty()) {
            return@withContext emptyList()
        }

        val request = createAttachmentsDbRequestFactory.create(
            attachments = toCreate.map { it.second },
            parentKey = noteKey,
            localizedType = schemaController.localizedItemType(ItemTypes.attachment) ?: ItemTypes.attachment,
            collections = emptySet(),
        )
        val failedKeys = try {
            dbWrapperMain.realmDbStorage.perform(request = request, invalidateRealm = true).map { it.first }.toSet()
        } catch (e: Exception) {
            Timber.e(e, "NoteEmbeddedImages: can't create embedded images")
            toCreate.map { it.second.key }.toSet()
        }

        toCreate.filter { it.second.key in failedKeys }.forEach { deleteFiles(libraryId = libraryId, key = it.second.key) }
        toCreate
            .filter { it.second.key !in failedKeys }
            .map { ImportedImage(nodeId = it.first, attachmentKey = it.second.key) }
    }

    private fun readAttachment(libraryId: LibraryIdentifier, key: String): Attachment? {
        return try {
            val item = dbWrapperMain.realmDbStorage.perform(
                request = ReadItemDbRequest(libraryId = libraryId, key = key),
                refreshRealm = true
            )
            AttachmentCreator.attachment(
                item = item,
                fileStorage = fileStore,
                isForceRemote = false,
                urlDetector = null,
                defaults = defaults,
            )
        } catch (e: Exception) {
            Timber.e(e, "NoteEmbeddedImages: can't read attachment $key")
            null
        }
    }

    private fun deleteFiles(libraryId: LibraryIdentifier, key: String) {
        try {
            File(fileStore.attachmentDirectory(libraryId = libraryId, key = key).absolutePath).deleteRecursively()
        } catch (e: Exception) {
            Timber.e(e, "NoteEmbeddedImages: can't delete image files of $key")
        }
    }

    private companion object {
        const val IMAGE_FILENAME = "image"
        const val DOWNLOAD_TIMEOUT_MS = 60_000L
    }
}