package org.zotero.android.speech

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.zotero.android.architecture.Defaults
import org.zotero.android.architecture.coroutines.Dispatchers
import org.zotero.android.documentworker.DocumentWorkerController
import org.zotero.android.screens.reader.data.ReaderAnnotationTool
import org.zotero.android.speech.data.HighlightResult
import org.zotero.android.speech.data.HighlightVoiceInfo
import org.zotero.android.speech.data.ReadAloudPosition
import org.zotero.android.speech.data.ReadAloudResumePosition
import org.zotero.android.speech.data.RemoteVoice
import org.zotero.android.speech.data.SDTRect
import org.zotero.android.speech.data.TextRange
import org.zotero.android.speech.documentworker.ReaderSourcePosition
import org.zotero.android.speech.documentworker.SDTPack
import org.zotero.android.speech.documentworker.SDTPosition
import org.zotero.android.speech.documentworker.SDTPositionMapper
import org.zotero.android.speech.documentworker.SDTReadAloudSegments
import org.zotero.android.speech.documentworker.SDTSpeechSegment
import timber.log.Timber
import java.lang.ref.WeakReference

class SpeechManager<Index : Any>(
    delegate: SpeechManagerDelegate<Index>,
    voiceLanguage: String?,
    remoteVoiceTier: RemoteVoice.Tier?,
    private val voiceProcessorFactory: VoiceProcessorFactory,
    private val documentWorkerController: DocumentWorkerController,
    private val defaults: Defaults,
    private val dispatchers: Dispatchers,
) : VoiceProcessorDelegate, SpeechHighlightSessionManagerDelegate<Index> {
    data class SpeechParagraph<Index>(
        val text: String,
        val page: Index,
        val pageOffset: Int,
        val rects: List<SDTRect>,
        val charRects: List<SDTRect?>,
        val sdtSpans: List<SpeechDocumentParser.SDTSpan> = emptyList(),
    )

    private val delegateReference = WeakReference(delegate)
    private val delegate: SpeechManagerDelegate<Index>? get() = delegateReference.get()

    override val state = MutableStateFlow<SpeechState>(SpeechState.Stopped)
    override val remainingTime = MutableStateFlow<Double?>(null)

    private val mutableExtractionProgress = MutableStateFlow<Double?>(null)
    val extractionProgress: StateFlow<Double?> = mutableExtractionProgress

    private data class Position(
        val paragraphIndex: Int,
        val range: TextRange,
        val highlightRange: TextRange,
        val highlightGranularity: RemoteVoice.Granularity,
    )

    sealed class StartTarget<out Index> {
        data object CurrentPage : StartTarget<Nothing>()
        class PageTextOffset(val offsetForPageText: (String) -> Int) : StartTarget<Nothing>()
        data class Resume(val position: ReadAloudResumePosition) : StartTarget<Nothing>()

        data class ReaderSelection(val source: ReaderSourcePosition) : StartTarget<Nothing>()
    }

    private enum class NavigationDirection { forward, backward }

    private val navigationMultiTapIntervalMillis = 300L
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)

    private var paragraphs: List<SpeechParagraph<Index>> = emptyList()
    private var paragraphIndicesByPage: Map<Index, List<Int>> = emptyMap()
    private var documentLoaded = false
    private var documentLanguage: String? = null
    private var positionMapper: SDTPositionMapper? = null

    private val highlightSessionManager = SpeechHighlightSessionManager<Index>(scope)

    private var processor: VoiceProcessor
    private var position: Position? = null
        set(value) {
            field = value
            reportSpeakingPosition()
        }
    private var lastReportedSentence: Pair<Int, TextRange>? = null
    private var currentSpeakingPage: Index? = null
    private var pendingNavigation: Pair<NavigationDirection, Job>? = null
    var onSpeakingPositionChanged: ((ReadAloudResumePosition) -> Unit)? = null

    val isActive: Boolean get() = !state.value.isStopped
    val voice: SpeechVoice? get() = processor.speechVoice
    val language: String? get() = processor.preferredLanguage
    val speechRateModifier: Float get() = processor.speechRateModifier
    val detectedLanguage: String get() = processor.detectedLanguage ?: "en"

    override val speechRange: TextRange?
        get() {
            val position = position ?: return null
            if (position.paragraphIndex >= paragraphs.size) return null
            val paragraph = paragraphs[position.paragraphIndex]
            return TextRange(paragraph.pageOffset + position.range.location, position.range.length)
        }

    init {
        highlightSessionManager.delegate = this
        processor = if (remoteVoiceTier != null) {
            voiceProcessorFactory.makeRemoteProcessor(
                language = voiceLanguage,
                detectedLanguage = null,
                tier = remoteVoiceTier,
                speechRateModifier = 1f,
                delegate = this,
                scope = scope,
            )
        } else {
            voiceProcessorFactory.makeLocalProcessor(
                language = voiceLanguage,
                detectedLanguage = null,
                speechRateModifier = 1f,
                delegate = this,
                scope = scope,
            )
        }
        scope.launch {
            state.collect { state ->
                if (state.isStopped) {
                    position = null
                    lastReportedSentence = null
                    currentSpeakingPage = null
                    processor.detectedLanguage = null
                    pendingNavigation?.second?.cancel()
                    pendingNavigation = null
                }
            }
        }
    }

    private val highlightGranularity: RemoteVoice.Granularity
        get() = when (val voice = processor.speechVoice) {
            is SpeechVoice.Remote -> if (voice.voice.granularity == RemoteVoice.Granularity.paragraph) {
                RemoteVoice.Granularity.paragraph
            } else {
                RemoteVoice.Granularity.sentence
            }
            is SpeechVoice.Local, null -> RemoteVoice.Granularity.sentence
        }

    private fun findHighlightUnit(index: Int, text: String, granularity: RemoteVoice.Granularity): TextTokenizer.Match? {
        return when (granularity) {
            RemoteVoice.Granularity.paragraph -> TextTokenizer.findParagraphContaining(text, index)
            RemoteVoice.Granularity.sentence -> TextTokenizer.findSentenceContaining(text, index)
        }
    }

    val currentReadAloudHighlight: Pair<List<SDTRect>, Index>?
        get() {
            val position = position ?: return null
            if (position.paragraphIndex >= paragraphs.size) return null
            val paragraph = paragraphs[position.paragraphIndex]
            val range = position.highlightRange
            if (range.length <= 0) return null
            val rects = highlightRects(paragraph, range)
            if (rects.isEmpty()) return null
            return rects to paragraph.page
        }

    private fun highlightRects(paragraph: SpeechParagraph<Index>, highlightRange: TextRange): List<SDTRect> {
        val pageTextRange = TextRange(paragraph.pageOffset + highlightRange.location, highlightRange.length)
        return SpeechDocumentParser.pdfLineRects(pageTextRange, segments(paragraph.page))
    }

    private fun reportSpeakingPosition() {
        val onSpeakingPositionChanged = onSpeakingPositionChanged ?: return
        val position = position ?: return
        if (position.paragraphIndex >= paragraphs.size) return
        val paragraph = paragraphs[position.paragraphIndex]
        val sentence = findHighlightUnit(position.range.location, paragraph.text, RemoteVoice.Granularity.sentence) ?: return
        val last = lastReportedSentence
        if (last != null && last.first == position.paragraphIndex && last.second == sentence.range) return
        lastReportedSentence = position.paragraphIndex to sentence.range

        when (val highlight = highlightPosition(paragraph, sentence.range)) {
            is ReadAloudPosition.Pdf -> {
                if (highlight.rects.isEmpty()) return
                val pageIndex = delegate?.structuredDocumentTextPage(paragraph.page) ?: return
                onSpeakingPositionChanged(ReadAloudResumePosition.Pdf(pageIndex = pageIndex, rects = highlight.rects))
            }

            is ReadAloudPosition.HtmlEpub -> {
                val source = positionMapper?.sourcePosition(SDTPosition(highlight.sdtStart, highlight.sdtEnd)) ?: return
                onSpeakingPositionChanged(ReadAloudResumePosition.Reader(source))
            }
        }
    }

    private fun TextRange.contains(index: Int): Boolean = index >= location && index < end

    private fun segments(page: Index): List<SpeechDocumentParser.Segment> {
        return (paragraphIndicesByPage[page] ?: emptyList()).map {
            val paragraph = paragraphs[it]
            SpeechDocumentParser.Segment(
                text = paragraph.text,
                pageOffset = paragraph.pageOffset,
                charRects = paragraph.charRects,
                sdtSpans = paragraph.sdtSpans,
            )
        }
    }

    private fun highlightPosition(paragraph: SpeechParagraph<Index>, highlightRange: TextRange): ReadAloudPosition {
        val pageTextRange = TextRange(paragraph.pageOffset + highlightRange.location, highlightRange.length)
        val segments = segments(paragraph.page)
        SpeechDocumentParser.sdtPositionRange(pageTextRange, segments)?.let {
            return ReadAloudPosition.HtmlEpub(sdtStart = it.start, sdtEnd = it.end)
        }
        return ReadAloudPosition.Pdf(SpeechDocumentParser.pdfLineRects(pageTextRange, segments))
    }

    private fun highlightSessionPosition(): ReadAloudPosition? {
        val session = highlightSessionManager.session ?: return null
        SpeechDocumentParser.sdtPositionRange(session.range, session.segments)?.let {
            return ReadAloudPosition.HtmlEpub(sdtStart = it.start, sdtEnd = it.end)
        }
        return ReadAloudPosition.Pdf(SpeechDocumentParser.pdfLineRects(session.range, session.segments))
    }

    private fun pageText(page: Index): String {
        return (paragraphIndicesByPage[page] ?: emptyList())
            .joinToString(SpeechDocumentParser.segmentSeparator) { paragraphs[it].text }
    }

    private fun resolveParagraph(pageTextOffset: Int, page: Index): Pair<Int, Int>? {
        val indices = paragraphIndicesByPage[page] ?: emptyList()
        var chosen = indices.firstOrNull() ?: return null
        for (index in indices) {
            if (paragraphs[index].pageOffset <= pageTextOffset) {
                chosen = index
            } else {
                break
            }
        }
        val paragraph = paragraphs[chosen]
        return chosen to maxOf(0, minOf(pageTextOffset - paragraph.pageOffset, paragraph.text.length))
    }

    private fun firstReadablePage(atOrAfter: Index): Index? {
        if (paragraphIndicesByPage[atOrAfter]?.isNotEmpty() == true) return atOrAfter
        return nextReadablePage(atOrAfter)
    }

    private fun nextReadablePage(after: Index): Index? {
        val delegate = delegate ?: return null
        var current = after
        while (true) {
            val next = delegate.getNextPageIndex(current) ?: return null
            if (paragraphIndicesByPage[next]?.isNotEmpty() == true) return next
            current = next
        }
    }

    private fun previousReadablePage(before: Index): Index? {
        val delegate = delegate ?: return null
        var current = before
        while (true) {
            val previous = delegate.getPreviousPageIndex(current) ?: return null
            if (paragraphIndicesByPage[previous]?.isNotEmpty() == true) return previous
            current = previous
        }
    }

    fun start(target: StartTarget<Index>) {
        state.value = SpeechState.Initializing
        processor.verifyPlaybackAllowed { outOfCreditsReason ->
            if (state.value != SpeechState.Initializing) return@verifyPlaybackAllowed
            if (outOfCreditsReason != null) {
                Timber.i("SpeechManager: can't start playback, out of credits")
                state.value = SpeechState.OutOfCredits(outOfCreditsReason)
                return@verifyPlaybackAllowed
            }
            if (delegate == null) {
                Timber.e("SpeechManager: can't get delegate")
                state.value = SpeechState.Stopped
                return@verifyPlaybackAllowed
            }
            scope.launch {
                val success = loadDocumentIfNeeded()
                if (state.value != SpeechState.Initializing) return@launch
                if (!success) {
                    state.value = SpeechState.Stopped
                    return@launch
                }
                applySessionLanguageIfNeeded()
                startPlayback(target)
            }
        }
    }

    private fun startPlayback(target: StartTarget<Index>) {
        val delegate = delegate
        if (delegate == null) {
            state.value = SpeechState.Stopped
            return
        }

        val resumePosition = (target as? StartTarget.Resume)?.position as? ReadAloudResumePosition.Pdf
        val rect = resumePosition?.rects?.firstOrNull()
        if (resumePosition != null && rect != null) {
            val storedPage = delegate.pageIndex(resumePosition.pageIndex)
            val offset = storedPage?.let { closestSentenceStartOffset(rect.x, rect.y + rect.height / 2, it) }
            if (storedPage != null && offset != null) {
                if (storedPage != delegate.getCurrentPageIndex()) {
                    delegate.focusPage(storedPage)
                }
                beginPlayback(storedPage, offset)
                return
            }
        }

        val currentIndex = delegate.getCurrentPageIndex()
        val page = firstReadablePage(currentIndex)
        if (page == null) {
            Timber.w("SpeechManager: no readable content to play")
            state.value = SpeechState.Stopped
            return
        }

        val source = when (target) {
            is StartTarget.ReaderSelection -> target.source
            is StartTarget.Resume -> (target.position as? ReadAloudResumePosition.Reader)?.source
            else -> null
        }
        if (source != null) {
            val sdtPosition = positionMapper?.sdtPosition(source)
            val offset = sdtPosition?.let { SpeechDocumentParser.pageTextOffset(it.start, segments(page)) }
            if (offset != null) {
                beginPlayback(page, sentenceStartOffset(offset, segments(page)))
                return
            }
        }

        if (target is StartTarget.PageTextOffset && page == currentIndex) {
            beginPlayback(page, sentenceStartOffset(target.offsetForPageText(pageText(page)), segments(page)))
            return
        }
        beginPlaybackAtReaderPosition(page)
    }

    private fun beginPlaybackAtReaderPosition(page: Index) {
        val delegate = delegate
        if (delegate == null) {
            state.value = SpeechState.Stopped
            return
        }
        scope.launch {
            val blockIndex = try {
                delegate.readAloudVisibleStartBlockIndex()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "SpeechManager: can't get the visible block index")
                null
            }
            if (state.value != SpeechState.Initializing) return@launch
            beginPlayback(page, startOffset(blockIndex, page))
        }
    }

    private fun startOffset(blockIndex: Int?, page: Index): Int {
        if (blockIndex == null) return 0
        val index = (paragraphIndicesByPage[page] ?: emptyList()).firstOrNull {
            (paragraphs[it].sdtSpans.lastOrNull()?.end?.firstOrNull() ?: Int.MIN_VALUE) >= blockIndex
        } ?: return 0
        return paragraphs[index].pageOffset
    }

    private fun beginPlayback(page: Index, startOffset: Int) {
        val resolved = resolveParagraph(startOffset, page)
        if (resolved == null) {
            state.value = SpeechState.Stopped
            return
        }
        startSpeaking(resolved.first, resolved.second, reportPageChange = false)
    }

    private fun closestSentenceStartOffset(x: Double, y: Double, page: Index): Int? {
        val segments = segments(page)
        val offset = SpeechDocumentParser.closestPageTextOffset(x, y, segments) ?: return null
        return sentenceStartOffset(offset, segments)
    }

    private fun sentenceStartOffset(offset: Int, segments: List<SpeechDocumentParser.Segment>): Int {
        return SpeechDocumentParser.unitRange(offset, RemoteVoice.Granularity.sentence, segments)?.location ?: offset
    }

    private fun applySessionLanguageIfNeeded() {
        if (processor.preferredLanguage != null || processor.detectedLanguage != null) return
        val language = documentLanguage ?: "en"
        processor.detectedLanguage = language
        Timber.i("SpeechManager: using session language $language (from document metadata: ${documentLanguage != null})")
    }

    fun pause() {
        processor.pause()
    }

    fun resume() {
        if (processor.canResume) {
            processor.resume()
        } else {
            start(StartTarget.CurrentPage)
        }
    }

    fun stop() {
        processor.stop()
    }

    fun set(voice: SpeechVoice, preferredLanguage: String?) {
        when (voice) {
            is SpeechVoice.Local -> {
                val current = processor as? LocalVoiceProcessor
                if (current != null) {
                    current.set(voice.voice, preferredLanguage)
                    return
                }
                val newProcessor = makeLocalProcessor(preferredLanguage)
                newProcessor.set(voice.voice, preferredLanguage)
                replaceProcessor(newProcessor)
                remainingTime.value = null
            }

            is SpeechVoice.Remote -> {
                val current = processor as? RemoteVoiceProcessor
                if (current != null) {
                    current.set(voice.voice, preferredLanguage)
                    return
                }
                val newProcessor = voiceProcessorFactory.makeRemoteProcessor(
                    language = preferredLanguage,
                    detectedLanguage = processor.detectedLanguage,
                    tier = voice.voice.tier,
                    speechRateModifier = processor.speechRateModifier,
                    delegate = this,
                    scope = scope,
                )
                newProcessor.set(voice.voice, preferredLanguage)
                replaceProcessor(newProcessor)
            }
        }
    }

    fun set(rateModifier: Float) {
        processor.speechRateModifier = rateModifier
    }

    fun startHighlightSession(): HighlightResult<Index>? {
        val position = position ?: return null
        if (!(state.value.isSpeaking || state.value.isPaused) || position.paragraphIndex >= paragraphs.size) {
            return null
        }
        val paragraph = paragraphs[position.paragraphIndex]
        val voiceInfo = when (val voice = processor.speechVoice) {
            is SpeechVoice.Remote -> HighlightVoiceInfo.Remote(
                granularity = if (voice.voice.granularity == RemoteVoice.Granularity.paragraph) {
                    RemoteVoice.Granularity.paragraph
                } else {
                    RemoteVoice.Granularity.sentence
                },
                audioProgress = processor.segmentAudioProgress,
                elapsedTime = processor.segmentAudioElapsedTime,
            )

            is SpeechVoice.Local -> HighlightVoiceInfo.Local
            null -> return null
        }
        val result = highlightSessionManager.startSession(
            voiceInfo = voiceInfo,
            position = paragraph.pageOffset + position.range.location,
            segments = segments(paragraph.page),
            pageIndex = paragraph.page,
        ) ?: return null
        notifyAnnotationPreviewChanged(result)
        return result
    }

    fun moveHighlightForward(): HighlightResult<Index>? {
        val result = highlightSessionManager.moveForward() ?: return null
        notifyAnnotationPreviewChanged(result)
        return result
    }

    fun moveHighlightBackward(): HighlightResult<Index>? {
        val result = highlightSessionManager.moveBackward() ?: return null
        notifyAnnotationPreviewChanged(result)
        return result
    }

    fun extendHighlightForward(): HighlightResult<Index>? {
        val result = highlightSessionManager.extendForward() ?: return null
        notifyAnnotationPreviewChanged(result)
        return result
    }

    fun extendHighlightBackward(): HighlightResult<Index>? {
        val result = highlightSessionManager.extendBackward() ?: return null
        notifyAnnotationPreviewChanged(result)
        return result
    }

    val highlightAnnotationTool: ReaderAnnotationTool
        get() = highlightSessionManager.annotationTool

    val highlightAnnotationColor: String
        get() = highlightSessionManager.annotationColor

    var onHighlightSessionTimedOut: (() -> Unit)?
        get() = highlightSessionManager.onSessionTimedOut
        set(value) {
            highlightSessionManager.onSessionTimedOut = value
        }

    fun setHighlightAnnotationTool(tool: ReaderAnnotationTool) {
        highlightSessionManager.annotationTool = tool
        highlightSessionManager.startInactivityTimer()
    }

    fun setHighlightAnnotationColor(color: String) {
        highlightSessionManager.annotationColor = color
        highlightSessionManager.startInactivityTimer()
    }

    fun stopHighlightInactivityTimer() {
        highlightSessionManager.stopInactivityTimer()
    }

    fun startHighlightInactivityTimer() {
        highlightSessionManager.startInactivityTimer()
    }

    val currentHighlightSDTRange: SpeechDocumentParser.SDTPositionRange?
        get() {
            val session = highlightSessionManager.session ?: return null
            return SpeechDocumentParser.sdtPositionRange(session.range, session.segments)
        }

    fun endHighlightSession() {
        val position = highlightSessionPosition()
        val result = highlightSessionManager.endSession()
        if (result != null && position != null) {
            delegate?.createAnnotation(
                tool = highlightSessionManager.annotationTool,
                color = highlightSessionManager.annotationColor,
                position = position,
                pageIndex = result.pageIndex,
            )
        }
        delegate?.clearAnnotationPreview()
    }

    fun cancelHighlightSession() {
        highlightSessionManager.cancelSession()
        delegate?.clearAnnotationPreview()
    }

    private fun notifyAnnotationPreviewChanged(result: HighlightResult<Index>) {
        val position = highlightSessionPosition() ?: return
        delegate?.annotationPreviewChanged(
            position = position,
            pageIndex = result.pageIndex,
            tool = highlightSessionManager.annotationTool,
            color = highlightSessionManager.annotationColor,
        )
    }

    override fun highlightSessionSegments(pageIndex: Index): List<SpeechDocumentParser.Segment> {
        return segments(pageIndex)
    }

    override fun highlightSessionNextReadablePage(pageIndex: Index): Index? {
        return nextReadablePage(pageIndex)
    }

    override fun highlightSessionPreviousReadablePage(pageIndex: Index): Index? {
        return previousReadablePage(pageIndex)
    }

    fun downgradeVoiceTierAndContinue() {
        val currentVoice = voice ?: return
        if (currentVoice !is SpeechVoice.Remote) {
            return
        }
        if (currentVoice.voice.tier == RemoteVoice.Tier.standard) {
            downgradeToLocalVoice()
            return
        }
        val remoteProcessor = processor as? RemoteVoiceProcessor
        if (remoteProcessor == null) {
            downgradeToLocalVoice()
            return
        }
        scope.launch {
            val standardVoice = try {
                remoteProcessor.standardVoice(processor.language)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.e(e, "SpeechManager: can't load standard voice for downgrade")
                return@launch
            }
            if (processor !== remoteProcessor || voice != currentVoice || !state.value.isOutOfCredits) {
                return@launch
            }
            if (standardVoice == null) {
                downgradeToLocalVoice()
                return@launch
            }
            defaults.setRemoteVoiceTier(RemoteVoice.Tier.standard)
            remoteProcessor.set(standardVoice, remoteProcessor.preferredLanguage)
            resume()
        }
    }

    private fun downgradeToLocalVoice() {
        defaults.setRemoteVoiceTier(null)
        replaceProcessor(makeLocalProcessor(processor.preferredLanguage))
        remainingTime.value = null
        resume()
    }

    private fun makeLocalProcessor(language: String?): LocalVoiceProcessor {
        return voiceProcessorFactory.makeLocalProcessor(
            language = language,
            detectedLanguage = processor.detectedLanguage,
            speechRateModifier = processor.speechRateModifier,
            delegate = this,
            scope = scope,
        )
    }

    private fun replaceProcessor(newProcessor: VoiceProcessor) {
        val oldProcessor = processor
        processor = newProcessor
        releaseProcessor(oldProcessor)
    }

    private fun releaseProcessor(processor: VoiceProcessor) {
        when (processor) {
            is LocalVoiceProcessor -> processor.release()
            is RemoteVoiceProcessor -> processor.release()
        }
    }

    fun release() {
        pendingNavigation?.second?.cancel()
        pendingNavigation = null
        processor.stop()
        releaseProcessor(processor)
        scope.cancel()
    }

    override fun goToNextPageIfAvailable(): Boolean {
        val position = position ?: return false
        val nextIndex = position.paragraphIndex + 1
        if (nextIndex >= paragraphs.size) return false
        startSpeaking(nextIndex, 0, reportPageChange = true)
        return true
    }

    override fun speechRangeWillChange(range: TextRange) {
        val page = currentSpeakingPage ?: return
        val (index, _) = resolveParagraph(range.location, page) ?: return
        val paragraph = paragraphs[index]
        val intraLocation = (range.location - paragraph.pageOffset).coerceIn(0, paragraph.text.length)
        val intraLength = minOf(range.length, paragraph.text.length - intraLocation)
        val intraRange = TextRange(intraLocation, intraLength)
        val granularity = highlightGranularity

        val current = position
        if (current != null && current.paragraphIndex == index && current.highlightGranularity == granularity &&
            current.highlightRange.contains(intraLocation)
        ) {
            position = Position(index, intraRange, current.highlightRange, granularity)
            return
        }

        val unit = findHighlightUnit(intraLocation, paragraph.text, granularity)
        val newHighlightRange = unit?.range ?: intraRange
        position = Position(index, intraRange, newHighlightRange, granularity)

        if (unit != null) {
            delegate?.readAloudHighlightChanged(
                position = highlightPosition(paragraph, newHighlightRange),
                pageIndex = paragraph.page,
            )
        }
    }

    fun navigateForward() {
        coalesceNavigation(NavigationDirection.forward)
    }

    fun navigateBackward() {
        coalesceNavigation(NavigationDirection.backward)
    }

    private fun coalesceNavigation(direction: NavigationDirection) {
        pendingNavigation?.let { (pendingDirection, job) ->
            job.cancel()
            pendingNavigation = null
            if (pendingDirection == direction) {
                navigate(direction, RemoteVoice.Granularity.paragraph)
                return
            }
            navigate(pendingDirection, RemoteVoice.Granularity.sentence)
        }
        val job = scope.launch {
            delay(navigationMultiTapIntervalMillis)
            pendingNavigation = null
            navigate(direction, RemoteVoice.Granularity.sentence)
        }
        pendingNavigation = direction to job
    }

    private fun navigate(direction: NavigationDirection, unit: RemoteVoice.Granularity) {
        when (direction) {
            NavigationDirection.forward -> forward(unit)
            NavigationDirection.backward -> backward(unit)
        }
    }

    fun forward(unit: RemoteVoice.Granularity) {
        val position = position ?: return
        if (position.paragraphIndex >= paragraphs.size) return
        if (unit == RemoteVoice.Granularity.paragraph) {
            move(position.paragraphIndex + 1, 0)
            return
        }
        val paragraph = paragraphs[position.paragraphIndex]
        val currentEnd = position.range.end
        val next = TextTokenizer.nextSentenceStart(paragraph.text, currentEnd)
        if (next != null && next < paragraph.text.length) {
            move(position.paragraphIndex, next)
        } else {
            move(position.paragraphIndex + 1, 0)
        }
    }

    fun backward(unit: RemoteVoice.Granularity) {
        val position = position ?: return
        if (position.paragraphIndex >= paragraphs.size) return
        val paragraph = paragraphs[position.paragraphIndex]
        if (unit == RemoteVoice.Granularity.paragraph) {
            move(if (position.range.location > 0) position.paragraphIndex else position.paragraphIndex - 1, 0)
            return
        }
        val previous = TextTokenizer.previousSentenceStart(paragraph.text, position.range.location)
        if (previous != null) {
            move(position.paragraphIndex, previous)
        } else if (position.paragraphIndex > 0) {
            val previousParagraph = paragraphs[position.paragraphIndex - 1]
            val lastSentence = TextTokenizer.previousSentenceStart(previousParagraph.text, previousParagraph.text.length) ?: 0
            move(position.paragraphIndex - 1, lastSentence)
        } else if (position.range.location != 0) {
            move(position.paragraphIndex, 0)
        } else {
            stop()
        }
    }

    private fun move(paragraphIndex: Int, offset: Int) {
        if (paragraphIndex < 0 || paragraphIndex >= paragraphs.size) {
            stop()
            return
        }
        Timber.i("SpeechManager: move to paragraph $paragraphIndex, offset $offset")
        moveTo(paragraphIndex, offset)
        if (!state.value.isPaused) {
            startSpeaking(paragraphIndex, offset, reportPageChange = false)
        }
        delegate?.focusPage(paragraphs[paragraphIndex].page)
    }

    private fun startSpeaking(paragraphIndex: Int, offset: Int = 0, reportPageChange: Boolean) {
        if (paragraphIndex >= paragraphs.size) {
            stop()
            return
        }
        val paragraph = paragraphs[paragraphIndex]
        val previousPage = currentPage(position?.paragraphIndex)
        if (position?.paragraphIndex != paragraphIndex) {
            position = Position(
                paragraphIndex = paragraphIndex,
                range = TextRange(offset, 0),
                highlightRange = TextRange(0, 0),
                highlightGranularity = highlightGranularity,
            )
        }
        if (reportPageChange && previousPage != null && previousPage != paragraph.page) {
            delegate?.moved(paragraph.page, previousPage)
        }
        currentSpeakingPage = paragraph.page
        processor.speak(segments(paragraph.page), paragraph.pageOffset + offset)
    }

    private fun moveTo(paragraphIndex: Int, offset: Int) {
        if (paragraphIndex >= paragraphs.size) return
        val paragraph = paragraphs[paragraphIndex]
        val sentence = TextTokenizer.findSentence(paragraph.text, offset) ?: return

        val previousPage = currentPage(position?.paragraphIndex)
        val pageDidChange = previousPage != paragraph.page
        val granularity = highlightGranularity

        val currentPosition = position
        val isInCurrentHighlight = currentPosition != null &&
                currentPosition.paragraphIndex == paragraphIndex &&
                currentPosition.highlightRange.length > 0 &&
                currentPosition.highlightGranularity == granularity &&
                currentPosition.highlightRange.contains(offset)

        val newHighlightRange: TextRange
        val highlightText: String?
        if (isInCurrentHighlight && currentPosition != null) {
            newHighlightRange = currentPosition.highlightRange
            highlightText = null
        } else {
            val unit = findHighlightUnit(offset, paragraph.text, granularity)
            newHighlightRange = unit?.range ?: sentence.range
            highlightText = unit?.text ?: sentence.text
        }

        position = Position(paragraphIndex, sentence.range, newHighlightRange, granularity)
        processor.invalidateCurrentPlayback()

        if (highlightText != null) {
            delegate?.readAloudHighlightChanged(
                position = highlightPosition(paragraph, newHighlightRange),
                pageIndex = paragraph.page,
            )
        }

        if (pageDidChange && previousPage != null) {
            delegate?.moved(paragraph.page, previousPage)
        }
    }

    private fun currentPage(paragraphIndex: Int?): Index? {
        if (paragraphIndex == null || paragraphIndex >= paragraphs.size) return null
        return paragraphs[paragraphIndex].page
    }

    private suspend fun loadDocumentIfNeeded(): Boolean {
        if (documentLoaded) return true
        val delegate = delegate
        val file = delegate?.documentFile
        val contentType = delegate?.documentContentType
        if (delegate == null || file == null || contentType == null) {
            Timber.e("SpeechManager: can't get document file")
            return false
        }
        val startTime = System.currentTimeMillis()
        mutableExtractionProgress.value = null
        val pack = try {
            val generated = documentWorkerController.getOrGenerateSDTPack(file, contentType, delegate.documentPassword)
            delegate.readAloudLoaded(generated.bytes, generated.packVersion, generated.schemaMajorVersion)
            SDTPack(generated.bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.e(e, "SpeechManager: structured document text extraction failed")
            return false
        }
        if (delegate.readAloudUsesSDTSegments) {
            val built = withContext(dispatchers.default) {
                try {
                    val materialized = pack.materialize()
                    Triple(
                        SDTReadAloudSegments.segments(materialized),
                        SpeechDocumentParser.language(materialized),
                        SDTPositionMapper.create(materialized),
                    )
                } catch (e: Exception) {
                    Timber.e(e, "SpeechManager: could not build read aloud segments")
                    Triple(emptyList(), null, null)
                }
            }
            positionMapper = built.third
            store(built.first, built.second)
        } else {
            val parsed = withContext(dispatchers.default) {
                try {
                    SpeechDocumentParser.parse(pack.materialize())
                } catch (e: Exception) {
                    Timber.e(e, "SpeechManager: could not parse structured document text")
                    SpeechDocumentParser.ParsedDocument(paragraphs = emptyList(), language = null)
                }
            }
            store(parsed)
        }
        documentLoaded = true
        Timber.i("SpeechManager: extracted ${paragraphs.size} paragraph(s) in ${System.currentTimeMillis() - startTime}ms")
        return true
    }

    private fun store(parsed: SpeechDocumentParser.ParsedDocument) {
        val delegate = delegate ?: return
        val newParagraphs = mutableListOf<SpeechParagraph<Index>>()
        val indicesByPage = mutableMapOf<Index, MutableList<Int>>()
        for (paragraph in parsed.paragraphs) {
            val page = delegate.pageIndex(paragraph.page) ?: continue
            val index = newParagraphs.size
            newParagraphs.add(
                SpeechParagraph(
                    text = paragraph.text,
                    page = page,
                    pageOffset = paragraph.pageOffset,
                    rects = paragraph.rects,
                    charRects = paragraph.charRects,
                )
            )
            indicesByPage.getOrPut(page) { mutableListOf() }.add(index)
        }
        paragraphs = newParagraphs
        paragraphIndicesByPage = indicesByPage
        documentLanguage = parsed.language
    }

    private fun store(segments: List<SDTSpeechSegment>, language: String?) {
        val page = delegate?.pageIndex(0)
        if (page == null) {
            paragraphs = emptyList()
            paragraphIndicesByPage = emptyMap()
            documentLanguage = language
            return
        }

        val storedParagraphs = mutableListOf<SpeechParagraph<Index>>()
        var pageLength = 0
        val text = StringBuilder()
        var spans = mutableListOf<SpeechDocumentParser.SDTSpan>()

        fun flush() {
            if (text.isEmpty()) return
            val offset = if (pageLength == 0) 0 else pageLength + SpeechDocumentParser.segmentSeparator.length
            pageLength = offset + text.length
            storedParagraphs.add(
                SpeechParagraph(
                    text = text.toString(),
                    page = page,
                    pageOffset = offset,
                    rects = emptyList(),
                    charRects = emptyList(),
                    sdtSpans = spans,
                )
            )
            text.clear()
            spans = mutableListOf()
        }

        for (segment in segments) {
            if (segment.text.isEmpty()) continue
            if (segment.isParagraphStart) flush()
            if (text.isNotEmpty()) text.append(' ')
            val start = text.length
            text.append(segment.text)
            spans.add(
                SpeechDocumentParser.SDTSpan(
                    range = TextRange(start, text.length - start),
                    start = segment.start,
                    end = segment.end,
                )
            )
        }
        flush()

        paragraphs = storedParagraphs
        paragraphIndicesByPage = mapOf(page to storedParagraphs.indices.toList())
        documentLanguage = language
    }
}