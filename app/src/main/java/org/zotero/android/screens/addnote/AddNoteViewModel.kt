package org.zotero.android.screens.addnote

import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.zotero.android.architecture.BaseViewModel2
import org.zotero.android.architecture.Defaults
import org.zotero.android.architecture.ScreenArguments
import org.zotero.android.architecture.ViewEffect
import org.zotero.android.architecture.ViewState
import org.zotero.android.architecture.coroutines.Dispatchers
import org.zotero.android.architecture.navigation.ARG_ADD_OR_EDIT_NOTE
import org.zotero.android.architecture.navigation.NavigationParamsMarshaller
import org.zotero.android.architecture.require
import org.zotero.android.database.DbWrapperMain
import org.zotero.android.database.objects.Attachment
import org.zotero.android.database.objects.ItemTypes
import org.zotero.android.database.requests.CreateNoteDbRequest
import org.zotero.android.database.requests.EditNoteDbRequest
import org.zotero.android.database.requests.ReadItemDbRequest
import org.zotero.android.database.requests.ReadLibraryDbRequest
import org.zotero.android.database.requests.ReadNoteDbRequest
import org.zotero.android.files.FileStore
import org.zotero.android.loaders.noteeditor.NoteEditorLoader
import org.zotero.android.screens.addnote.data.AddOrEditNoteArgs
import org.zotero.android.screens.addnote.data.NoteSavedAction
import org.zotero.android.screens.addnote.web.CitationReference
import org.zotero.android.screens.addnote.web.NoteEditorMessage
import org.zotero.android.screens.addnote.web.NoteEditorStartOptions
import org.zotero.android.screens.addnote.web.NoteEditorWebViewHandler
import org.zotero.android.screens.addnote.web.NoteEmbeddedImages
import org.zotero.android.screens.addnote.web.ZoteroUriConverter
import org.zotero.android.screens.itemdetails.data.DetailType
import org.zotero.android.screens.itemdetails.data.ItemDetailsArgs
import org.zotero.android.screens.reader.data.ReaderArgs
import org.zotero.android.screens.reader.data.ReaderInitialLocation
import org.zotero.android.screens.tagpicker.data.TagPickerArgs
import org.zotero.android.screens.tagpicker.data.TagPickerResult
import org.zotero.android.sync.AttachmentCreator
import org.zotero.android.sync.Library
import org.zotero.android.sync.LibraryIdentifier
import org.zotero.android.sync.Note
import org.zotero.android.sync.SchemaController
import org.zotero.android.sync.Tag
import timber.log.Timber
import java.nio.charset.StandardCharsets
import javax.inject.Inject

@HiltViewModel
internal class AddNoteViewModel @Inject constructor(
    private val navigationParamsMarshaller: NavigationParamsMarshaller,
    stateHandle: SavedStateHandle,
    private val dbWrapperMain: DbWrapperMain,
    private val dispatchers: Dispatchers,
    private val schemaController: SchemaController,
    private val fileStore: FileStore,
    private val defaults: Defaults,
    private val noteEditorLoader: NoteEditorLoader,
    private val noteEditorWebViewHandler: NoteEditorWebViewHandler,
    private val embeddedImages: NoteEmbeddedImages,
) : BaseViewModel2<AddNoteViewState, AddNoteViewEffect>(AddNoteViewState()) {

    private val addOrEditNoteArgs: AddOrEditNoteArgs by lazy {
        val argsEncoded = stateHandle.get<String>(ARG_ADD_OR_EDIT_NOTE).require()
        navigationParamsMarshaller.decodeObjectFromBase64(
            encodedJson = argsEncoded,
            charset = StandardCharsets.UTF_8
        )
    }

    private var noteText: String = ""
    private var isNoteLoaded = false
    private var isEditorInitialized = false

    @Volatile
    private var noteExistsInDb = false
    private var lastSavedText: String = ""
    private var lastSavedTags: List<Tag> = emptyList()

    private val saveMutex = Mutex()
    private var saveJob: Job? = null
    private var isDiscarding = false

    private var webViewSaveDeferred: CompletableDeferred<Unit>? = null
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private val rendererGoneTimestamps = mutableListOf<Long>()

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(tagPickerResult: TagPickerResult) {
        if (tagPickerResult.callPoint == TagPickerResult.CallPoint.AddNote) {
            viewModelScope.launch {
                updateState {
                    copy(tags = tagPickerResult.tags.toPersistentList())
                }
                scheduleSave()
            }
        }
    }

    fun init() = initOnce {
        EventBus.getDefault().register(this)

        viewModelScope.launch {
            val isInstalled = withContext(dispatchers.io) { noteEditorLoader.ensureInstalled() }
            if (!isInstalled) {
                Timber.e("AddNoteViewModel: note editor is not installed")
            }
            updateState { copy(isEditorInstalled = isInstalled) }
        }

        dbWrapperMain.realmDbStorage.perform { coordinatorAction ->
            val note = ReadNoteDbRequest(addOrEditNoteArgs.key).process(coordinatorAction.realm)
            val text = note?.text ?: ""
            val tags = note?.tags ?: listOf()
            viewModelScope.launch {
                noteExistsInDb = note != null
                noteText = text
                lastSavedText = text
                lastSavedTags = tags
                isNoteLoaded = true
                updateState {
                    copy(
                        title = addOrEditNoteArgs.title,
                        tags = tags.toPersistentList(),
                        readOnly = addOrEditNoteArgs.readOnly,
                    )
                }
                startEditorIfReady()
            }
        }
    }

    fun initWebView(webView: WebView) {
        isEditorInitialized = false
        noteEditorWebViewHandler.load(
            webView = webView,
            onEditorMessage = ::onEditorMessage,
            onRendererGone = ::onEditorRendererGone,
            onFileChooserRequested = ::onFileChooserRequested,
        )
    }

    fun onWebViewReleased(webView: WebView) {
        noteEditorWebViewHandler.release(webView)
    }

    private fun onEditorMessage(message: NoteEditorMessage) {
        when (message) {
            NoteEditorMessage.Initialized -> {
                isEditorInitialized = true
                startEditorIfReady()
            }

            NoteEditorMessage.EditorStarted -> Timber.i("AddNoteViewModel: editor started")

            is NoteEditorMessage.Update -> {
                message.value?.let {
                    noteText = it
                    scheduleSave()
                }
                webViewSaveDeferred?.complete(Unit)
            }

            is NoteEditorMessage.Subscribe -> loadResource(message)

            is NoteEditorMessage.Unsubscribe -> Unit
            is NoteEditorMessage.ImportImages -> importImages(message)
            is NoteEditorMessage.OpenUrl -> openUrl(message.url)
            is NoteEditorMessage.OpenAnnotation -> openAnnotation(message)
            is NoteEditorMessage.OpenCitationPage -> openCitationPage(message.citation)
            is NoteEditorMessage.ShowCitationItem -> showCitationItem(message.citation)
            is NoteEditorMessage.Log -> Timber.i("AddNoteViewModel JS: ${message.text}")
            is NoteEditorMessage.Unknown -> Timber.w("AddNoteViewModel: unknown editor message ${message.action}")
        }
    }

    private fun startEditorIfReady() {
        if (!isEditorInitialized || !isNoteLoaded) {
            return
        }
        noteEditorWebViewHandler.start(
            NoteEditorStartOptions(
                value = noteText,
                readOnly = addOrEditNoteArgs.readOnly,
                showIndentButtons = noteEditorWebViewHandler.showIndentButtons,
            )
        )
    }

    private fun onEditorRendererGone() {
        isEditorInitialized = false
        webViewSaveDeferred?.complete(Unit)

        val now = System.currentTimeMillis()
        rendererGoneTimestamps.removeAll { now - it > RENDERER_GONE_WINDOW_MS }
        rendererGoneTimestamps.add(now)
        if (rendererGoneTimestamps.size > MAX_RENDERER_RECOVERIES_IN_WINDOW) {
            triggerEffect(AddNoteViewEffect.NavigateBack)
            return
        }
        updateState {
            copy(webViewGeneration = webViewGeneration + 1)
        }
    }

    private fun onFileChooserRequested(callback: ValueCallback<Array<Uri>>): Boolean {
        if (addOrEditNoteArgs.readOnly) {
            callback.onReceiveValue(null)
            return true
        }
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = callback
        triggerEffect(AddNoteViewEffect.PickImages)
        return true
    }

    fun onImagesPicked(uris: List<Uri>) {
        fileChooserCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        fileChooserCallback = null
    }

    private fun scheduleSave() {
        if (addOrEditNoteArgs.readOnly) {
            return
        }
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(SAVE_DEBOUNCE_MS)
            if (!save()) {
                updateState { copy(error = AddNoteError(isClosing = false)) }
            }
        }
    }

    private suspend fun save(force: Boolean = false): Boolean = saveMutex.withLock {
        if (addOrEditNoteArgs.readOnly || !isNoteLoaded) {
            return@withLock true
        }
        val text = noteText
        val tags = viewState.tags.toList()
        val hasChanges = text != lastSavedText || tags != lastSavedTags
        val mustCreate = force && !noteExistsInDb
        if (!hasChanges && !mustCreate) {
            return@withLock true
        }

        val error = withContext(NonCancellable + dispatchers.io) {
            try {
                store(text = text, tags = tags)
                null
            } catch (e: Throwable) {
                e
            }
        }
        if (error != null) {
            Timber.e(error, "AddNoteViewModel: can't save note ${addOrEditNoteArgs.key}")
            return@withLock false
        }

        noteExistsInDb = true
        lastSavedText = text
        lastSavedTags = tags
        EventBus.getDefault().post(
            NoteSavedAction(
                key = addOrEditNoteArgs.key,
                text = text,
                tags = tags,
                parentKey = addOrEditNoteArgs.parentKey,
            )
        )
        true
    }

    private fun store(text: String, tags: List<Tag>) {
        val note = Note(key = addOrEditNoteArgs.key, text = text, tags = tags)
        val libraryId = addOrEditNoteArgs.library.identifier
        Timber.i("AddNoteViewModel: ${if (noteExistsInDb) "edit" else "create"} note ${note.key}; parent=${addOrEditNoteArgs.parentKey}; collection=${addOrEditNoteArgs.collectionKey}")
        if (noteExistsInDb) {
            dbWrapperMain.realmDbStorage.perform(EditNoteDbRequest(note = note, libraryId = libraryId))
            return
        }
        val request = CreateNoteDbRequest(
            note = note,
            localizedType = schemaController.localizedItemType(ItemTypes.note) ?: ItemTypes.note,
            libraryId = libraryId,
            collectionKey = addOrEditNoteArgs.collectionKey,
            parentKey = addOrEditNoteArgs.parentKey,
        )
        dbWrapperMain.realmDbStorage.perform(request = request, invalidateRealm = true)
    }

    private suspend fun flushAndSave(): Boolean {
        saveJob?.cancel()
        if (isEditorInitialized && noteEditorWebViewHandler.isAlive) {
            val deferred = CompletableDeferred<Unit>()
            webViewSaveDeferred = deferred
            noteEditorWebViewHandler.forceSave()
            withTimeoutOrNull(FORCE_SAVE_TIMEOUT_MS) { deferred.await() }
            webViewSaveDeferred = null
        }
        return save()
    }

    fun onBackClicked() {
        if (viewState.isClosing) {
            return
        }
        viewModelScope.launch {
            updateState { copy(isClosing = true) }
            if (flushAndSave()) {
                triggerEffect(AddNoteViewEffect.NavigateBack)
            } else {
                updateState { copy(isClosing = false, error = AddNoteError(isClosing = true)) }
            }
        }
    }

    fun onDismissError() {
        updateState { copy(error = null) }
    }

    fun onCloseWithoutSaving() {
        isDiscarding = true
        saveJob?.cancel()
        updateState { copy(error = null) }
        triggerEffect(AddNoteViewEffect.NavigateBack)
    }

    fun onStop() = viewModelScope.launch {
        if (!isNoteLoaded || isDiscarding) {
            return@launch
        }
        if (!flushAndSave()) {
            updateState { copy(error = AddNoteError(isClosing = false)) }
        }
    }

    fun onTagsClicked() {
        if (addOrEditNoteArgs.readOnly) {
            return
        }
        ScreenArguments.tagPickerArgs = TagPickerArgs(
            libraryId = addOrEditNoteArgs.library.identifier,
            selectedTags = viewState.tags.map { it.name }.toSet(),
            tags = emptyList(),
            callPoint = TagPickerResult.CallPoint.AddNote,
        )

        triggerEffect(AddNoteViewEffect.NavigateToTagPickerScreen)
    }

    private fun loadResource(message: NoteEditorMessage.Subscribe) {
        if (message.type != "image") {
            Timber.w("AddNoteViewModel: unknown resource type ${message.type}")
            return
        }
        val attachmentKey = message.attachmentKey ?: return
        Timber.i("AddNoteViewModel: image $attachmentKey requested")
        viewModelScope.launch {
            val src = embeddedImages.loadDataUrl(
                libraryId = addOrEditNoteArgs.library.identifier,
                attachmentKey = attachmentKey,
                noteKey = addOrEditNoteArgs.key,
            )
            if (src == null) {
                Timber.w("AddNoteViewModel: no data for image $attachmentKey")
                return@launch
            }
            Timber.i("AddNoteViewModel: sending image $attachmentKey (${src.length} chars)")
            noteEditorWebViewHandler.notifySubscription(id = message.id, data = mapOf("src" to src))
        }
    }

    private fun importImages(message: NoteEditorMessage.ImportImages) {
        if (addOrEditNoteArgs.readOnly) {
            return
        }
        viewModelScope.launch {
            if (!save(force = true)) {
                updateState { copy(error = AddNoteError(isClosing = false)) }
                return@launch
            }
            val imported = embeddedImages.import(
                libraryId = addOrEditNoteArgs.library.identifier,
                noteKey = addOrEditNoteArgs.key,
                images = message.images,
            )
            imported.forEach {
                noteEditorWebViewHandler.attachImportedImage(nodeId = it.nodeId, attachmentKey = it.attachmentKey)
            }
            if (imported.isNotEmpty()) {
                scheduleSave()
            }
        }
    }

    private fun openUrl(url: String) {
        val scheme = Uri.parse(url).scheme?.lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "mailto") {
            Timber.w("AddNoteViewModel: ignoring link with scheme $scheme")
            return
        }
        triggerEffect(AddNoteViewEffect.OpenUrl(url))
    }

    private fun openAnnotation(message: NoteEditorMessage.OpenAnnotation) {
        val (attachmentKey, libraryId) = ZoteroUriConverter.convert(message.attachmentUri) ?: return
        viewModelScope.launch {
            showPdf(
                itemKey = attachmentKey,
                libraryId = libraryId,
                itemIsAttachment = true,
                location = ReaderInitialLocation(position = message.position),
            )
        }
    }

    private fun openCitationPage(citation: CitationReference) {
        val (itemKey, libraryId) = ZoteroUriConverter.convert(citation.uri) ?: return
        val pageLabel = citation.locator?.takeIf { it.isNotBlank() } ?: return
        viewModelScope.launch {
            showPdf(
                itemKey = itemKey,
                libraryId = libraryId,
                itemIsAttachment = false,
                location = ReaderInitialLocation(pageLabel = pageLabel),
            )
        }
    }

    private fun showCitationItem(citation: CitationReference) {
        val (itemKey, libraryId) = ZoteroUriConverter.convert(citation.uri) ?: return
        viewModelScope.launch {
            val library = withContext(dispatchers.io) { loadLibraryIfItemExists(libraryId = libraryId, itemKey = itemKey) }
                ?: return@launch
            val args = ItemDetailsArgs(DetailType.preview(key = itemKey), library = library, childKey = null)
            triggerEffect(AddNoteViewEffect.ShowItemDetails(navigationParamsMarshaller.encodeObjectToBase64(args)))
        }
    }

    private suspend fun showPdf(
        itemKey: String,
        libraryId: LibraryIdentifier,
        itemIsAttachment: Boolean,
        location: ReaderInitialLocation,
    ) {
        val readerArgsAndFile = withContext(dispatchers.io) {
            try {
                val item = dbWrapperMain.realmDbStorage.perform(
                    request = ReadItemDbRequest(libraryId = libraryId, key = itemKey),
                    refreshRealm = true
                )
                val attachment: Attachment?
                val parentKey: String?
                if (itemIsAttachment) {
                    attachment = AttachmentCreator.attachment(
                        item = item,
                        fileStorage = fileStore,
                        isForceRemote = false,
                        urlDetector = null,
                        defaults = defaults,
                    )
                    parentKey = item.parent?.key
                } else {
                    attachment = AttachmentCreator.mainAttachment(item = item, fileStorage = fileStore, defaults = defaults)
                    parentKey = if (item.rawType == ItemTypes.attachment) item.parent?.key else itemKey
                }
                val library = loadLibrary(libraryId)
                if (attachment == null || library == null) {
                    return@withContext null
                }
                val fileType = attachment.type as? Attachment.Kind.file
                if (fileType == null || fileType.contentType != "application/pdf") {
                    return@withContext null
                }
                Triple(
                    ReaderArgs(key = attachment.key, parentKey = parentKey, library = library, initialLocation = location),
                    fileStore.attachmentFile(libraryId = libraryId, key = attachment.key, filename = fileType.filename),
                    attachment,
                )
            } catch (e: Exception) {
                Timber.e(e, "AddNoteViewModel: can't prepare the pdf $itemKey")
                null
            }
        } ?: return

        val (readerArgs, file, attachment) = readerArgsAndFile
        if (!file.exists() && !embeddedImages.download(attachment = attachment, parentKey = readerArgs.parentKey)) {
            Timber.w("AddNoteViewModel: pdf ${attachment.key} is not available")
            return
        }
        val params = navigationParamsMarshaller.encodeObjectToBase64(readerArgs)
        triggerEffect(AddNoteViewEffect.NavigateToReader(params = params, readerEncodedFilePathParam = Uri.encode(file.absolutePath)))
    }

    private fun loadLibrary(libraryId: LibraryIdentifier): Library? {
        if (libraryId == addOrEditNoteArgs.library.identifier) {
            return addOrEditNoteArgs.library
        }
        return try {
            dbWrapperMain.realmDbStorage.perform(request = ReadLibraryDbRequest(libraryId = libraryId), refreshRealm = true)
        } catch (e: Exception) {
            Timber.e(e, "AddNoteViewModel: can't load library")
            null
        }
    }

    private fun loadLibraryIfItemExists(libraryId: LibraryIdentifier, itemKey: String): Library? {
        return try {
            dbWrapperMain.realmDbStorage.perform(request = ReadItemDbRequest(libraryId = libraryId, key = itemKey), refreshRealm = true)
            loadLibrary(libraryId)
        } catch (e: Exception) {
            Timber.w("AddNoteViewModel: cited item $itemKey doesn't exist")
            null
        }
    }

    override fun onCleared() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        EventBus.getDefault().unregister(this)
    }

    private companion object {
        const val SAVE_DEBOUNCE_MS = 1000L
        const val FORCE_SAVE_TIMEOUT_MS = 1500L
        const val RENDERER_GONE_WINDOW_MS = 60_000L
        const val MAX_RENDERER_RECOVERIES_IN_WINDOW = 3
    }
}

internal data class AddNoteError(val isClosing: Boolean)

internal data class AddNoteViewState(
    val title: AddOrEditNoteArgs.TitleData? = null,
    var tags: PersistentList<Tag> = persistentListOf(),
    val readOnly: Boolean = false,
    val isClosing: Boolean = false,
    val error: AddNoteError? = null,
    val isEditorInstalled: Boolean = false,
    val webViewGeneration: Int = 0,
) : ViewState {
    fun formattedTags(): String {
        return tags.joinToString(separator = ", ") { it.name }
    }
}

internal sealed class AddNoteViewEffect : ViewEffect {
    object NavigateBack : AddNoteViewEffect()
    object NavigateToTagPickerScreen : AddNoteViewEffect()
    object RefreshUI : AddNoteViewEffect()
    object PickImages : AddNoteViewEffect()
    data class OpenUrl(val url: String) : AddNoteViewEffect()
    data class ShowItemDetails(val screenArgs: String) : AddNoteViewEffect()
    data class NavigateToReader(val params: String, val readerEncodedFilePathParam: String) : AddNoteViewEffect()
}