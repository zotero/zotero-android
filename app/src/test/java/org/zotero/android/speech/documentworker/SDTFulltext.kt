package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

object SDTFulltext {

    private data class Entry(
        var index: Int,
        val ref: SDTContent.Ref,
        val block: JsonObject,
        val text: String,
        val startPoint: SDTContent.Point,
        val endPoint: SDTContent.Point
    )

    private sealed class PlainTextSegment {
        data class Text(val ref: SDTContent.Ref, val text: String) : PlainTextSegment()
        data class Separator(val text: String) : PlainTextSegment()

        val isText: Boolean get() = this is Text
    }

    fun fulltext(structure: JsonObject, pageIndexes: List<Int>): String {
        val content = structure.get("content") as? JsonArray ?: JsonArray()
        val pages = (structure.get("catalog") as? JsonObject)?.get("pages") as? JsonArray ?: JsonArray()
        val entries = mutableListOf<Entry>()
        val entryIndexesByRef = mutableMapOf<SDTContent.Ref, MutableList<Int>>()
        val blockTexts = mutableListOf<String>()
        var previous: Entry? = null

        for (pageIndex in pageIndexes) {
            if (pageIndex < 0 || pageIndex >= pages.size()) continue
            val page = pages[pageIndex] as? JsonObject ?: continue
            for (entry in rangeBlockTexts(content, page.get("contentRange"))) {
                if (entry.text.isEmpty()) continue
                entry.index = entries.size
                entries.add(entry)
                entryIndexesByRef.getOrPut(entry.ref) { mutableListOf() }.add(entry.index)
            }
        }

        val emittedIndexes = mutableSetOf<Int>()
        for (entry in entries) {
            if (emittedIndexes.contains(entry.index)) continue
            val chain = selectedPartChain(entry, entries, entryIndexesByRef, emittedIndexes)
            for ((index, part) in chain.withIndex()) {
                if (index == 0) {
                    previous?.let { blockTexts.add(entrySeparator(it, part)) }
                } else if (SDTContent.sameRef(chain[index - 1].ref, part.ref)) {
                    blockTexts.add(entrySeparator(chain[index - 1], part))
                } else {
                    if (SDTContent.shouldDropHardHyphenAtPartBoundary(chain[index - 1].block, part.block) &&
                        blockTexts.lastOrNull()?.lastOrNull() == SDTContent.hyphen
                    ) {
                        val last = blockTexts.removeAt(blockTexts.size - 1)
                        blockTexts.add(last.dropLast(1))
                    }
                    blockTexts.add(SDTContent.partBoundarySeparator(chain[index - 1].block, part.block))
                }
                blockTexts.add(part.text)
                emittedIndexes.add(part.index)
                previous = part
            }
        }

        return trimmed(removingTrailingSpacesAndTabsOfLines(blockTexts.joinToString("")))
    }

    private fun selectedPartChain(
        entry: Entry,
        entries: List<Entry>,
        entryIndexesByRef: Map<SDTContent.Ref, List<Int>>,
        emittedIndexes: Set<Int>
    ): List<Entry> {
        val chain = mutableListOf<Entry>()
        val seenRefs = mutableSetOf<SDTContent.Ref>()
        var current: Entry? = entry
        while (current != null && !emittedIndexes.contains(current.index)) {
            val c = current
            if (!seenRefs.add(c.ref)) break
            for (index in entryIndexesByRef[c.ref].orEmpty()) {
                if (!emittedIndexes.contains(index)) {
                    chain.add(entries[index])
                }
            }
            val nextPart = link(c.block.get("nextPart")) ?: break
            current = entryIndexesByRef[nextPart]?.firstOrNull()?.let { entries[it] }
        }
        return chain
    }

    private fun entrySeparator(previous: Entry, current: Entry): String {
        if (sameBlockSlicesTouch(previous, current)) return ""
        if (arePartNeighbors(previous, current)) {
            return SDTContent.partBoundarySeparator(previous.block, current.block)
        }
        if (previous.ref == current.ref || previous.ref.firstOrNull() != current.ref.firstOrNull()) {
            return "\n\n"
        }
        return "\n"
    }

    private fun sameBlockSlicesTouch(previous: Entry, current: Entry): Boolean {
        return SDTContent.sameRef(previous.ref, current.ref) &&
            (samePoint(previous.endPoint, current.startPoint) || samePoint(current.endPoint, previous.startPoint))
    }

    private fun arePartNeighbors(previous: Entry, current: Entry): Boolean {
        return SDTContent.sameRef(link(previous.block.get("nextPart")), current.ref) ||
            SDTContent.sameRef(link(current.block.get("previousPart")), previous.ref) ||
            SDTContent.sameRef(link(previous.block.get("previousPart")), current.ref) ||
            SDTContent.sameRef(link(current.block.get("nextPart")), previous.ref)
    }

    private fun samePoint(lhs: SDTContent.Point, rhs: SDTContent.Point): Boolean {
        return SDTContent.sameRef(lhs.ref, rhs.ref) && lhs.offset == rhs.offset
    }

    private fun link(value: JsonElement?): SDTContent.Ref? {
        val values = value as? JsonArray ?: return null
        val ref = values.mapNotNull { SDTContent.integer(it) }
        return if (ref.size == values.size()) ref else null
    }

    private fun rangeBlockTexts(content: JsonArray, rangeValue: JsonElement?): List<Entry> {
        val entries = mutableListOf<Entry>()
        SDTContent.walkContentRangeLeafBlocks(content, rangeValue) { leaf ->
            if (leaf.block.get("flowClass")?.asString != "excluded") {
                val text = blockRangeText(leaf.block, leaf.ref, leaf.startPoint, leaf.endPoint)
                if (text.isNotEmpty()) {
                    entries.add(Entry(0, leaf.ref, leaf.block, text, leaf.startPoint, leaf.endPoint))
                }
            }
        }
        return entries
    }

    private fun blockRangeText(block: JsonObject, blockRef: SDTContent.Ref, startPoint: SDTContent.Point, endPoint: SDTContent.Point): String {
        val segments = plainTextSegments(block, blockRef)
        if (segments.none { it.isText }) return ""

        val blockStartPoint = point(startPoint, blockRef)
        val blockEndPoint = point(endPoint, blockRef)
        val startIndex = blockStartPoint?.let { startSegmentIndex(segments, it) } ?: segments.indexOfFirst { it.isText }
        val endIndex = blockEndPoint?.let { endSegmentIndex(segments, it) } ?: segments.indexOfLast { it.isText }
        if (startIndex == -1 || endIndex == -1 || startIndex > endIndex) return ""

        val parts = mutableListOf<String>()
        var pendingSeparator = ""
        for (index in startIndex..endIndex) {
            when (val segment = segments[index]) {
                is PlainTextSegment.Separator -> pendingSeparator += segment.text
                is PlainTextSegment.Text -> {
                    val rangeText = segmentRangeText(
                        segment.ref,
                        segment.text,
                        startPoint = if (index == startIndex) blockStartPoint else null,
                        endPoint = if (index == endIndex) blockEndPoint else null
                    )
                    if (rangeText.isEmpty()) continue
                    if (parts.isNotEmpty() && pendingSeparator.isNotEmpty()) {
                        parts.add(pendingSeparator)
                    }
                    pendingSeparator = ""
                    parts.add(rangeText)
                }
            }
        }
        return parts.joinToString("")
    }

    private fun point(point: SDTContent.Point, blockRef: SDTContent.Ref): SDTContent.Point? {
        val ref = point.ref ?: return null
        if (blockRef.size > ref.size || ref.subList(0, blockRef.size) != blockRef) return null
        return point
    }

    private fun plainTextSegments(node: JsonObject, ref: SDTContent.Ref): List<PlainTextSegment> {
        SDTContent.text(node)?.let { return listOf(PlainTextSegment.Text(ref, it)) }
        val content = node.get("content") as? JsonArray ?: return emptyList()

        val hasChildBlock = content.any { (it as? JsonObject)?.let { child -> !SDTContent.isTextNode(child) } ?: false }
        if (!hasChildBlock) {
            return content.withIndex().mapNotNull { (index, child) ->
                SDTContent.text(child as? JsonObject)?.let { PlainTextSegment.Text(ref + index, it) }
            }
        }

        val segments = mutableListOf<PlainTextSegment>()
        for ((index, child) in content.withIndex()) {
            val childObject = child as? JsonObject ?: continue
            if (SDTContent.isTextNode(childObject)) continue
            val childSegments = plainTextSegments(childObject, ref + index)
            if (childSegments.isEmpty()) continue
            if (segments.isNotEmpty()) {
                segments.add(PlainTextSegment.Separator("\n"))
            }
            segments.addAll(childSegments)
        }
        return segments
    }

    private fun segmentRangeText(ref: SDTContent.Ref, text: String, startPoint: SDTContent.Point?, endPoint: SDTContent.Point?): String {
        val length = text.length
        if (length == 0) return ""
        var startOffset = (if (SDTContent.sameRef(startPoint?.ref, ref)) startPoint?.offset else null) ?: 0
        var endOffset = (if (SDTContent.sameRef(endPoint?.ref, ref)) endPoint?.offset else null) ?: length
        startOffset = startOffset.coerceIn(0, length)
        endOffset = endOffset.coerceIn(0, length)
        if (endOffset <= startOffset) return ""
        return text.substring(startOffset, endOffset)
    }

    private fun startSegmentIndex(segments: List<PlainTextSegment>, point: SDTContent.Point): Int {
        if (point.offset != null) {
            return exactTextSegmentIndex(segments, point.ref)
        }
        val pointRef = point.ref ?: return -1
        return segments.indexOfFirst { segment ->
            segment is PlainTextSegment.Text && SDTContent.compareRefs(segment.ref, pointRef) >= 0
        }
    }

    private fun endSegmentIndex(segments: List<PlainTextSegment>, point: SDTContent.Point): Int {
        if (point.offset != null) {
            return exactTextSegmentIndex(segments, point.ref)
        }
        val pointRef = point.ref ?: return -1
        for ((index, segment) in segments.withIndex()) {
            if (segment !is PlainTextSegment.Text || SDTContent.compareRefs(segment.ref, pointRef) < 0) continue
            return segments.subList(0, index).indexOfLast { it.isText }
        }
        return segments.indexOfLast { it.isText }
    }

    private fun exactTextSegmentIndex(segments: List<PlainTextSegment>, ref: SDTContent.Ref?): Int {
        return segments.indexOfFirst { segment -> segment is PlainTextSegment.Text && SDTContent.sameRef(segment.ref, ref) }
    }

    private fun removingTrailingSpacesAndTabsOfLines(text: String): String {
        val result = StringBuilder()
        val pending = StringBuilder()
        for (unit in text) {
            when (unit.code) {
                0x20, 0x09 -> pending.append(unit)
                0x0A, 0x0D, 0x2028, 0x2029 -> {
                    pending.setLength(0)
                    result.append(unit)
                }
                else -> {
                    result.append(pending)
                    pending.setLength(0)
                    result.append(unit)
                }
            }
        }
        return result.toString()
    }

    private fun trimmed(text: String): String {
        val start = text.indexOfFirst { !SDTContent.isWhitespace(it) }
        if (start == -1) return ""
        val end = text.indexOfLast { !SDTContent.isWhitespace(it) }
        return text.substring(start, end + 1)
    }
}