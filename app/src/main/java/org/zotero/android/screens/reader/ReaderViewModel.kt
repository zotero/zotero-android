package org.zotero.android.screens.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.graphics.RectF
import androidx.compose.ui.text.TextStyle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import dagger.hilt.android.lifecycle.HiltViewModel
import io.realm.OrderedCollectionChangeSet
import io.realm.RealmObjectChangeListener
import io.realm.RealmResults
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode
import org.zotero.android.api.pojo.sync.KeyBaseKeyPair
import org.zotero.android.architecture.BaseViewModel2
import org.zotero.android.architecture.Defaults
import org.zotero.android.architecture.Result
import org.zotero.android.architecture.ScreenArguments
import org.zotero.android.architecture.ViewEffect
import org.zotero.android.architecture.ViewState
import org.zotero.android.architecture.ifFailure
import org.zotero.android.architecture.navigation.NavigationParamsMarshaller
import org.zotero.android.architecture.navigation.toolbar.data.SyncProgressHandler
import org.zotero.android.architecture.require
import org.zotero.android.database.DbRequest
import org.zotero.android.database.DbWrapperMain
import org.zotero.android.database.objects.AnnotationType
import org.zotero.android.database.objects.AnnotationsConfig
import org.zotero.android.database.objects.FieldKeys
import org.zotero.android.database.objects.RItem
import org.zotero.android.database.objects.UpdatableChangeType
import org.zotero.android.database.requests.CreateHtmlEpubAnnotationsDbRequest
import org.zotero.android.database.requests.CreatePDFAnnotationsDbRequestV2
import org.zotero.android.database.requests.EditAnnotationFontSizeDbRequest
import org.zotero.android.database.requests.EditAnnotationPathsDbRequestV2
import org.zotero.android.database.requests.EditAnnotationRectsDbRequestV2
import org.zotero.android.database.requests.EditAnnotationRotationDbRequest
import org.zotero.android.database.requests.EditHtmlEpubAnnotationDbRequest
import org.zotero.android.database.requests.EditItemFieldsDbRequest
import org.zotero.android.database.requests.EditTagsForItemDbRequest
import org.zotero.android.database.requests.MarkObjectsAsDeletedDbRequest
import org.zotero.android.database.requests.ReadAnnotationsDbRequest
import org.zotero.android.database.requests.ReadDocumentDataDbRequest
import org.zotero.android.database.requests.ReadItemDbRequest
import org.zotero.android.database.requests.StorePageForItemDbRequest
import org.zotero.android.database.requests.key
import org.zotero.android.documentworker.DocumentWorkerController
import org.zotero.android.pdfworker.PdfWorkerExportController
import org.zotero.android.files.FileStore
import org.zotero.android.helpers.FileHelper
import org.zotero.android.helpers.formatter.iso8601DateFormatV3
import org.zotero.android.helpers.formatter.iso8601WithFractionalSeconds
import org.zotero.android.ktx.rounded
import org.zotero.android.pdf.data.PDFDocumentAnnotation
import org.zotero.android.pdf.data.PdfReaderCurrentThemeEventStream
import org.zotero.android.pdf.data.PdfReaderThemeDecider
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationArgs
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationColorResult
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationCommentResult
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationDeleteResult
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationFontSizeResult
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationScreenClosed
import org.zotero.android.screens.reader.annotation.data.ReaderAnnotationSizeResult
import org.zotero.android.screens.reader.annotationmore.data.ReaderAnnotationMoreArgs
import org.zotero.android.screens.reader.annotationmore.data.ReaderAnnotationMoreDeleteResult
import org.zotero.android.screens.reader.annotationmore.data.ReaderAnnotationMoreSaveResult
import org.zotero.android.screens.reader.colorpicker.data.ReaderColorPickerArgs
import org.zotero.android.screens.reader.colorpicker.data.ReaderColorPickerResult
import org.zotero.android.screens.reader.data.NewReaderAnnotation
import org.zotero.android.screens.reader.data.ReaderAnnotation
import org.zotero.android.screens.reader.data.ReaderAnnotationTool
import org.zotero.android.screens.reader.data.ReaderAnnotationsFilter
import org.zotero.android.screens.reader.data.ReaderArgs
import org.zotero.android.screens.reader.data.ReaderDocumentData
import org.zotero.android.screens.reader.data.ReaderFileType
import org.zotero.android.screens.reader.data.ReaderInitialLocation
import org.zotero.android.screens.reader.data.ReaderOutline
import org.zotero.android.screens.reader.data.ReaderPage
import org.zotero.android.screens.reader.data.ReaderWebData
import org.zotero.android.screens.reader.data.ReaderWebError
import org.zotero.android.screens.reader.filter.data.ReaderFilterArgs
import org.zotero.android.screens.reader.filter.data.ReaderFilterResult
import org.zotero.android.screens.reader.search.data.ReaderSearchResultSelected
import org.zotero.android.screens.reader.search.data.ReaderSearchResultsData
import org.zotero.android.screens.reader.search.data.ReaderSearchResultsEventStream
import org.zotero.android.screens.reader.search.data.ReaderSearchTermEventStream
import org.zotero.android.screens.reader.settings.data.PageAppearanceMode
import org.zotero.android.screens.reader.settings.data.ReaderSettings
import org.zotero.android.screens.reader.settings.data.ReaderSettingsArgs
import org.zotero.android.screens.reader.settings.data.ReaderSettingsChangeResult
import org.zotero.android.screens.reader.sidebar.data.ReaderHistoryTrackingEvent
import org.zotero.android.screens.reader.sidebar.data.ReaderRequestAnnotationImageRenderEventStream
import org.zotero.android.screens.reader.sidebar.data.ReaderRequestThumbnailRenderEventStream
import org.zotero.android.screens.reader.sidebar.data.ReaderThumbnailsInvalidatedEventStream
import org.zotero.android.screens.reader.sidebar.data.ReaderScrollReaderIfNeededEvent
import org.zotero.android.screens.reader.sidebar.data.ReaderSliderOptions
import org.zotero.android.screens.reader.sidebar.data.ReaderWrapperOutline
import org.zotero.android.screens.reader.web.ReaderCustomWebView
import org.zotero.android.screens.reader.web.ReaderSelectionActionModeDelegate
import org.zotero.android.screens.reader.web.ReaderWebCallChainEventStream
import org.zotero.android.screens.reader.web.ReaderWebCallChainExecutor
import org.zotero.android.screens.tagpicker.data.TagPickerArgs
import org.zotero.android.screens.tagpicker.data.TagPickerResult
import org.zotero.android.sync.AnnotationConverterV2
import org.zotero.android.sync.KeyGenerator
import org.zotero.android.sync.LastReadWatcher
import org.zotero.android.sync.Library
import org.zotero.android.sync.LibraryIdentifier
import org.zotero.android.sync.SessionDataEventStream
import org.zotero.android.sync.Tag
import org.zotero.android.uicomponents.Strings
import org.zotero.android.uicomponents.foundation.getSafeString
import timber.log.Timber
import java.io.File
import java.util.Date
import java.util.Timer
import javax.inject.Inject
import kotlin.concurrent.timerTask
import kotlin.math.roundToInt

private const val TRIM_MEMORY_AFTER_NAVIGATION_DELAY_MS = 1500L
private const val RENDERER_GONE_WINDOW_MS = 60_000L
private const val MAX_RENDERER_RECOVERIES_IN_WINDOW = 3

@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val defaults: Defaults,
    private val pdfReaderCurrentThemeEventStream: PdfReaderCurrentThemeEventStream,
    private val pdfReaderThemeDecider: PdfReaderThemeDecider,
    private val context: Context,
    private val navigationParamsMarshaller: NavigationParamsMarshaller,
    private val sessionDataEventStream: SessionDataEventStream,
    private val fileStore: FileStore,
    private val dbWrapperMain: DbWrapperMain,
    private val editItemFieldsDbRequestFactory: EditItemFieldsDbRequest.Factory,
    private val createHtmlEpubAnnotationsDbRequestFactory: CreateHtmlEpubAnnotationsDbRequest.Factory,
    private val createPDFAnnotationsDbRequestFactory: CreatePDFAnnotationsDbRequestV2.Factory,

    private val readerSearchResultsEventStream: ReaderSearchResultsEventStream,
    private val readerSearchTermEventStream: ReaderSearchTermEventStream,
    private val webCallChainEventStream: ReaderWebCallChainEventStream,
    private val readerRequestThumbnailRenderEventStream: ReaderRequestThumbnailRenderEventStream,
    private val readerThumbnailsInvalidatedEventStream: ReaderThumbnailsInvalidatedEventStream,
    private val readerRequestAnnotationImageRenderEventStream: ReaderRequestAnnotationImageRenderEventStream,
    private val readerWebCallChainExecutor: ReaderWebCallChainExecutor,
    private val lastReadWatcher: LastReadWatcher,
    private val progressHandler: SyncProgressHandler,
    private val documentWorkerController: DocumentWorkerController,
    private val pdfWorkerExportController: PdfWorkerExportController,

    stateHandle: SavedStateHandle,
) : BaseViewModel2<ReaderViewState, ReaderViewEffect>(ReaderViewState())  {

    private lateinit var originalFile: File
    private lateinit var readerDirectory: File
    private lateinit var documentFile: File
    private lateinit var readerFile: File
    private var userId: Long = 0L
    private var username: String = ""
    private var selectedTextParams: JsonObject? = null
    private var readerWebView: ReaderCustomWebView? = null
    private var annotations = mutableMapOf<String, ReaderAnnotation?>()
    private var texts = mutableMapOf<String, Pair<String, Map<TextStyle, String>>?>()
    private var pendingComment: Pair<String, String>? = null
    private var pendingCommentJob: Job? = null
    private var trimMemoryJob: Job? = null
    private val commentDispatchMutex = Mutex()
    private var comments = mutableMapOf<String, String>()
    private val onOutlineSearchStateFlow = MutableStateFlow("")
    private val onAnnotationSearchStateFlow = MutableStateFlow("")
    private lateinit var textFont: TextStyle

    private var isTablet: Boolean = false

    private var disableForceScreenOnTimer: Timer? = null

    private var item: RItem? = null
    private var annotationItems: RealmResults<RItem>? = null

    var outlines: MutableList<ReaderWrapperOutline> = mutableListOf()

    private var annotationEditReaderKey: String? = null

    private var savedSearchTerm = ""
    private var currentSearchResultIndex = -1
    private var searchResultsTotal = 0
    private var currentSearchResultPositionJson: String? = null
    private var lastSentFindIndex: Int? = null

    var activeLineWidth: Float = 0.0f
    var activeEraserSize: Float = 0.0f
    var activeFontSize: Float = 0.0f

    var library: Library = Library(
        identifier = LibraryIdentifier.group(0),
        name = "",
        metadataEditable = false,
        filesEditable = false
    )
    private var key: String = ""
    private var parentKey: String? = null

    var snapshotKeys: List<String>? = null
    var sidebarEditingEnabled: Boolean = false


    val screenArgs: ReaderArgs by lazy {
        val argsEncoded = stateHandle.get<String>(ARG_READER_SCREEN).require()
        navigationParamsMarshaller.decodeObjectFromBase64(argsEncoded)
    }

    private var pendingInitialLocation: ReaderInitialLocation? = null

    private val screenFileArgs: File by lazy {
        val filePathString = stateHandle.get<String>(ARG_READER_SCREEN_ENCODED_FILE_PATH_ARG).require()
        val file = File(filePathString)
        file
    }

    private var readerSearchTermCancellable: Job? = null
    private var pdfReaderThemeCancellable: Job? = null

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderSearchResultSelected) {
        viewModelScope.launch {
            if (viewState.fileType == ReaderFileType.PDF && !viewState.readingModeEnabled) {
                readerWebCallChainExecutor.selectPdfSearchResult(
                    index = result.index,
                    currentIndex = currentSearchResultIndex,
                    total = searchResultsTotal,
                    currentPositionJson = currentSearchResultPositionJson,
                )
                if (result.index != currentSearchResultIndex) {
                    currentSearchResultIndex = result.index
                    // Stale until the reader publishes the new current result.
                    currentSearchResultPositionJson = null
                }
            } else {
                val isRepeat = result.index == lastSentFindIndex && searchResultsTotal > 1
                readerWebCallChainExecutor.selectSearchResult(
                    index = result.index,
                    intermediateIndex = if (!isRepeat) null else if (result.index == 0) 1 else result.index - 1,
                )
                lastSentFindIndex = result.index
            }
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationScreenClosed) {
        viewModelScope.launch {
//            _select(null, false)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationDeleteResult) {
        val key = result.key
        removeAnnotation(key)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationColorResult) {
        val key = result.annotationKey
        val color = result.color
        setColor(color = color, key = key)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(readerAnnotationCommentResult: ReaderAnnotationCommentResult) {
        setComment(readerAnnotationCommentResult.annotationKey, readerAnnotationCommentResult.comment)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderColorPickerResult) {
        viewModelScope.launch {
            setToolOptions(
                hex = result.colorHex,
                tool = result.annotationTool,
                size = result.size
            )
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderFilterResult) {
        viewModelScope.launch {
            set(result.annotationsFilter)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderScrollReaderIfNeededEvent) {
        viewModelScope.launch {
            scrollReaderIfNeeded(result.location, false) {}
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderHistoryTrackingEvent) {
        viewModelScope.launch {
            if (result.suspend) {
                trimMemoryJob?.cancel()
                readerWebCallChainExecutor.beginNavigation()
            } else {
                readerWebCallChainExecutor.endNavigation()
                trimMemoryJob?.cancel()
                trimMemoryJob = viewModelScope.launch {
                    delay(TRIM_MEMORY_AFTER_NAVIGATION_DELAY_MS)
                    trimReaderMemory("scrub end")
                }
            }
        }
    }

    private fun trimReaderMemory(reason: String) {
        viewModelScope.launch {
            val result = readerWebCallChainExecutor.trimMemory()
            Timber.d("ReaderTrimMemory: reason=$reason result=$result")
        }
    }

    private val trimMemoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
                trimReaderMemory("onTrimMemory level=$level")
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration) {
            //no-op
        }

        override fun onLowMemory() {
            trimReaderMemory("onLowMemory")
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(tagPickerResult: TagPickerResult) {
        if (tagPickerResult.callPoint == TagPickerResult.CallPoint.ReaderScreen) {
            val key = this.annotationEditReaderKey ?: return
            setTags(tags = tagPickerResult.tags, key = key)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationMoreSaveResult) {
        set(
            type = result.type,
            color = result.color,
            fontSize = result.fontSize,
            lineWidth = result.lineWidth,
            pageLabel = result.pageLabel,
            text = result.text,
            key = result.key,
        )
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationMoreDeleteResult) {
        val key = result.key
        removeAnnotation(key)
    }

    private fun startObservingTheme() {
        this.pdfReaderThemeCancellable = pdfReaderCurrentThemeEventStream.flow()
            .drop(1)
            .onEach { data ->
                val isDark = data!!.isDark
                updateState {
                    copy(isDark = isDark)
                }
                triggerEffect(ReaderViewEffect.ScreenRefresh)
            }
            .launchIn(viewModelScope)
    }

    private fun startObservingSearchTerm() {
        this.readerSearchTermCancellable = readerSearchTermEventStream.flow()
            .drop(1)
            .onEach { data ->
                val string = data?.term ?: ""
                savedSearchTerm = string
                if (string.isEmpty()) {
                    lastSentFindIndex = null
                    readerWebCallChainExecutor.clearSearch()
                    readerSearchResultsEventStream.emitAsync(
                        ReaderSearchResultsData(
                            null
                        )
                    )
                    return@onEach
                }

                readerWebCallChainExecutor.search(string)
            }
            .launchIn(viewModelScope)
    }

    private fun startObservingRequestThumbnailRender() {
        readerRequestThumbnailRenderEventStream.flow()
            .onEach { pageIndices ->
                Timber.d("ReaderThumbnailProcessing: requesting thumbnails on scroll: ${pageIndices}")
                for (i in pageIndices) {
                    readerWebCallChainExecutor.renderThumbnails(i)
                }
            }

            .launchIn(viewModelScope)
    }

    private fun startObservingRequestAnnotationImageRender() {
        readerRequestAnnotationImageRenderEventStream.flow()
            .onEach { keys ->
                Timber.d("ReaderAnnotationImageProcessing: requesting annotation images: ${keys}")
                for (key in keys) {
                    readerWebCallChainExecutor.renderAnnotationImages(key)
                }
            }

            .launchIn(viewModelScope)
    }

    fun initOnce(
        isTablet: Boolean,
        textFont: TextStyle,
    ) = initOnce {
        this.textFont = textFont
        initFileUris()
        copyReaderFiles()
        this.isTablet = isTablet

        EventBus.getDefault().register(this)
        context.registerComponentCallbacks(trimMemoryCallbacks)

        initState()
        setupWebCallChainEventStream()
        startObservingTheme()
        startObservingSearchTerm()
        startObservingRequestThumbnailRender()
        startObservingRequestAnnotationImageRender()

        setupAnnotationSearchStateFlow()
        setupOutlineSearchStateFlow()

        this.activeLineWidth = defaults.getActiveLineWidth()
        this.activeEraserSize = defaults.getActiveEraserSize()
        this.activeFontSize = defaults.getActiveFontSize()

        updateState {
            copy(toolbarPosition = defaults.getReaderToolbarPosition())
        }
        updateState {
            copy(toolColors = mapOf(
                ReaderAnnotationTool.highlight to defaults.getHighlightColorHex(),
                ReaderAnnotationTool.note to defaults.getNoteColorHex(),
                ReaderAnnotationTool.underline to defaults.getUnderlineColorHex(),

                ReaderAnnotationTool.ink to defaults.getInkColorHex(),
                ReaderAnnotationTool.text to defaults.getTextColorHex(),
                ReaderAnnotationTool.image to defaults.getSquareColorHex(),
            ))
        }
        this.userId = sessionDataEventStream.currentValue()!!.userId
        this.username = defaults.getUsername()

        updatePdfPageAppearanceMode(defaults.getReaderSettings())
        updateState {
            copy(isDark = pdfReaderCurrentThemeEventStream.currentValue()!!.isDark)
        }
        progressHandler.muteProgressToolbarForScreen()

    }

    fun initEveryTime(webView: ReaderCustomWebView) {
        restartDisableForceScreenOnTimer()
        this.readerWebView = webView
        webView.selectionActionModeDelegate = object : ReaderSelectionActionModeDelegate {
            override fun hasValidSelection(): Boolean = viewState.selectedText != null
            override fun onHighlight() {
                this@ReaderViewModel.onHighlight()
            }

            override fun onUnderline() {
                this@ReaderViewModel.onUnderline()
            }

            override fun onCopy(): Boolean = copySelectedTextToClipboard()
        }
        readerWebCallChainExecutor.start(
            webView = webView,
            file = this.readerFile,
            onRendererGone = ::onReaderRendererGone,
        )
    }

    private val rendererGoneTimestamps = mutableListOf<Long>()

    private fun onReaderRendererGone(didCrash: Boolean) {
        val now = System.currentTimeMillis()
        rendererGoneTimestamps.removeAll { now - it > RENDERER_GONE_WINDOW_MS }
        rendererGoneTimestamps.add(now)
        Timber.e("ReaderViewModel: web content process gone, didCrash=$didCrash, count in window=${rendererGoneTimestamps.size}")
        trimMemoryJob?.cancel()
        if (rendererGoneTimestamps.size > MAX_RENDERER_RECOVERIES_IN_WINDOW) {
            triggerEffect(ReaderViewEffect.NavigateBack)
            return
        }
        updateState {
            copy(isReaderLoading = true, webViewGeneration = webViewGeneration + 1)
        }
    }

    private fun copyReaderFiles() {
        val readerUrl = fileStore.readerDirectory()
        readerUrl.copyRecursively(target = readerDirectory, overwrite = true)
        originalFile.copyRecursively(target = documentFile, overwrite = true)
    }

    private fun initState() {
        val params = this.screenArgs
        this.key = params.key
        this.parentKey = params.parentKey
        this.library = params.library
        this.pendingInitialLocation = params.initialLocation
    }


    private fun initFileUris() {
        this.originalFile = screenFileArgs
        this.readerDirectory = fileStore.runningReaderDirectory()
        this.documentFile = fileStore.runningReaderUserFileSubDirectory(originalFile.extension)
        this.readerFile = File(readerDirectory, "view.html")

    }

    private fun restartDisableForceScreenOnTimer() {
        viewModelScope.launch {
            triggerEffect(ReaderViewEffect.EnableForceScreenOn)
        }
        disableForceScreenOnTimer?.cancel()
        disableForceScreenOnTimer = Timer()
        disableForceScreenOnTimer?.schedule(timerTask {
            viewModelScope.launch {
                triggerEffect(ReaderViewEffect.DisableForceScreenOn)
            }
        }, 25 * 60 * 1000L)
    }

    fun setOsTheme(isDark: Boolean) {
        pdfReaderThemeDecider.setCurrentOsTheme(isOsThemeDark = isDark)
    }

    fun onStop() {
        disableForceScreenOnTimer?.cancel()
    }

    private fun setTopBarVisibility(isVisible: Boolean) {
        updateState {
            copy(isTopBarVisible = isVisible)
        }
    }

    private fun loadOutlines() {
        createSnapshot("")
        updateState { copy(isOutlineEmpty = this@ReaderViewModel.outlines.isEmpty()) }
    }

    private fun createSnapshot(search: String) {
        val snapshot = mutableListOf<ReaderWrapperOutline>()
        append(outlines = this.outlines, parent = null, snapshot = snapshot, search = search)
        if (snapshot.size == 1) {
            updateState {
                copy(
                    outlineSnapshot = snapshot,
                    outlineExpandedNodes = setOf(snapshot[0].id)
                )
            }
        } else {
            updateState {
                copy(
                    outlineSnapshot = snapshot,
                    outlineExpandedNodes = emptySet()
                )
            }
        }
    }

    private fun append(
        outlines: List<ReaderWrapperOutline>,
        parent: ReaderWrapperOutline?,
        snapshot: MutableList<ReaderWrapperOutline>,
        search: String
    ) {
        val rows = mutableListOf<ReaderWrapperOutline>()
        for (element in outlines) {
            if (search.isEmpty()) {
                val outline = ReaderWrapperOutline(
                    id = element.id,
                    title = element.title,
                    location = element.location,
                    children = mutableListOf(),
                    isActive = true,
                )
                rows.add(outline)
                continue
            }

            val elementContainsSearch = outline(element, search)
            val childContainsSearch = child(element.children, search)

            if (!elementContainsSearch && !childContainsSearch) {
                continue
            }

            val outline = element.copy(isActive = elementContainsSearch)
            rows.add(outline)
        }
        if (parent == null) {
            snapshot.addAll(rows)
        } else {
            parent.children.addAll(rows)
        }

        for ((idx, element) in outlines.withIndex()) {
            val children = element.children

            if (search.isEmpty()) {
                append(
                    outlines = children,
                    parent = rows[idx],
                    snapshot = snapshot,
                    search = search
                )
                continue
            }

            val index = rows.indexOfFirst { row ->
                row.title == element.title

            }
            if (index == -1) {
                continue
            }

            append(outlines = children, parent = rows[index], snapshot = snapshot, search = search)
        }
    }

    private fun set(filter: ReaderAnnotationsFilter?) {
        if (filter == viewState.annotationFilter) {
            return
        }
        filterAnnotations(term = viewState.annotationSearchTerm, filter = filter)
    }

    private fun child(children: List<ReaderWrapperOutline>, string: String): Boolean {
        if (children.isEmpty()) {
            return false
        }

        for (child in children) {
            if (outline(child, string)) {
                return true
            }

            val children = child.children

            if (children != null && child(children, string)) {
                return true
            }
        }

        return false
    }

    private fun outline(outline: ReaderWrapperOutline, string: String): Boolean {
        return (outline.title).contains(string, ignoreCase = true)
    }

    private fun parseOutline(data: JsonObject) {
        val params = data["params"]?.asJsonObject ?: return
        val outline = params["outline"]?.asJsonArray ?: return
        val outlines = mutableListOf<ReaderOutline>()
        for (item in outline) {
            val outline = parseOutline2(item.asJsonObject) ?: continue
            outlines.add(outline)
        }
        this.outlines = outlines.map { ReaderWrapperOutline(it, isActive = true) }.toMutableList()
    }

    fun parseOutline2(data: JsonObject): ReaderOutline? {
        val title = data["title"]?.asString ?: return null
        val location = data["location"]?.asJsonObject ?: return null
        val rawChildren = data["items"]?.asJsonArray ?: return null
        val children = rawChildren.mapNotNull { parseOutline2(it.asJsonObject) }
        return ReaderOutline(
            title = title.trim().trim { it == '\n' },
            location = location.asMap(),
            children = children,
            isActive = true,
        )
    }

    private fun parsePdfJson(pdfAnnotations: JsonArray, author: String, isAuthor: Boolean): List<PDFDocumentAnnotation>  {
        return pdfAnnotations.mapNotNull { pdfAnnotation ->
            val annotation = AnnotationConverterV2.annotation(
                data = pdfAnnotation.asJsonObject,
                author = author,
                isAuthor = isAuthor,
            )
            annotation
        }
    }

    private fun parseJsonDate(dateString: String): Date? {
        try {
            return iso8601WithFractionalSeconds.parse(dateString)
        } catch (e: Exception) {
            return iso8601DateFormatV3.parse(dateString)
        }
    }

    private fun parseHtmlEpubJson(
        annotations: JsonArray,
        author: String,
        isAuthor: Boolean
    ): List<NewReaderAnnotation> {
        return annotations.mapNotNull { dataAsJson ->
            val data = dataAsJson.asJsonObject
            val id = data["id"]?.asString ?: return@mapNotNull null
            val dateAdded = (data["dateCreated"]?.asString)?.let {
                parseJsonDate(it)
            }
                ?: return@mapNotNull null

            val dateModified = (data["dateModified"]?.asString)?.let { parseJsonDate(it) }
                ?: return@mapNotNull null
            val color = data["color"]?.asString ?: return@mapNotNull null
            val comment = data["comment"]?.asString ?: return@mapNotNull null //TODO solve
            val pageLabel = data["pageLabel"]?.asString ?: return@mapNotNull null
            val position = data["position"]?.asJsonObject ?: return@mapNotNull null
            val sortIndex = data["sortIndex"]?.asString ?: return@mapNotNull null
            val text = data["text"]?.asString ?: return@mapNotNull null
            val type = (data["type"]?.asString)?.let { AnnotationType.valueOf(it) }
                ?: return@mapNotNull null
            val rawTags = data["tags"]?.asJsonArray ?: return@mapNotNull null
            val tags = rawTags.mapNotNull { dataAsJson ->
                val data = dataAsJson.asJsonObject
                val name = data["name"]?.asString ?: return@mapNotNull null
                val color = data["color"]?.asString ?: return@mapNotNull null
                Tag(name = name, color = color)
            }
            NewReaderAnnotation(
                key = id,
                type = type,
                pageLabel = pageLabel,
                position = position,
                author = author,
                isAuthor = isAuthor,
                color = color,
                comment = comment,
                text = text,
                sortIndex = sortIndex,
                dateAdded = dateAdded,
                dateModified = dateModified,
                tags = tags
            )

        }
    }


    private suspend fun saveAnnotationFromSelection(type: AnnotationType) {
        val textParams =
            this.selectedTextParams?.get("annotation")?.asJsonObject ?: return
        val params = params(textParams, type) ?: return

        clearSelectedTextParams()
        readerWebCallChainExecutor.addAnnotation(params)
    }


    private fun params(textParams: JsonObject, type: AnnotationType): JsonObject? {
        val color: String
        when(type) {
            AnnotationType.highlight -> {
                color = viewState.toolColors[ReaderAnnotationTool.highlight] ?: defaults.getHighlightColorHex()
            }
            AnnotationType.underline -> {
                color = viewState.toolColors[ReaderAnnotationTool.underline] ?: defaults.getUnderlineColorHex()
            }
            AnnotationType.note, AnnotationType.image, AnnotationType.ink, AnnotationType.text -> {
                return null
            }
        }

        val date = Date()
        val params = textParams
        params.addProperty("id",KeyGenerator.newKey())
        params.addProperty("type", type.name)
        params.addProperty("color", color)
        params.addProperty("dateModified", iso8601DateFormatV3.format(date))
        params.addProperty("dateCreated", iso8601DateFormatV3.format(date))
        params.add("tags", JsonArray())
        params.addProperty("pageLabel", "")
        params.addProperty("comment", "")
        return params
    }

    private fun createHtmlEpubDatabaseAnnotations(annotations: List<NewReaderAnnotation>) {
        val request = createHtmlEpubAnnotationsDbRequestFactory.create(
            attachmentKey = this.key,
            libraryId = this.library.identifier,
            annotations = annotations,
            userId = this.userId,
        )
        viewModelScope.launch {
            perform(
                dbWrapper = dbWrapperMain,
                request = request
            ).ifFailure {
                Timber.e(it, "ReaderViewModel: could not store annotations")
                updateState {
                    copy(error = Error.cantAddAnnotations)
                }
                return@launch
            }
        }
    }

    sealed class Error : Exception() {
        object cantDeleteAnnotation: Error()
        object cantAddAnnotations: Error()
        object cantUpdateAnnotation: Error()
        object incompatibleDocument: Error()
        object unknown: Error()
        object readingModeUnavailable: Error()

        val title: Int get(){
            when (this) {
                cantAddAnnotations, cantDeleteAnnotation, cantUpdateAnnotation, incompatibleDocument, unknown, readingModeUnavailable -> {
                    return Strings.error
                }
            }
        }

        val messageS: Int get() {
            when (this) {
                Error.cantDeleteAnnotation -> {
                    return Strings.errors_pdf_cant_delete_annotations
                }

                Error.cantAddAnnotations -> {
                    return Strings.errors_pdf_cant_add_annotations
                }

                cantUpdateAnnotation -> {
                    return Strings.errors_pdf_cant_update_annotation
                }

                incompatibleDocument -> {
                    return Strings.errors_pdf_incompatible_document
                }

                unknown, readingModeUnavailable -> {
                    return Strings.errors_unknown
                }
            }
        }
    }

    private fun saveAnnotations(params: JsonObject) {
        val rawAnnotations = params["annotations"]?.asJsonArray
        if (rawAnnotations == null) {
            Timber.e("ReaderViewModel: annotations missing - ${params["annotations"] ?: emptyList<String>()}")
            return
        }
        if (rawAnnotations.isEmpty()) {
            return
        }
        val annotations = if (viewState.fileType == ReaderFileType.PDF) {
            parsePdfJson(pdfAnnotations = rawAnnotations, author = this.username, isAuthor = true)
        } else {
            parseHtmlEpubJson(annotations = rawAnnotations, author = this.username, isAuthor = true)
        }

        if (annotations.isEmpty()) {
            Timber.e("ReaderViewModel: could not parse annotations")
            return
        }
        if (annotations.size == 1) {
            ignoreDbCallbackOnReaderInsertionItemKey = annotations[0].key
        }

        // Disable annotation tool & select annotation
        val annotation = annotations.firstOrNull { it.type == AnnotationType.note && this.annotations[it.key] == null }
        if (annotation != null && viewState.activeTool != null) {
            toggle(viewState.activeTool!!)
        }

        val newAnnotations = annotations.filter { this.annotations[it.key] == null }
        val editedAnnotations = annotations.filter { this.annotations[it.key] != null }

        if (newAnnotations.isNotEmpty()) {
            for (newAnnotation in newAnnotations) {
                this.annotations[newAnnotation.key] = newAnnotation
            }
            if (viewState.fileType == ReaderFileType.PDF) {
                createPdfDatabaseAnnotations(annotations = newAnnotations as List<PDFDocumentAnnotation>)
            } else {
                createHtmlEpubDatabaseAnnotations(annotations = newAnnotations as List<NewReaderAnnotation>)
            }
        }
        val isHistoryChange = params["history"]?.takeIf { !it.isJsonNull }?.asBoolean ?: false
        for (editedAnnotation in editedAnnotations) {
            this.annotations[editedAnnotation.key] = editedAnnotation
            if (isHistoryChange) {
                showCommentChangedByHistory(editedAnnotation)
            }
            if (viewState.fileType == ReaderFileType.PDF) {
                editedAnnotation as PDFDocumentAnnotation
                updatePdfDatabaseAnnotation(editedAnnotation)
            } else {
                updateHtmlEpubDatabaseAnnotation(editedAnnotation as NewReaderAnnotation)
            }
        }
    }

    private fun showCommentChangedByHistory(annotation: ReaderAnnotation) {
        if (annotation.type == AnnotationType.text) {
            return
        }
        this.comments[annotation.key] = annotation.comment
        if (viewState.commentFocusKey == annotation.key) {
            updateState {
                copy(commentFocusText = annotation.comment)
            }
        }
    }

    private fun createPdfDatabaseAnnotations(annotations: List<PDFDocumentAnnotation>) {
        val request = createPDFAnnotationsDbRequestFactory.create(
            attachmentKey = this.key,
            libraryId = this.library.identifier,
            annotations = annotations,
            userId = this.userId,
        )
        dbWrapperMain.realmDbStorage.perform(request)

    }

    private suspend fun selectAnnotationFromDocument(key: String, inlineTextEditing: Boolean = false) {
        _select(key = key, didSelectInDocument = true, inlineTextEditing = inlineTextEditing)
    }

    private suspend fun _select(key: String?, didSelectInDocument: Boolean, inlineTextEditing: Boolean = false) {
        if (key == viewState.selectedAnnotationKey) {
            return
        }
        val existing = viewState.selectedAnnotationKey
        if (existing != null) {
            if (viewState.selectedAnnotationCommentActive) {
                updateState {
                    copy(selectedAnnotationCommentActive = false)
                }
            }
        }

        if (key == null) {
            updateState {
                copy(selectedAnnotationKey = null)
            }
            selectAndFocusAnnotationInDocument()
            openAnnotationDialog()
            return
        }

        updateState {
            copy(selectedAnnotationKey = key)
        }

        if (!didSelectInDocument) {
//            selectInDocument(key)
            val annotation = annotation(key)
            if (annotation != null) {
                updateState {
                    copy(
                        focusDocumentLocationAnnotationKey = key
                    )
                }
            }
            selectAndFocusAnnotationInDocument(centerInDocument = true)
        } else {
            updateState {
                copy(focusSidebarKey = key)
            }
            selectAndFocusAnnotationInDocument(centerInDocument = false)
        }
        openAnnotationDialog(suppressPopup = inlineTextEditing)
    }

    private fun selectInDocument(key: String, centerInDocument: Boolean = true) {
        viewModelScope.launch {
            readerWebCallChainExecutor.selectInDocument(key, centerInDocument)
        }
    }

    private fun updatePdfDatabaseAnnotation(annotation: PDFDocumentAnnotation) {
        val key = annotation.key
        val libraryId = this.library.identifier
        val requests = mutableListOf<DbRequest>()

        val fieldValues = mutableMapOf(
            KeyBaseKeyPair(key = FieldKeys.Item.Annotation.color, baseKey = null) to annotation.color,
            KeyBaseKeyPair(key = FieldKeys.Item.Annotation.comment, baseKey = null) to annotation.comment,
        )

        when (annotation.type) {
            AnnotationType.ink -> {
                requests.add(
                    EditAnnotationPathsDbRequestV2(
                        key = key,
                        libraryId = libraryId,
                        paths = annotation.paths
                    )
                )
                val lineWidth = annotation.lineWidth
                if (lineWidth != null) {
                    fieldValues[
                        KeyBaseKeyPair(
                            key = FieldKeys.Item.Annotation.Position.lineWidth,
                            baseKey = FieldKeys.Item.Annotation.position
                        )
                    ] = lineWidth.rounded(3).toString()
                }
            }

            AnnotationType.text -> {
                requests.add(
                    EditAnnotationRectsDbRequestV2(
                        key = key,
                        libraryId = libraryId,
                        rects = annotation.rects
                    )
                )
                requests.add(
                    EditAnnotationRotationDbRequest(
                        key = key,
                        libraryId = libraryId,
                        rotation = annotation.rotation ?: 0
                    )
                )
                requests.add(
                    EditAnnotationFontSizeDbRequest(
                        key = key,
                        libraryId = libraryId,
                        size = (annotation.fontSize ?: 0f).toInt()
                    )
                )
            }

            AnnotationType.note, AnnotationType.highlight, AnnotationType.image, AnnotationType.underline -> {
                requests.add(
                    EditAnnotationRectsDbRequestV2(
                        key = key,
                        libraryId = libraryId,
                        rects = annotation.rects
                    )
                )
            }
        }

        requests.add(
            0,
            editItemFieldsDbRequestFactory.create(
                key = key,
                libraryId = libraryId,
                fieldValues = fieldValues,
            )
        )

        ignoreDbCallbackOnReaderModificationItemKeys.add(key)
        dbWrapperMain.realmDbStorage.perform(requests)
    }

    private fun updateHtmlEpubDatabaseAnnotation(annotation: NewReaderAnnotation) {
        val request = EditHtmlEpubAnnotationDbRequest(
            libraryId = this.library.identifier,
            annotation = annotation,
        )
        ignoreDbCallbackOnReaderModificationItemKeys.add(annotation.key)
        dbWrapperMain.realmDbStorage.perform(request)
    }

    private fun setTags(tags: List<Tag>, key: String) {
        val request =
            EditTagsForItemDbRequest(key = key, libraryId = this.library.identifier, tags = tags)

        viewModelScope.launch {
            perform(
                dbWrapper = dbWrapperMain,
                request = request
            ).ifFailure {
                Timber.e(it, "HReaderViewModel: can't set tags $key")
                updateState {
                    copy(error = Error.cantUpdateAnnotation)
                }
                return@launch
            }
        }
    }

    private fun setComment(key: String, comment: String) {
        this.comments[key] = comment
        editAnnotation(key = key, comment = comment)
    }

    fun setCommentActive(isActive: Boolean) {
        updateState {
            copy(selectedAnnotationCommentActive = isActive)
        }
    }

    private fun deselectSelectedAnnotation() {
        updateState {
            copy(selectedAnnotationKey = null)
        }
    }

    fun onUndoClick() {
        viewModelScope.launch {
            flushPendingComment()
            readerWebCallChainExecutor.undo()
        }
    }

    fun onRedoClick() {
        viewModelScope.launch {
            flushPendingComment()
            readerWebCallChainExecutor.redo()
        }
    }

    private suspend fun flushPendingComment() {
        commentDispatchMutex.withLock {
            val (key, comment) = pendingComment ?: return
            pendingComment = null
            this.comments[key] = comment
            val changes = annotationChanges(key = key, comment = comment) ?: return
            readerWebCallChainExecutor.editAnnotation(changes)
        }
    }

    fun toggle(tool: ReaderAnnotationTool) {
        viewModelScope.launch {
            val color = viewState.toolColors[tool]
            toggle(annotationTool = tool, colorHex = color)
        }
    }

    private suspend fun toggle(annotationTool: ReaderAnnotationTool, colorHex: String?) {
        if (viewState.activeTool == annotationTool) {
            updateState {
                copy(activeTool = null)
            }
            readerWebCallChainExecutor.clearTool()
            return
        }
        updateAnnotationToolDrawColorAndSize(annotationTool = annotationTool, colorHex = colorHex)

    }


    private fun filterAnnotations(term: String, filter: ReaderAnnotationsFilter?) {
        if (term.isEmpty() && filter == null) {
            val snapshot = this.snapshotKeys ?: return
            this.snapshotKeys = null
            updateState {
                copy(
                    annotationSearchTerm = "",
                    annotationFilter = null,
                    sortedKeys = snapshot,
                )
            }
            return
        }

        val snapshot = this.snapshotKeys ?: viewState.sortedKeys
        val filteredKeys = filteredKeys(snapshot, term = term, filter = filter)

        if (this.snapshotKeys == null) {
            this.snapshotKeys = viewState.sortedKeys
        }
        updateState {
            copy(
                sortedKeys = filteredKeys,
                annotationSearchTerm = term,
                annotationFilter = filter
            )
        }

    }

    private fun filteredKeys(snapshot: List<String>, term: String?, filter: ReaderAnnotationsFilter?): List<String> {
        if (term == null && filter == null) {
            return snapshot
        }
        return snapshot.filter{ key ->
                val annotation = this.annotations[key] ?:return@filter false
            filter(annotation = annotation, term = term) && filter(annotation = annotation,  filter = filter)
        }
    }

    private fun filter(annotation: ReaderAnnotation, term: String?): Boolean {
        if (term == null) {
            return true
        }
        val username = defaults.getUsername()
        val displayName = defaults.getDisplayName()

        return annotation.key.lowercase() == term.lowercase() ||
                annotation.author(displayName = displayName, username = username).contains(term, ignoreCase = true) ||
                annotation.comment.contains(term, ignoreCase = true) ||
                (annotation.text ?: "").contains(term, ignoreCase = true) ||
                annotation.tags.any { it.name.contains(term, ignoreCase = true) }
    }

    private fun filter(annotation: ReaderAnnotation, filter: ReaderAnnotationsFilter?): Boolean {
        if (filter == null) {
            return true
        }
        val hasTag =
            if (filter.tags.isEmpty()) true else annotation.tags.any { filter.tags.contains(it.name) }
        val hasColor =
            if (filter.colors.isEmpty()) true else filter.colors.contains(annotation.color)
        return hasTag && hasColor
    }

    fun canUpdate(key: String, item: RItem) : Boolean {
        when(item.changeType) {
            UpdatableChangeType.sync.name -> {
                return true
            }
            UpdatableChangeType.syncResponse.name -> {
                return false
            }
            UpdatableChangeType.user.name -> {
                //no-op
            }
        }
        if (!viewState.selectedAnnotationCommentActive || viewState.selectedAnnotationKey != key) {
            return true
        }

        // Check whether the comment actually changed.
        val newComment = item.fields.where().key(FieldKeys.Item.Annotation.comment).findFirst()?.value
        val oldComment = this.annotations[key]?.comment
        return oldComment == newComment
    }

    private fun loadRawPage(): String {
        val defaultPageValue = defaultPageValue(this.documentFile.extension.lowercase())
        val pageIndexRequest = ReadDocumentDataDbRequest(
            attachmentKey = this.key,
            libraryId = this.library.identifier,
            defaultPageValue = defaultPageValue,
        )
        val pageIndex = dbWrapperMain.realmDbStorage.perform(request = pageIndexRequest)
        return pageIndex
    }

    fun loadItemAnnotations(): Pair<RItem, RealmResults<RItem>>? {
        try {
            val itemRequest =
                ReadItemDbRequest(libraryId = this.library.identifier, key = this.key)
            val item = dbWrapperMain.realmDbStorage.perform(request = itemRequest)

            val annotationsRequest = ReadAnnotationsDbRequest(
                attachmentKey = this.key,
                libraryId = this.library.identifier
            )
            val items = dbWrapperMain.realmDbStorage.perform(request = annotationsRequest)
            return item to items
        } catch (error: Exception) {
            Timber.e(error, "ReaderViewModel: can't load annotations")
            return null
        }
    }


    private fun defaultPageValue(ext: String): String {
        when(ext) {
            "epub" -> {
                return "_start"
            }
            "html", "htm" -> {
                return "0"
            }
            "pdf" -> {
                return "0"
            }
            else -> {
                return ""
            }
        }
    }

    fun loadTypeAndPage(rawPage: String): Pair<String, ReaderPage?> {
        when (this.documentFile.extension.lowercase()) {
            "epub" -> {
                return "epub" to ReaderPage.epub(cfi = rawPage)
            }
            "pdf" -> {
                return "pdf" to ReaderPage.pdf(pageIndex = rawPage.toInt())
            }
            "html", "htm" -> {
                val scrollYPercent = rawPage.toDoubleOrNull()
                if (scrollYPercent != null) {
                    return "snapshot" to ReaderPage.html(scrollYPercent = scrollYPercent)
                } else {
                    Timber.e("ReaderViewModel: incompatible lastIndexPage stored for ${this.key} - $rawPage")
                    return "snapshot" to null
                }
            }
            else -> {
                throw Error.incompatibleDocument
            }
        }
    }
    fun generateReaderInitJsonFromInitialAnnotations(items: RealmResults<RItem>): Triple<List<String>, Map<String, NewReaderAnnotation?>, JsonArray> {
        val sortedKeys = mutableListOf<String>()
        val annotations = mutableMapOf<String, NewReaderAnnotation>()
        val jsons = JsonArray()
        for (item in items) {
            val (annotation, json) = generateAnnotationJsonForReader(item) ?: continue
            jsons.add(json)
            sortedKeys.add(annotation.key)
            annotations[item.key] = annotation
            lastReaderJsonByKey[item.key] = json.contentKey()
        }
        return Triple(sortedKeys, annotations, jsons)
    }

    private fun decideFileType(): ReaderFileType {
        return when (val extension = screenFileArgs.extension.lowercase()) {
            "epub" -> {
                ReaderFileType.EPUB
            }
            "html", "htm" -> {
                ReaderFileType.HTML
            }
            "pdf" -> {
                ReaderFileType.PDF
            }
            else -> {
                throw RuntimeException("Unknown extension $extension")
            }
        }
    }

    private fun generateAnnotationJsonForReader(item: RItem): Pair<NewReaderAnnotation, JsonObject>? {
        val isCurrentFilePdf = viewState.fileType == ReaderFileType.PDF
        return if (isCurrentFilePdf) {
            item.pdfAnnotation
        } else {
            item.newReaderAnnotation
        }
    }

    //When user adds new annotation via reader it gets added to DB, which triggers this callback
    //We need to skip it's execution otherwise it will trigger unnecessary reader update, whichc already has the correct state.
    private var ignoreDbCallbackOnReaderInsertionItemKey : String? = null

    private val ignoreDbCallbackOnReaderModificationItemKeys = mutableSetOf<String>()

    private val lastReaderJsonByKey = mutableMapOf<String, String>()

    private fun JsonObject.contentKey(): String {
        val builder = StringBuilder()
        for ((name, value) in entrySet()) {
            if (name == "dateModified") {
                continue
            }
            builder.append(name).append('=').append(value).append(';')
        }
        return builder.toString()
    }

    fun update(
        changeSet: OrderedCollectionChangeSet,
        objects: RealmResults<RItem>,
        isInitial: Boolean,
    ) {
        val frozenObjects = objects.freeze()
        val deletions = changeSet.deletions
        var insertions = changeSet.insertions
        val modifications = changeSet.changes

        if (deletions.isEmpty() && insertions.isEmpty() && modifications.isEmpty()) {
            insertions = IntArray(frozenObjects.size) { it }
        }
        Timber.i("ReaderViewModel: annotations changed in database")
        var keys = (this.snapshotKeys ?: viewState.sortedKeys).toMutableList()
        var annotations = this.annotations
        var texts = this.texts
        var comments = this.comments
        var selectionDeleted = false
        var selectKey: String? = null
        var popoverWasInserted = false

        val updatedKeys = mutableListOf<String>()
        val updatedPdfAnnotations = JsonArray()
        val deletedPdfAnnotations = JsonArray()
        val insertedPdfAnnotations = JsonArray()

        for (index in modifications) {
            if (index >= keys.size) {
                Timber.w(
                    "ReaderViewModel: tried modifying index out of bounds! keys.count=${keys.size}; index=$index; deletions=$deletions; insertions=$insertions; modifications=$modifications"
                )
                continue
            }

            val key = keys[index]
            val item = objects.where().key(key).findFirst() ?: continue
            val (annotation, json) = generateAnnotationJsonForReader(item) ?: continue

            Timber.w("ReaderViewModel: update annotation $key")
            annotations[key] = annotation
            val isOwnEditEcho = ignoreDbCallbackOnReaderModificationItemKeys.remove(key)
            val isSyncResponseVersionBump = item.changeType == UpdatableChangeType.syncResponse.name
            val contentKey = json.contentKey()
            val isUnchanged = lastReaderJsonByKey.put(key, contentKey) == contentKey
            if (!isOwnEditEcho && !isSyncResponseVersionBump && !isUnchanged) {
                updatedPdfAnnotations.add(json)
            }

            if (!isSyncResponseVersionBump && !isUnchanged &&
                (annotation.type == AnnotationType.image || annotation.type == AnnotationType.ink || annotation.type == AnnotationType.text)
            ) {
                readerRequestAnnotationImageRenderEventStream.emitAsync(listOf(key))
            }

            if (canUpdate(key = key, item = item)) {
                Timber.i("ReaderViewModel: update sidebar key $key")
                updatedKeys.add(key)

                if (item.changeType == UpdatableChangeType.sync.name) {
                    Timber.i("ReaderViewModel: update comment")
                    var textCacheTuple: Pair<String, Map<TextStyle, String>>?
                    val comment: String?
                    when (annotation.type) {
                        AnnotationType.highlight, AnnotationType.underline -> {
                            textCacheTuple = annotation.text?.let {
                                it to mapOf(this.textFont to it)
                            }
                        }
                        AnnotationType.note, AnnotationType.image, AnnotationType.ink, AnnotationType.text -> {
                            textCacheTuple = null
                        }

                    }
                    texts[key] = textCacheTuple
                    when (annotation.type) {
                        AnnotationType.note, AnnotationType.highlight, AnnotationType.image, AnnotationType.underline, AnnotationType.ink -> {
                            comment = annotation.comment //TODO comment attribute conversion
                            comments[key] = comment
                        }

                        AnnotationType.text -> {
                            //no-op, text annotation has no comment
                        }
                    }
                }
            }
        }

        var shouldCancelUpdate = false

        for (index in deletions.reversed()) {
            if (index >= keys.size) {
                Timber.w(
                    "ReaderViewModel: tried removing index out of bounds! keys.count=${keys.size}; index=$index; deletions=$deletions; insertions=$insertions; modifications=$modifications"
                )
                shouldCancelUpdate = true
                break
            }

            val key = keys.removeAt(index)
            annotations[key] = null
            lastReaderJsonByKey.remove(key)
            deletedPdfAnnotations.add(key)
            Timber.i("ReaderViewModel: delete key $key")

            if (viewState.selectedAnnotationKey == key) {
                Timber.i("ReaderViewModel: deleted selected annotation")
                selectionDeleted = true
            }
        }

        if (shouldCancelUpdate) {
            return
        }

        for (index in insertions) {
            if (index > keys.size) {
                Timber.w("ReaderViewModel: tried inserting index out of bounds! keys.count=${keys.size}; index=$index; deletions=$deletions; insertions=$insertions; modifications=$modifications")
                shouldCancelUpdate = true
                break
            }

            val item = objects[index]!!

            val generatedAnnotation = generateAnnotationJsonForReader(item)
            if (generatedAnnotation == null) {
                Timber.w("ReaderViewModel: tried adding invalid annotation")
                shouldCancelUpdate = true
                break
            }
            val (annotation, json) = generatedAnnotation

            keys.add(index, item.key)
            annotations[item.key] = annotation
            lastReaderJsonByKey[item.key] = json.contentKey()
            if (viewState.annotationPopoverKey == item.key) {
                popoverWasInserted = true
            }
            Timber.i("ReaderViewModel: insert key ${item.key}")
            when (item.changeType) {
                UpdatableChangeType.user.name -> {
                    //TODO check if sidebar is visible
                    val sidebarVisible = false
                    val isNote =
                        annotation.type == AnnotationType.note
                    if (!this.sidebarEditingEnabled && (sidebarVisible || isNote)) {
                        selectKey = item.key
                        Timber.i("select new annotation")
                    }

                }

                UpdatableChangeType.sync.name, UpdatableChangeType.syncResponse.name -> {
                    insertedPdfAnnotations.add(json)
                    Timber.i("ReaderViewModel: insert annotation")
                }
            }
        }
        if (shouldCancelUpdate) {
            return
        }

        this.annotations = annotations
        this.comments = comments

        updateState {
            if (this@ReaderViewModel.snapshotKeys == null) {
                copy(
                    sortedKeys = keys,
                    annotationsUpdatedCounter = annotationsUpdatedCounter + 1,
                )
            } else {
                this@ReaderViewModel.snapshotKeys = keys
                copy(
                    sortedKeys = filteredKeys(
                        snapshot = keys,
                        term = viewState.annotationSearchTerm,
                        filter = viewState.annotationFilter
                    ),
                    annotationsUpdatedCounter = annotationsUpdatedCounter + 1,
                )
            }
        }
        viewModelScope.launch {
            if (isInitial) {
                val rawPage = loadRawPage()
                val (type, page) = loadTypeAndPage(rawPage = rawPage)
                val (sortedKeys, annotations, json) = generateReaderInitJsonFromInitialAnnotations(
                    items = objects
                )
                val documentData = ReaderDocumentData(
                    type = type,
                    file = this@ReaderViewModel.documentFile,
                    annotationsJson = json,
                    page = page,
                    selectedAnnotationKey = viewState.selectedAnnotationKey,
                    initialLocation = pendingInitialLocation,
                )
                pendingInitialLocation = null
                readerWebCallChainExecutor.loadDocument(
                    data = documentData,
                    isDark = pdfReaderCurrentThemeEventStream.currentValue()!!.isDark
                )
            } else {
                var shouldIgnoreUpdate = false
                if (insertedPdfAnnotations.size() == 1) {
                    val insertedKey = (insertedPdfAnnotations[0].asJsonObject)["id"].asString
                    if (insertedKey == ignoreDbCallbackOnReaderInsertionItemKey) {
                        ignoreDbCallbackOnReaderInsertionItemKey = null
                        shouldIgnoreUpdate = true
                    }
                }
                //TODO remove later if it doesnt lead to new issues
//                if (!shouldIgnoreUpdate) {
                if (!updatedPdfAnnotations.isEmpty || !insertedPdfAnnotations.isEmpty || !deletedPdfAnnotations.isEmpty) {
                    readerWebCallChainExecutor.updateView(
                        modifications = updatedPdfAnnotations,
                        insertions = insertedPdfAnnotations,
                        deletions = deletedPdfAnnotations
                    )
                }
//                }

            }

            this@ReaderViewModel.texts = texts
            if (popoverWasInserted) {
                //TODO show popover
            }

            val key = selectKey
//            if (key != null) {
//                _select(key = key, didSelectInDocument = true)
//            } else
            if (selectionDeleted) {
                _select(key = null, didSelectInDocument = true)
            }

//        if (selectionDeleted) {
//            _select(key = null, didSelectInDocument = true)
//            updateState {
//                copy(
//                    annotationPopoverKey = null,
//                    annotationPopoverRect = null
//                )
//            }
//            //TODO show popover
//        }
            if ((this@ReaderViewModel.snapshotKeys ?: viewState.sortedKeys).isEmpty()) {
                this@ReaderViewModel.sidebarEditingEnabled = false
            }
            triggerEffect(ReaderViewEffect.ScreenRefresh)
        }

    }

    private fun startObservingItem() {
        this.item?.addChangeListener(RealmObjectChangeListener<RItem> { item, changeSet ->
            if (changeSet?.changedFields?.contains("fields") == true && !changeSet.isDeleted) {
                checkWhetherMd5Changed(item)
            }
        })
    }

    private fun startObservingAnnotationResults() {
        this.annotationItems?.addChangeListener { items, changeSet ->
            when (changeSet.state) {
                OrderedCollectionChangeSet.State.INITIAL -> {
                    update(changeSet, items, isInitial = true)
                }

                OrderedCollectionChangeSet.State.UPDATE -> {
                    update(changeSet, items, isInitial = false)
                }

                OrderedCollectionChangeSet.State.ERROR -> {
                    Timber.e(changeSet.error, "ReaderViewModel: could not load results")
                }

                else -> {
                    //no-op
                }
            }
        }
    }

    override fun onCleared() {
        context.unregisterComponentCallbacks(trimMemoryCallbacks)
        EventBus.getDefault().unregister(this)
        progressHandler.unMuteProgressToolbarForScreen()

        item?.removeAllChangeListeners()
        annotationItems?.removeAllChangeListeners()

        deinitialiseReader()
        super.onCleared()
    }

    private fun deinitialiseReader() {
        lastReadWatcher.submit(key = this.key, libraryId = this.library.identifier, date = Date())
        this.readerDirectory.deleteRecursively()
    }

    fun setupWebCallChainEventStream() {
        webCallChainEventStream.flow()
            .onEach { result ->
                process(result)
            }
            .launchIn(viewModelScope)
    }

    private suspend fun process(result: Result<ReaderWebData>) {
        if (result is Result.Failure) {
            val customException = (result.exception as? ReaderWebError)?: return
            val errorMessage = when (customException) {
                ReaderWebError.failedToInitializeWebView -> {
                    Timber.e("ReaderViewModel: Worker's JS failed to initialize")
                    context.getSafeString(Strings.retrieve_metadata_error_failed_to_initialize)
                }
            }
            //TODO process error
            return
        }
        val successValue = (result as Result.Success).value
        when (successValue) {
            ReaderWebData.loadDocument -> {
                load()
            }

            is ReaderWebData.parseOutline -> {
                parseOutline(successValue.params)
                loadOutlines()
            }
            ReaderWebData.deselectSelectedAnnotation -> {
                deselectSelectedAnnotation()
            }
            is ReaderWebData.processDocumentSearchResults -> {
                val resultParams = successValue.params.get("params")?.takeIf { it.isJsonObject }?.asJsonObject
                currentSearchResultIndex = resultParams?.get("index")?.takeIf { it.isJsonPrimitive }?.asInt ?: -1
                searchResultsTotal = resultParams?.get("total")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                currentSearchResultPositionJson = resultParams?.get("annotation")
                    ?.takeIf { it.isJsonObject }?.asJsonObject
                    ?.get("position")?.takeIf { it.isJsonObject }?.toString()
                readerSearchResultsEventStream.emitAsync(
                    ReaderSearchResultsData(
                        successValue.params
                    )
                )
            }
            is ReaderWebData.saveAnnotations -> {
                saveAnnotations(successValue.params)
            }
            is ReaderWebData.deleteAnnotations -> {
                remove(successValue.keys)
            }
            is ReaderWebData.setUndoRedoState -> {
                updateState {
                    copy(canUndo = successValue.canUndo, canRedo = successValue.canRedo)
                }
            }
            is ReaderWebData.selectAnnotationFromDocument -> {
                selectAnnotationFromDocument(successValue.key, successValue.inlineTextEditing)
            }
            is ReaderWebData.setSelectedTextParams -> {
                setSelectedTextParams(successValue.params)
            }
            ReaderWebData.clearSelectedTextParams -> {
                clearSelectedTextParams()
            }
            is ReaderWebData.setViewState -> {
                setViewState(successValue.params)
            }
            is ReaderWebData.setViewStats -> {
                setViewStats(successValue.params)
            }
            is ReaderWebData.showUrl -> {
                showUrl(successValue.url)
            }
            ReaderWebData.toggleInterfaceVisibility -> {
                decideTopBarAndBottomBarVisibility()
            }

            ReaderWebData.onEdgePageTurnTap -> {
                onDocumentUserGestureDetected()
            }

            ReaderWebData.onViewContentInitialized -> {
                val tool = viewState.activeTool
                val color = tool?.let { viewState.toolColors[it] }
                if (tool != null && color != null) {
                    updateAnnotationToolDrawColorAndSize(annotationTool = tool, colorHex = color)
                }
                if (!savedSearchTerm.isEmpty()) {
                    readerWebCallChainExecutor.search(savedSearchTerm)
                }

                updateState {
                    copy(isReaderLoading = false)
                }
                readerWebCallChainExecutor.updateInterface(pdfReaderCurrentThemeEventStream.currentValue()!!.isDark)
            }

            is ReaderWebData.setReadingModeEnabled -> {
                updateState {
                    copy(readingModeEnabled = successValue.enabled)
                }
                if (successValue.enabled && !viewState.isTopBarVisible) {
                    updateState {
                        copy(isTopBarVisible = true, isScrubberSuppressedByScroll = false)
                    }
                }
            }

            else -> {
                //no-op
            }
        }
    }

    fun setViewState(params: JsonObject) {
        val state = params["state"]?.asJsonObject
        if (state == null) {
            Timber.e("ReaderViewModel: invalid params - $params")
            return
        }

        val page: String

        val pageIndex = state["pageIndex"]
        val scrollPercent = state["scrollYPercent"]
        if (pageIndex != null && pageIndex.isJsonPrimitive) {
            page = pageIndex.asString
        } else if (scrollPercent != null && scrollPercent.isJsonPrimitive) {
            page = "${scrollPercent.asDouble.rounded(1)}"
        } else if (state["cfi"]?.asString != null) {
            page = state["cfi"].asString
        } else {
            return
        }

        lastReadWatcher.submitAfterDelay(
            key = this.key,
            libraryId = this.library.identifier,
            date = Date()
        )

        if (viewState.fileType == ReaderFileType.PDF) {
            triggerEffect(
                ReaderViewEffect.OnPageChanged(page.toInt())
            )
        }

        val request = StorePageForItemDbRequest(key = this.key, libraryId = this.library.identifier, page = page)

        viewModelScope.launch {
            perform(
                dbWrapper = dbWrapperMain,
                request = request
            ).ifFailure {
                Timber.e(it, "ReaderViewModel: can't store page")
                return@launch
            }
        }
    }

    private fun setViewStats(params: JsonObject) {
        restartDisableForceScreenOnTimer()

        val stats = params["stats"]?.takeIf { it.isJsonObject }?.asJsonObject
        fun JsonObject.intOrNull(key: String): Int? =
            this[key]?.takeIf { it.isJsonPrimitive }?.asInt
        fun JsonObject.stringOrNull(key: String): String? =
            this[key]?.takeIf { it.isJsonPrimitive }?.asString
        fun JsonObject.boolOrNull(key: String): Boolean? =
            this[key]?.takeIf { it.isJsonPrimitive }?.asBoolean

        val pageIndex = stats?.intOrNull("pageIndex")
        val pagesCount = stats?.intOrNull("pagesCount")
        val pageLabel = stats?.stringOrNull("pageLabel")
        val usePhysicalPageNumbers = stats?.boolOrNull("usePhysicalPageNumbers") ?: false
        val canNavigateBack = stats?.boolOrNull("canNavigateBack") ?: false
        val canNavigateForward = stats?.boolOrNull("canNavigateForward") ?: false

        if (viewState.canNavigateBack != canNavigateBack || viewState.canNavigateForward != canNavigateForward) {
            updateState { copy(canNavigateBack = canNavigateBack, canNavigateForward = canNavigateForward) }
        }

        // Hide the indicator unless we have what we need to build it: a page
        // (label, or 1-based index) and a percentage (index over total pages).
        val pageProgress = if (pageIndex != null && pagesCount != null && pagesCount > 0) {
            val page = if (!pageLabel.isNullOrBlank()) pageLabel else (pageIndex + 1).toString()
            val prefix = context.getString(
                if (usePhysicalPageNumbers) Strings.page else Strings.location
            )
            val percent = (pageIndex.toDouble() / pagesCount * 100).roundToInt()
            "$prefix $page ($percent%)"
        } else {
            null
        }

        val pageIndicator = if (pageIndex != null && pagesCount != null && pagesCount > 0) {
            "${pageIndex + 1} of $pagesCount"
        } else {
            null
        }

        if (viewState.pageProgress != pageProgress || viewState.pageIndicator != pageIndicator) {
            updateState { copy(pageProgress = pageProgress, pageIndicator = pageIndicator) }
        }
    }

    private fun setSelectedTextParams(params: JsonObject) {
        val text = params["annotation"]
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?.get("text")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.takeIf { it.isNotBlank() }

        this.selectedTextParams = params.takeIf { text != null }
        updateState {
            copy(selectedText = text)
        }
        readerWebView?.invalidateSelectionActionMode()
    }

    private fun clearSelectedTextParams() {
        this.selectedTextParams = null
        updateState {
            copy(selectedText = null)
        }
        readerWebView?.invalidateSelectionActionMode()
    }

    private fun copySelectedTextToClipboard(): Boolean {
        val text = viewState.selectedText ?: return false
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Copied Text", text))
        return true
    }

    fun load() {
        try {

            this.annotations = mutableMapOf()
            this.comments = mutableMapOf()

            this.snapshotKeys = null
            updateState {
                copy(
                    sortedKeys = emptyList()
                )
            }

            val (item, annotationItems) = loadItemAnnotations() ?: return

            if (checkWhetherMd5Changed(item)) {
                return
            }

            this.item?.removeAllChangeListeners()
            this.item = item
            startObservingItem()

            this.annotationItems?.removeAllChangeListeners()
            this.annotationItems = annotationItems
            startObservingAnnotationResults()

            lastReadWatcher.submit(key = this.key, libraryId = this.library.identifier, date = Date())
        } catch (e: Exception) {
            Timber.e(e, "ReaderViewModel: could not load document")
        }
    }


    fun checkWhetherMd5Changed(item: RItem): Boolean {
        val md5 = FileHelper.cachedMD5(this.originalFile)
        if (md5 == null || item.backendMd5.isEmpty() || item.backendMd5 == md5) {
            return false
        }
        //TODO show document changed alert
        return true
    }

    fun hidePdfSearch() {
        updateState {
            copy(
                showPdfSearch = false
            )
        }
    }
    fun togglePdfSearch() {
        updateState {
            copy(showPdfSearch = !showPdfSearch)
        }

    }

    fun toggleSideBar() {
        val newShowSideBarState = !viewState.showSideBar
        updateState {
            copy(showSideBar = newShowSideBarState)
        }
        val selectedAnnotationKey = viewState.selectedAnnotationKey
        if (newShowSideBarState && selectedAnnotationKey != null) {
            val index = displayedSortedKeys().indexOf(selectedAnnotationKey)
            if (index != -1) {
                triggerEffect(
                    ReaderViewEffect.ScrollSideBar(index)
                )
            }
        }
    }

    fun onToolbarPositionChange(position: ReaderToolbarPosition) {
        defaults.setReaderToolbarPosition(position)
        updateState {
            copy(
                toolbarPosition = position,
                // A pinned toolbar takes the place of the top bar, which also hides the sidebar button.
                showSideBar = showSideBar && position != ReaderToolbarPosition.Pinned,
            )
        }
    }

    fun onToolbarDragChange(isDragging: Boolean) {
        updateState {
            copy(isToolbarDragging = isDragging)
        }
    }

    fun toggleToolbarButton() {
        updateState {
            copy(showCreationToolbar = !viewState.showCreationToolbar)
        }
        val tool = viewState.activeTool ?: return
        toggle(tool)
    }

    fun annotation(key: String): ReaderAnnotation? {
        return this.annotations[key]
    }

    fun displayedSortedKeys(): List<String> {
        if (!viewState.readingModeEnabled) {
            return viewState.sortedKeys
        }
        return viewState.sortedKeys.filter { key ->
            when (annotation(key)?.type) {
                AnnotationType.highlight, AnnotationType.underline, AnnotationType.note -> true
                else -> false
            }
        }
    }

    fun onCommentFocusFieldChange(annotationKey: String) {
        viewModelScope.launch {
            val annotation =
                annotation(annotationKey)
                    ?: return@launch
            selectAnnotationFromDocument(key = annotationKey)

            updateState {
                copy(
                    commentFocusKey = annotationKey,
                    commentFocusText = annotation.comment
                )
            }
        }
    }

    fun onCommentTextChange(annotationKey: String, comment: String) {
        updateState {
            copy(commentFocusText = comment)
        }
        pendingComment = annotationKey to comment
        pendingCommentJob?.cancel()
        pendingCommentJob = viewModelScope.launch {
            delay(500)
            flushPendingComment()
        }
    }

    private fun searchAnnotations(term: String) {
        val trimmedTerm = term.trim().trim { it == '\n' }
        filterAnnotations(term = trimmedTerm, filter = viewState.annotationFilter)
    }

    fun onAnnotationSearch(text: String) {
        updateState {
            copy(annotationSearchTerm = text)
        }
        onAnnotationSearchStateFlow.tryEmit(text)
    }

    private fun setupAnnotationSearchStateFlow() {
        onAnnotationSearchStateFlow
            .drop(1)
            .debounce(150)
            .map { text ->
                searchAnnotations(text)
            }
            .launchIn(viewModelScope)
    }

    fun onTagsClicked(annotation: ReaderAnnotation) {
        viewModelScope.launch {
            selectAnnotationFromDocument(key = annotation.key)

            val selected = annotation.tags.map { it.name }.toSet()

            this@ReaderViewModel.annotationEditReaderKey = annotation.key

            ScreenArguments.tagPickerArgs = TagPickerArgs(
                libraryId = this@ReaderViewModel.library.identifier,
                selectedTags = selected,
                tags = emptyList(),
                callPoint = TagPickerResult.CallPoint.ReaderScreen,
            )

            triggerEffect(ReaderViewEffect.NavigateToTagPickerScreen)
        }

    }

    fun selectAnnotation(key: String) {
        viewModelScope.launch {
            if (!this@ReaderViewModel.sidebarEditingEnabled && key != viewState.selectedAnnotationKey) {
                setCommentActive(true)
                _select(key = key, didSelectInDocument = false)
            }
        }
    }

    fun setSidebarSliderSelectedOption(option: ReaderSliderOptions) {
        updateState {
            copy(sidebarSliderSelectedOption = option)
        }
    }

    fun showFilterPopup() {
        val colors = mutableSetOf<String>()
        val tags = mutableSetOf<Tag>()

        val processAnnotation: (ReaderAnnotation) -> Unit = { annotation ->
            colors.add(annotation.color)
            for (tag in annotation.tags) {
                tags.add(tag)
            }
        }

        for (annotation in this.annotations.values) {
            processAnnotation(annotation!!)
        }

        val sortedTags = tags.sortedWith { lTag, rTag ->
            if (lTag.color.isEmpty() == rTag.color.isEmpty()) {
                return@sortedWith lTag.name.compareTo(other = rTag.name, ignoreCase = true)
            }
            if (!lTag.color.isEmpty() && rTag.color.isEmpty()) {
                return@sortedWith 1
            }
            -1
        }

        val sortedColors = mutableListOf<String>()
        AnnotationsConfig.allColors.forEach { color ->
            if (colors.contains(color)) {
                sortedColors.add(color)
            }
        }

        val args = ReaderFilterArgs(
            filter = viewState.annotationFilter,
            availableColors = sortedColors,
            availableTags = sortedTags
        )

        ScreenArguments.readerFilterArgs = args
        if (isTablet) {
            triggerEffect(ReaderViewEffect.ShowPdfFilters)
        } else {
            updateState {
                copy(readerFilterArgs = args)
            }
        }

    }

    fun onOutlineSearch(search: String) {
        if (search == viewState.outlineSearchTerm) {
            return
        }
        updateState {
            copy(outlineSearchTerm = search)
        }
        onOutlineSearchStateFlow.tryEmit(search)
    }

    private fun searchOutlines(search: String) {
        createSnapshot(search = search)
    }

    private fun setupOutlineSearchStateFlow() {
        onOutlineSearchStateFlow
            .drop(1)
            .debounce(150)
            .map { text ->
                searchOutlines(text)
            }
            .launchIn(viewModelScope)
    }

    fun onOutlineItemTapped(outline: ReaderWrapperOutline) {
        viewModelScope.launch {
            if (!outline.isActive) {
                return@launch
            }
            focus(location = outline.location)
            if (!isTablet) {
                toggleSideBar()
            }
        }
    }

    private suspend fun selectAndFocusAnnotationInDocument(centerInDocument: Boolean = true) {
        val selectedKey = viewState.selectedAnnotationKey
        val annotation = selectedKey?.let { annotation(it) }
        if (annotation != null) {
            val location = viewState.focusDocumentLocationAnnotationKey
            if (location != null) {
                focus(selectedKey)
            } else if (annotation.type != AnnotationType.ink
                || viewState.activeTool != ReaderAnnotationTool.ink
            ) {
                select(selectedKey, centerInDocument = centerInDocument)
            }
        } else {
            select(null, centerInDocument = centerInDocument)
        }
    }

    private suspend fun select(
        annotationKey: String?,
        centerInDocument: Boolean = true,
    ) {
        if (annotationKey != null) {
            selectInDocument(annotationKey, centerInDocument)
        } else {
            //TODO may need to check whether some annotation is actually selected in reader
            //Otherwise might lead to callback loop
            readerWebCallChainExecutor.deselectText()
        }
    }


    fun onOutlineItemChevronTapped(outline: ReaderWrapperOutline) {
        val expandedNodes = viewState.outlineExpandedNodes
        val newState = if (expandedNodes.contains(outline.id)) {
            expandedNodes - outline.id
        } else {
            expandedNodes + outline.id
        }
        updateState {
            copy(outlineExpandedNodes = newState)
        }
    }

    fun onShareButtonTapped() {
        updateState {
            copy(showSharePopup = true)
        }
    }

    fun dismissSharePopup() {
        updateState {
            copy(showSharePopup = false)
        }
    }

    fun onExportPdf() {
        dismissSharePopup()
        triggerEffect(ReaderViewEffect.ExportPdf(this.originalFile))
    }

    fun onExportAnnotatedPdf() {
        dismissSharePopup()
        if (viewState.isExportingPdf) {
            return
        }
        updateState {
            copy(isExportingPdf = true)
        }
        viewModelScope.launch {
            try {
                val annotationsJson = loadPdfAnnotationsJsonForExport()
                val exportedFile = pdfWorkerExportController.exportWithAnnotations(
                    file = this@ReaderViewModel.originalFile,
                    annotationsJson = annotationsJson,
                )
                triggerEffect(ReaderViewEffect.ExportPdf(exportedFile))
            } catch (e: TimeoutCancellationException) {
                Timber.e(e, "ReaderViewModel: annotated pdf export timed out")
                triggerEffect(ReaderViewEffect.ShowPdfExportFailed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "ReaderViewModel: can't export annotated pdf")
                triggerEffect(ReaderViewEffect.ShowPdfExportFailed)
            } finally {
                updateState {
                    copy(isExportingPdf = false)
                }
            }
        }
    }

    private fun loadPdfAnnotationsJsonForExport(): String {
        val (_, items) = loadItemAnnotations() ?: throw IllegalStateException("Can't load annotations")
        val jsons = JsonArray()
        for (item in items) {
            val json = item.pdfAnnotation?.second ?: continue
            jsons.add(json)
        }
        return jsons.toString()
    }

    fun onMoreOptionsForItemClicked() {
        annotationEditReaderKey = viewState.selectedAnnotationKey

        val selectedAnnotation = annotationEditReaderKey?.let { this.annotations[it] }
        val args = ReaderAnnotationMoreArgs(
            selectedAnnotation = selectedAnnotation,
            library = this.library,
        )
        ScreenArguments.readerAnnotationMoreArgs = args
        if (isTablet) {
            triggerEffect(ReaderViewEffect.ShowReaderAnnotationMore)
        } else {
            updateState {
                copy(readerAnnotationMoreArgs = args)
            }
        }
    }

    fun hidePdfAnnotationMoreView() {
        updateState {
            copy(
                readerAnnotationMoreArgs = null
            )
        }
    }

    private fun set(
        type: AnnotationType,
        color: String,
        fontSize: Float,
        lineWidth: Float,
        pageLabel: String,
        text: String,
        key: String
    ) {
        val annotation = this.annotations[key]
        if (annotation != null && annotation.type == type && annotation.pageLabel == pageLabel
            && (annotation.text ?: "") == text
        ) {
            editAnnotation(key = key, color = color, fontSize = fontSize, lineWidth = lineWidth)
            return
        }

        val values = mapOf(
            KeyBaseKeyPair(
                key = FieldKeys.Item.Annotation.type,
                baseKey = null
            ) to type.name,
            KeyBaseKeyPair(
                key = FieldKeys.Item.Annotation.pageLabel,
                baseKey = null
            ) to pageLabel,
            KeyBaseKeyPair(key = FieldKeys.Item.Annotation.text, baseKey = null) to text,
            KeyBaseKeyPair(key = FieldKeys.Item.Annotation.color, baseKey = null) to color,
            KeyBaseKeyPair(
                key = FieldKeys.Item.Annotation.Position.lineWidth,
                baseKey = FieldKeys.Item.Annotation.position
            ) to "${lineWidth.rounded(3)}",
            KeyBaseKeyPair(
                key = FieldKeys.Item.Annotation.Position.fontSize,
                baseKey = FieldKeys.Item.Annotation.position
            ) to "${fontSize.rounded(3)}",

        )
        val request = editItemFieldsDbRequestFactory.create(
            key = key,
            libraryId = this.library.identifier,
            fieldValues = values,
        )

        viewModelScope.launch {
            perform(
                dbWrapper = dbWrapperMain,
                request = request
            ).ifFailure {
                Timber.e(it, "ReaderViewModel: can't set color $key")
                updateState {
                    copy(error = Error.cantUpdateAnnotation)
                }
                return@launch
            }
        }
    }

    private fun removeAnnotation(key: String) {
        //TODO hide popover
        viewModelScope.launch {
            readerWebCallChainExecutor.deleteAnnotations(listOf(key))
        }
    }

    private fun remove(keys: List<String>) {
        if(keys.isEmpty()) { return }

        val request = MarkObjectsAsDeletedDbRequest(clazz = RItem::class, keys = keys, libraryId = this.library.identifier)

        viewModelScope.launch {
            perform(
                dbWrapper = dbWrapperMain,
                request = request
            ).ifFailure {
                Timber.e(it, "ReaderViewModel: can't remove annotations $keys")
                return@launch
            }
        }
    }

    fun showToolOptions() {
        val tool = viewState.activeTool ?: return
        val colorHex = viewState.toolColors[tool]
        val size: Float? = when (tool) {
            ReaderAnnotationTool.ink -> this.activeLineWidth
            ReaderAnnotationTool.text -> this.activeFontSize
            ReaderAnnotationTool.eraser -> this.activeEraserSize
            else -> null
        }

        val args = ReaderColorPickerArgs(
            tool = tool,
            colorHex = colorHex,
            size = size,
        )
        ScreenArguments.readerColorPickerArgs = args
        if (isTablet) {
            triggerEffect(ReaderViewEffect.ShowReaderColorPicker)
        } else {
            updateState {
                copy(readerColorPickerArgs = args)
            }
        }
    }

    private suspend fun setToolOptions(hex: String?, size: Float?, tool: ReaderAnnotationTool) {
        if (hex != null) {
            when (tool) {
                ReaderAnnotationTool.highlight -> {
                    defaults.setHighlightColorHex(hex)
                }
                ReaderAnnotationTool.note -> {
                    defaults.setNoteColorHex(hex)
                }
                ReaderAnnotationTool.image -> {
                    defaults.setSquareColorHex(hex)
                }
                ReaderAnnotationTool.ink -> {
                    defaults.setInkColorHex(hex)
                }
                ReaderAnnotationTool.text -> {
                    defaults.setTextColorHex(hex)
                }
                ReaderAnnotationTool.underline -> {
                    defaults.setUnderlineColorHex(hex)
                }

                ReaderAnnotationTool.eraser -> {
                    //no-op
                }
            }
        }
        if (size != null) {
            when (tool) {
                ReaderAnnotationTool.eraser -> {
                    defaults.setActiveEraserSize(size)
                }
                ReaderAnnotationTool.ink -> {
                    defaults.setActiveLineWidth(size)
                }
                ReaderAnnotationTool.text -> {
                    defaults.setActiveFontSize(size)
                }
                else -> {
                    //no-op
                }
            }
        }
        if (hex != null) {
            updateState {
                copy(toolColors = viewState.toolColors + (tool to hex))
            }
        }
        if (size != null) {
            when (tool) {
                ReaderAnnotationTool.ink -> {
                    this.activeLineWidth = size
                }
                ReaderAnnotationTool.eraser -> {
                    this.activeEraserSize = size
                }
                ReaderAnnotationTool.text -> {
                    this.activeFontSize = size
                }
                else -> {
                    //no-op
                }
            }
        }
        updateAnnotationToolDrawColorAndSize(annotationTool = tool, colorHex = hex)
    }

    private suspend fun updateAnnotationToolDrawColorAndSize(
        annotationTool: ReaderAnnotationTool,
        colorHex: String? = null
    ) {
        // Don't clear the tool first, going through the pointer tool makes the reader forget a detected pen
        when (annotationTool) {
            ReaderAnnotationTool.ink -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "ink",
                    colorHex = colorHex!!,
                    size = this.activeLineWidth
                )
            }

            ReaderAnnotationTool.text -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "text",
                    colorHex = colorHex!!,
                    size = this.activeFontSize
                )
            }

            ReaderAnnotationTool.highlight -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "highlight",
                    colorHex = colorHex!!,
                )
            }

            ReaderAnnotationTool.note -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "note",
                    colorHex = colorHex!!,
                )
            }

            ReaderAnnotationTool.image -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "image",
                    colorHex = colorHex!!,
                )
            }

            ReaderAnnotationTool.underline -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "underline",
                    colorHex = colorHex!!,
                )
            }

            ReaderAnnotationTool.eraser -> {
                readerWebCallChainExecutor.setTool(
                    toolName = "eraser",
                    size = this.activeEraserSize
                )
            }
        }
        _select(key = null, didSelectInDocument = true)
        updateState {
            copy(activeTool = annotationTool)
        }
        triggerEffect(ReaderViewEffect.ScreenRefresh)
    }



    private fun openAnnotationDialog(suppressPopup: Boolean = false) {
        val showAnnotationPopup = !suppressPopup && !viewState.showSideBar && viewState.selectedAnnotationKey != null
        if (showAnnotationPopup) {
            annotationEditReaderKey = viewState.selectedAnnotationKey
            val selectedAnnotation = annotationEditReaderKey?.let { this.annotations[it] }
            val readerAnnotationArgs = ReaderAnnotationArgs(
                selectedAnnotation = selectedAnnotation,
                library = this.library
            )
            ScreenArguments.readerAnnotationArgs = readerAnnotationArgs
            if (!isTablet) {
                updateState {
                    copy(readerAnnotationArgs = readerAnnotationArgs)
                }
            }
        }

        val index = displayedSortedKeys().indexOf(viewState.selectedAnnotationKey)
        triggerEffect(
            ReaderViewEffect.ShowPdfAnnotationAndUpdateAnnotationsList(
                index,
                showAnnotationPopup
            )
        )
    }


    fun hideAnnotationView() {
//        clearSelectedAnnotations()
        updateState {
            copy(
                readerAnnotationArgs = null
            )
        }
    }

    private fun setColor(color: String, key: String) {
        editAnnotation(key = key, color = color)
    }

    private fun editAnnotation(
        key: String,
        color: String? = null,
        fontSize: Float? = null,
        lineWidth: Float? = null,
        comment: String? = null,
    ) {
        val changes = annotationChanges(
            key = key,
            color = color,
            fontSize = fontSize,
            lineWidth = lineWidth,
            comment = comment,
        ) ?: return

        viewModelScope.launch {
            readerWebCallChainExecutor.editAnnotation(changes)
        }
    }

    private fun annotationChanges(
        key: String,
        color: String? = null,
        fontSize: Float? = null,
        lineWidth: Float? = null,
        comment: String? = null,
    ): JsonObject? {
        val annotation = this.annotations[key]
        if (annotation == null) {
            Timber.w("ReaderViewModel: can't edit unknown annotation $key")
            return null
        }

        val changes = JsonObject()
        if (color != null) {
            val hex = if (color.startsWith("#")) color else "#$color"
            if (!hex.equals(annotation.displayColor, ignoreCase = true)) {
                changes.addProperty("color", hex)
            }
        }

        if (comment != null && comment != annotation.comment) {
            changes.addProperty("comment", comment)
        }

        val position = JsonObject()
        if (fontSize != null && annotation.type == AnnotationType.text
            && fontSize.rounded(3) != (annotation.fontSize ?: 0f).rounded(3)
        ) {
            position.addProperty("fontSize", fontSize.rounded(3))
        }
        if (lineWidth != null && annotation.type == AnnotationType.ink
            && lineWidth.rounded(3) != (annotation.lineWidth ?: 0f).rounded(3)
        ) {
            position.addProperty("width", lineWidth.rounded(3))
        }
        if (position.size() > 0) {
            changes.add("position", position)
            changes.addProperty("sortIndex", annotation.sortIndex)
        }

        if (changes.size() == 0) {
            return null
        }
        changes.addProperty("id", key)
        return changes
    }

    private var previousSidebarVisibilityState = false

    private fun decideTopBarAndBottomBarVisibility() = viewModelScope.launch {
        val isFullyVisible = viewState.isTopBarVisible && !viewState.isScrubberSuppressedByScroll
        val topBarNewVisibilityState = !isFullyVisible
        if (topBarNewVisibilityState) {
            updateState { copy(isScrubberSuppressedByScroll = false) }
        }
        setTopBarVisibility(topBarNewVisibilityState)
        delay(300)//First hide topbar and then with a delay sidebar, creates much nicer visual effect
        if (!topBarNewVisibilityState) {
            this@ReaderViewModel.previousSidebarVisibilityState = viewState.showSideBar
            updateState { copy(showSideBar = false) }
        } else {
            updateState { copy(showSideBar = this@ReaderViewModel.previousSidebarVisibilityState) }
        }
    }

    fun onDocumentUserGestureDetected() {
        if (viewState.fileType != ReaderFileType.PDF) {
            return
        }
        if (viewState.activeTool != null) {
            return
        }
        if (viewState.isTopBarVisible && !viewState.isScrubberSuppressedByScroll) {
            updateState { copy(isScrubberSuppressedByScroll = true) }
        }
    }

    fun navigateToReaderSettings() {
        val args = ReaderSettingsArgs(
            readerSettings = defaults.getReaderSettings(),
            fileType = viewState.fileType,
            readingModeEnabled = viewState.readingModeEnabled,
        )
        val params = navigationParamsMarshaller.encodeObjectToBase64(args)
        if (isTablet) {
            triggerEffect(ReaderViewEffect.ShowReaderSettings(params))
        } else {
            updateState {
                copy(readerSettingsArgs = args)
            }
        }
    }

    private var didSetSDTPack = false

    fun toggleReadingMode() {
        val enable = !viewState.readingModeEnabled
        if (!enable) {
            viewModelScope.launch {
                readerWebCallChainExecutor.setReadingModeEnabled(false)
            }
            return
        }
        viewModelScope.launch {
            try {
                if (!didSetSDTPack) {
                    updateState {
                        copy(readingModeLoading = true)
                    }
                    val pack = documentWorkerController.getOrGenerateSDTPack(
                        file = this@ReaderViewModel.originalFile,
                        onProgress = { progress ->
                            Timber.i("ReaderViewModel: SDT generation progress: $progress")
                        },
                    )
                    readerWebCallChainExecutor.setSDTPack(
                        bytesBase64 = android.util.Base64.encodeToString(
                            pack.bytes,
                            android.util.Base64.NO_WRAP
                        ),
                        packVersion = pack.packVersion,
                        schemaMajorVersion = pack.schemaMajorVersion,
                    )
                    didSetSDTPack = true
                    updateState {
                        copy(readingModeLoading = false)
                    }
                }
                val readerSettings = defaults.getReaderSettings()
                readerWebCallChainExecutor.setAppearance(
                    lineHeight = readerSettings.lineHeight.toDouble(),
                    wordSpacing = readerSettings.wordSpacing.toDouble(),
                    letterSpacing = readerSettings.letterSpacing.toDouble(),
                    pageWidth = readerSettings.pageWidth,
                )
                readerWebCallChainExecutor.setReadingModeEnabled(true)
            } catch (e: Exception) {
                Timber.e(e, "ReaderViewModel: failed to enable reading mode")
                updateState {
                    copy(readingModeLoading = false, error = Error.readingModeUnavailable)
                }
            }
        }
    }

    fun hideSettingsView() {
        updateState {
            copy(
                readerSettingsArgs = null
            )
        }
    }

    fun hideColorPickerView() {
        updateState {
            copy(
                readerColorPickerArgs = null
            )
        }
    }

    fun hideFilterView() {
        updateState {
            copy(
                readerFilterArgs = null
            )
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderSettingsChangeResult) {
        viewModelScope.launch {
            update(result.readerSettings)
        }
    }

    private fun update(readerSettings: ReaderSettings) {
        val wasDark = pdfReaderCurrentThemeEventStream.currentValue()!!.isDark
        defaults.setReaderSettings(readerSettings)
        updatePdfPageAppearanceMode(readerSettings)
        val isThemeChanged = wasDark != pdfReaderCurrentThemeEventStream.currentValue()!!.isDark
        updateAppearanceAccordingToSettings(isSettingsUpdate = true, isThemeChanged = isThemeChanged)
    }

    private fun updateAppearanceAccordingToSettings(isSettingsUpdate: Boolean, isThemeChanged: Boolean) {
        viewModelScope.launch {
            val readerSettings = defaults.getReaderSettings()
            if (isSettingsUpdate) {
                if (isThemeChanged) {
                    readerWebCallChainExecutor.updateInterface(pdfReaderCurrentThemeEventStream.currentValue()!!.isDark)
                    readerThumbnailsInvalidatedEventStream.emitAsync(Unit)
                }
                if (viewState.fileType == ReaderFileType.PDF || viewState.fileType == ReaderFileType.EPUB) {
                    readerWebCallChainExecutor.setSpreadMode(readerSettings.spreadsMode)
                }
                if (viewState.fileType == ReaderFileType.EPUB) {
                    readerWebCallChainExecutor.setFlowMode(readerSettings.pageLayoutFlowMode)
                }
                if (viewState.fileType == ReaderFileType.PDF) {
                    readerWebCallChainExecutor.setScrollMode(readerSettings.scrollMode)
                }
                if (viewState.fileType == ReaderFileType.EPUB || viewState.readingModeEnabled) {
                    readerWebCallChainExecutor.setAppearance(
                        lineHeight = readerSettings.lineHeight.toDouble(),
                        wordSpacing = readerSettings.wordSpacing.toDouble(),
                        letterSpacing = readerSettings.letterSpacing.toDouble(),
                        pageWidth = readerSettings.pageWidth,
                    )
                }
            }

        }
    }

    private fun updatePdfPageAppearanceMode(readerSettings: ReaderSettings) {
        val oldPageAppearanceMode = when (readerSettings.appearanceMode) {
            PageAppearanceMode.LIGHT -> {
                org.zotero.android.pdf.data.PageAppearanceMode.LIGHT
            }

            PageAppearanceMode.DARK -> {
                org.zotero.android.pdf.data.PageAppearanceMode.DARK
            }

            PageAppearanceMode.AUTOMATIC -> {
                org.zotero.android.pdf.data.PageAppearanceMode.AUTOMATIC
            }
        }

        pdfReaderThemeDecider.setPdfPageAppearanceMode(oldPageAppearanceMode)
    }

    private fun showUrl(url: String) {
        triggerEffect(ReaderViewEffect.OpenWebpage(url))
    }

    private fun onHighlight() = viewModelScope.launch {
        saveAnnotationFromSelection(AnnotationType.highlight)
        readerWebCallChainExecutor.deselectText()
    }

    private fun onUnderline() = viewModelScope.launch {
        saveAnnotationFromSelection(AnnotationType.underline)
        readerWebCallChainExecutor.deselectText()
    }

    fun navigatePageHistoryBack() {
        if (!viewState.canNavigateBack) {
            return
        }
        viewModelScope.launch {
            readerWebCallChainExecutor.navigateBack()
        }
    }

    fun navigatePageHistoryForward() {
        if (!viewState.canNavigateForward) {
            return
        }
        viewModelScope.launch {
            readerWebCallChainExecutor.navigateForward()
        }
    }

    private suspend fun scrollReaderIfNeeded(
        location: Map<String, Any>,
        animated: Boolean,
        completion: () -> Unit,
    ) {
//        val locationsPage = location["pageNumber"] ?: location["pageIndex"]
//        if (isCurrentFilePdf() && viewState.currentPdfPageIndex.toString() == locationsPage as String) {
//            completion()
//            return
//        }
        readerWebCallChainExecutor.show(location = location)
        completion()
    }

    private suspend fun focus(location: Map<String, Any>) {
        scrollReaderIfNeeded(location, animated = true, completion = {})
    }

    private suspend fun focus(
        annotationKey: String,
    ) {
//        scrollIfNeeded(pageIndex, true) {
             select(annotationKey = annotationKey)
//        }
    }

    fun initFileType() {
        updateState {
            copy(
                fileType = decideFileType()
            )
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationSizeResult) {
        setLineWidth(key = result.key, width = result.size)
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onEvent(result: ReaderAnnotationFontSizeResult) {
        setFontSize(key = result.key, fontSize = result.size)
    }

    private fun setFontSize(key:String, fontSize: Float) {
        editAnnotation(key = key, fontSize = fontSize)
    }

    private fun setLineWidth(key:String, width: Float) {
        editAnnotation(key = key, lineWidth = width)
    }

}

data class ReaderViewState(
    val selectedText: String? = null,
    val isDark: Boolean = false,
    val error: ReaderViewModel.Error? = null,
    val activeTool: ReaderAnnotationTool? = null,
    val selectedAnnotationKey: String? = null,
    val selectedAnnotationCommentActive: Boolean = false,
    val focusSidebarKey: String? = null,
    val sortedKeys: List<String> = emptyList(),
    val annotationSearchTerm: String = "",
    val annotationFilter: ReaderAnnotationsFilter? = null,
    val annotationPopoverKey: String? = null,
    val annotationPopoverRect: RectF? = null,
    var outlineSearch: String = "",
    val isTopBarVisible: Boolean = true,
    val isScrubberSuppressedByScroll: Boolean = false,
    val showPdfSearch: Boolean = false,
    val showSideBar: Boolean = false,
    val showCreationToolbar: Boolean = false,
    val toolbarPosition: ReaderToolbarPosition = ReaderToolbarPosition.Start,
    val isToolbarDragging: Boolean = false,
    val commentFocusKey: String? = null,
    val commentFocusText: String = "",
    val sidebarSliderSelectedOption: ReaderSliderOptions = ReaderSliderOptions.Annotations,
    val isOutlineEmpty: Boolean = false,
    val outlineSearchTerm: String = "",
    val outlineExpandedNodes: Set<String> = emptySet(),
    val outlineSnapshot: List<ReaderWrapperOutline> = emptyList(),
    val readerAnnotationMoreArgs: ReaderAnnotationMoreArgs? = null,
    val readerAnnotationArgs: ReaderAnnotationArgs? = null,
    val readerSettingsArgs: ReaderSettingsArgs? = null,
    val readerColorPickerArgs: ReaderColorPickerArgs? = null,
    val readerFilterArgs: ReaderFilterArgs? = null,
    val toolColors: Map<ReaderAnnotationTool, String> = emptyMap(),
    val focusDocumentLocationAnnotationKey: String? = null,
    val pageProgress: String? = null,
    val pageIndicator: String? = null,
    val canNavigateBack: Boolean = false,
    val canNavigateForward: Boolean = false,
    val fileType: ReaderFileType = ReaderFileType.EPUB,
    val isReaderLoading: Boolean = true,
    val webViewGeneration: Int = 0,
    val annotationsUpdatedCounter: Int = 0,
    val readingModeEnabled: Boolean = false,
    val readingModeLoading: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val showSharePopup: Boolean = false,
    val isExportingPdf: Boolean = false,
    ) : ViewState {
    fun isAnnotationSelected(annotationKey: String): Boolean {
        return this.selectedAnnotationKey == annotationKey
    }

    fun isOutlineSectionCollapsed(id: String): Boolean {
        val isCollapsed = !outlineExpandedNodes.contains(id)
        return isCollapsed
    }

    fun isPdfOrHtml(): Boolean {
        return fileType == ReaderFileType.PDF || fileType == ReaderFileType.HTML
    }

    /** The creation toolbar is docked at the very top, in place of the top bar. */
    fun isToolbarPinned(): Boolean {
        return showCreationToolbar && toolbarPosition == ReaderToolbarPosition.Pinned
    }

    fun isScrubberVisible(): Boolean {
        return fileType == ReaderFileType.PDF && !readingModeEnabled && isTopBarVisible && !isScrubberSuppressedByScroll
    }

    /** Reading Mode has no scrubber, so it only shows which page the document is on. */
    fun isReadingModePageIndicatorVisible(): Boolean {
        return fileType == ReaderFileType.PDF && readingModeEnabled && isTopBarVisible && pageIndicator != null
    }


}

sealed class ReaderViewEffect : ViewEffect {
    object NavigateBack : ReaderViewEffect()
    object DisableForceScreenOn : ReaderViewEffect()
    object EnableForceScreenOn : ReaderViewEffect()
    object ScreenRefresh : ReaderViewEffect()
    data class ScrollSideBar(val scrollToIndex: Int) : ReaderViewEffect()
    object ShowPdfFilters : ReaderViewEffect()
    object ShowReaderAnnotationMore : ReaderViewEffect()
    object NavigateToTagPickerScreen : ReaderViewEffect()
    object ShowReaderColorPicker : ReaderViewEffect()
    data class ShowReaderSettings(val params: String) : ReaderViewEffect()
    data class ShowPdfAnnotationAndUpdateAnnotationsList(
        val scrollToIndex: Int,
        val showAnnotationPopup: Boolean
    ) : ReaderViewEffect()

    data class ExportPdf(val file: File) : ReaderViewEffect()
    object ShowPdfExportFailed : ReaderViewEffect()
    data class OpenWebpage(val url: String) : ReaderViewEffect()
    data class OnPageChanged(val currentPage: Int) : ReaderViewEffect()
}