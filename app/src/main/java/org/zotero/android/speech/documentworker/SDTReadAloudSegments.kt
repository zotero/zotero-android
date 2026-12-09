package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.zotero.android.speech.TextTokenizer
import java.text.BreakIterator
import java.util.Locale

data class SDTPosition(val start: List<Int>, val end: List<Int>)

data class SDTSpeechSegment(val text: String, val start: List<Int>, val end: List<Int>, val isParagraphStart: Boolean)

object SDTReadAloudSegments {

    private data class Mapping(
        val ref: SDTContent.Ref,
        var start: Int,
        var end: Int,
        var absStart: Int,
        var absEnd: Int,
        val hasRefs: Boolean,
        val isSuperscript: Boolean
    )

    private data class ChainText(val text: String, val mappings: List<Mapping>)

    private data class TextSpan(var start: Int, var end: Int)

    private const val linkGroupCoverageThreshold = 0.25

    private val groupDelimiters = listOf('[' to ']', '(' to ')')

    fun segments(structure: JsonObject): List<SDTSpeechSegment> {
        val segments = mutableListOf<SDTSpeechSegment>()
        val breakIterator = BreakIterator.getSentenceInstance(Locale.getDefault())
        for (chain in chainTexts(structure)) {
            appendSegments(chain, breakIterator, segments)
        }
        return segments
    }

    private fun chainTexts(structure: JsonObject): List<ChainText> {
        val content = structure.get("content") as? JsonArray ?: JsonArray()
        val chains = mutableListOf<ChainText>()
        val emitted = mutableSetOf<SDTContent.Ref>()
        val include: (SDTContent.Ref) -> Boolean = { ref ->
            val index = ref.firstOrNull()
            if (index == null || index >= content.size()) {
                true
            } else {
                (content[index] as? JsonObject)?.get("flowClass")?.asString != "excluded"
            }
        }

        SDTContent.walkContentRangeLeafBlocks(content, listOf(0) to listOf(content.size())) { leaf ->
            if (include(leaf.ref) && !emitted.contains(leaf.ref)) {
                val chain = SDTContent.partChain(structure, leaf.ref, include = { ref, _ -> include(ref) })
                if (chain.none { emitted.contains(it.ref) }) {
                    for (part in chain) {
                        emitted.add(part.ref)
                    }
                    val text = chainText(chain)
                    if (SDTContent.containsNonWhitespace(text.text)) {
                        chains.add(text)
                    }
                }
            }
        }
        return chains
    }

    private fun chainText(chain: List<SDTContent.Part>): ChainText {
        val text = StringBuilder()
        val mappings = mutableListOf<Mapping>()

        for ((index, part) in chain.withIndex()) {
            if (index > 0) {
                val previousBlock = chain[index - 1].block
                if (SDTContent.shouldDropHardHyphenAtPartBoundary(previousBlock, part.block) && text.lastOrNull() == SDTContent.hyphen) {
                    text.setLength(text.length - 1)
                    val last = mappings.removeLastOrNull()
                    if (last != null) {
                        last.absEnd -= 1
                        last.end -= 1
                        if (last.absEnd > last.absStart) {
                            mappings.add(last)
                        }
                    }
                }
                text.append(SDTContent.partBoundarySeparator(previousBlock, part.block))
            }

            val nodes = part.block.get("content") as? JsonArray ?: continue
            for ((nodeIndex, node) in nodes.withIndex()) {
                val nodeObject = node as? JsonObject ?: continue
                val nodeText = SDTContent.text(nodeObject) ?: continue
                if (nodeText.isEmpty()) continue
                if (SDTContent.containsNonWhitespace(nodeText)) {
                    mappings.add(
                        Mapping(
                            ref = part.ref + nodeIndex,
                            start = 0,
                            end = nodeText.length,
                            absStart = text.length,
                            absEnd = text.length + nodeText.length,
                            hasRefs = ((nodeObject.get("refs") as? JsonArray)?.size() ?: 0) > 0,
                            isSuperscript = SDTContent.isTruthy((nodeObject.get("style") as? JsonObject)?.get("sup"))
                        )
                    )
                }
                text.append(nodeText)
            }
        }

        val finalText = text.toString()
        return compact(finalText, mappings, elidedRanges(finalText, mappings))
    }

    private fun elidedRanges(text: String, mappings: List<Mapping>): List<TextSpan> {
        val ranges = mutableListOf<TextSpan>()
        for ((open, close) in groupDelimiters) {
            val stack = mutableListOf<Int>()
            for (index in text.indices) {
                when (text[index]) {
                    open -> stack.add(index)
                    close -> {
                        val start = stack.removeLastOrNull()
                        if (start != null && isLinkGroup(text, mappings, start, index + 1)) {
                            ranges.add(TextSpan(start, index + 1))
                        }
                    }
                }
            }
        }
        for (mapping in mappings) {
            if (mapping.hasRefs && mapping.isSuperscript) {
                ranges.add(TextSpan(mapping.absStart, mapping.absEnd))
            }
        }
        return merged(ranges)
    }

    private fun isLinkGroup(text: String, mappings: List<Mapping>, start: Int, end: Int): Boolean {
        var linkedChars = 0
        for (mapping in mappings) {
            if (!mapping.hasRefs) continue
            val from = maxOf(start, mapping.absStart)
            val to = minOf(end, mapping.absEnd)
            if (from >= to) continue
            linkedChars += text.substring(from, to).count { !SDTContent.isWhitespace(it) }
        }
        if (linkedChars == 0 || start + 1 >= end - 1) return false
        val contentChars = text.substring(start + 1, end - 1).count { !SDTContent.isWhitespace(it) }
        return contentChars > 0 && linkedChars.toDouble() / contentChars.toDouble() >= linkGroupCoverageThreshold
    }

    private fun merged(ranges: List<TextSpan>): List<TextSpan> {
        val sorted = ranges.filter { it.end > it.start }.sortedWith(compareBy({ it.start }, { it.end }))
        val result = mutableListOf<TextSpan>()
        for (range in sorted) {
            val last = result.lastOrNull()
            if (last != null && range.start <= last.end) {
                last.end = maxOf(last.end, range.end)
            } else {
                result.add(range)
            }
        }
        return result
    }

    private fun compact(text: String, mappings: List<Mapping>, ranges: List<TextSpan>): ChainText {
        if (ranges.isEmpty()) return ChainText(text, mappings)

        data class KeptSlice(val start: Int, val end: Int, val compactedStart: Int)

        val kept = mutableListOf<KeptSlice>()
        var cursor = 0
        var compactedLength = 0
        for (range in ranges + listOf(TextSpan(text.length, text.length))) {
            if (range.start > cursor) {
                kept.add(KeptSlice(cursor, range.start, compactedLength))
                compactedLength += range.start - cursor
            }
            cursor = maxOf(cursor, range.end)
        }

        val compactedMappings = mutableListOf<Mapping>()
        for (mapping in mappings) {
            for (slice in kept) {
                val start = maxOf(mapping.absStart, slice.start)
                val end = minOf(mapping.absEnd, slice.end)
                if (end <= start || !SDTContent.containsNonWhitespace(text.substring(start, end))) continue
                compactedMappings.add(
                    mapping.copy(
                        start = mapping.start + start - mapping.absStart,
                        end = mapping.start + end - mapping.absStart,
                        absStart = slice.compactedStart + start - slice.start,
                        absEnd = slice.compactedStart + end - slice.start
                    )
                )
            }
        }

        val compactedText = kept.joinToString("") { text.substring(it.start, it.end) }
        return ChainText(compactedText, compactedMappings)
    }

    private fun appendSegments(chain: ChainText, breakIterator: BreakIterator, segments: MutableList<SDTSpeechSegment>) {
        val firstIndex = segments.size
        val sentenceRanges = TextTokenizer.sentenceRanges(chain.text, breakIterator)
        for (range in sentenceRanges) {
            appendSegment(chain, range.location, range.end, segments, firstIndex)
        }
        if (sentenceRanges.isEmpty()) {
            appendSegment(chain, 0, chain.text.length, segments, firstIndex)
        }
    }

    private fun appendSegment(chain: ChainText, rawStart: Int, rawEnd: Int, segments: MutableList<SDTSpeechSegment>, firstIndex: Int) {
        val text = normalized(chain.text.substring(rawStart, rawEnd))
        if (text.isEmpty()) return
        val sdtPosition = position(chain, rawStart, rawEnd) ?: return
        segments.add(SDTSpeechSegment(text, sdtPosition.start, sdtPosition.end, segments.size == firstIndex))
    }

    private fun position(chain: ChainText, rawStart: Int, rawEnd: Int): SDTPosition? {
        val start = point(chain, rawStart, isEnd = false) ?: return null
        val end = point(chain, rawEnd, isEnd = true) ?: return null
        return SDTPosition(start, end)
    }

    private fun point(chain: ChainText, offset: Int, isEnd: Boolean): List<Int>? {
        val mappings = chain.mappings
        val first = mappings.firstOrNull() ?: return null
        val last = mappings.lastOrNull() ?: return null
        if (isEnd) {
            val mapping = mappings.lastOrNull { it.absStart < offset }
            if (mapping != null) {
                return mapping.ref + (mapping.start + minOf(offset, mapping.absEnd) - mapping.absStart)
            }
            return first.ref + first.start
        }
        val mapping = mappings.firstOrNull { it.absEnd > offset }
        if (mapping != null) {
            return mapping.ref + (mapping.start + maxOf(offset, mapping.absStart) - mapping.absStart)
        }
        return last.ref + last.end
    }

    private fun normalized(text: String): String {
        val result = StringBuilder()
        var pendingSpace = false
        for (unit in text) {
            if (SDTContent.isWhitespace(unit)) {
                pendingSpace = result.isNotEmpty()
                continue
            }
            if (pendingSpace) {
                result.append(SDTContent.space)
                pendingSpace = false
            }
            result.append(unit)
        }
        return result.toString()
    }
}