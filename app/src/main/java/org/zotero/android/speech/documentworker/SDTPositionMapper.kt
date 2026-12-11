package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonObject

typealias ReaderSourcePosition = JsonObject

class SDTPositionMapper private constructor(private val mapper: Mapper) {

    private sealed class Mapper {
        data class Epub(val mapper: EPUBPositionMapper) : Mapper()
        data class Snapshot(val mapper: SnapshotPositionMapper) : Mapper()
    }

    fun sourcePosition(position: SDTPosition): ReaderSourcePosition? {
        return when (mapper) {
            is Mapper.Epub -> mapper.mapper.sourcePosition(position)
            is Mapper.Snapshot -> mapper.mapper.sourcePosition(position)
        }
    }

    fun sdtPosition(source: ReaderSourcePosition): SDTPosition? {
        val start = SDTContent.contentBoundary(source.get("start"))
        val end = SDTContent.contentBoundary(source.get("end"))
        if (start != null && end != null) {
            return SDTPosition(start, end)
        }
        return when (mapper) {
            is Mapper.Epub -> mapper.mapper.sdtPosition(source)
            is Mapper.Snapshot -> mapper.mapper.sdtPosition(source)
        }
    }

    companion object {
        fun create(structure: JsonObject): SDTPositionMapper? {
            val processor = (structure.get("metadata") as? JsonObject)?.get("processor") as? JsonObject
            val mapper = when (processor?.get("type")?.asString) {
                "epub" -> Mapper.Epub(EPUBPositionMapper(structure))
                "snapshot" -> Mapper.Snapshot(SnapshotPositionMapper(structure))
                else -> return null
            }
            return SDTPositionMapper(mapper)
        }
    }
}

data class SDTTextNodeSpan(val block: JsonObject, val node: JsonObject, val ref: SDTContent.Ref, val start: Int, val end: Int) {

    companion object {
        fun spans(content: JsonArray, position: SDTPosition): List<SDTTextNodeSpan> {
            val spans = mutableListOf<SDTTextNodeSpan>()
            SDTContent.walkContentRangeLeafBlocks(content, position.start to position.end) { leaf ->
                val nodes = leaf.block.get("content") as? JsonArray
                if (nodes != null) {
                    for ((index, value) in nodes.withIndex()) {
                        val node = value as? JsonObject ?: continue
                        val text = SDTContent.text(node) ?: continue
                        val nodeRef = leaf.ref + index
                        var start = 0
                        var end = text.length
                        var skip = false

                        val startRef = leaf.startPoint.ref
                        if (startRef != null) {
                            val comparison = SDTContent.compareRefs(nodeRef, startRef)
                            if (comparison < 0) {
                                skip = true
                            } else if (comparison == 0) {
                                leaf.startPoint.offset?.let { start = it }
                            }
                        }
                        val endRef = leaf.endPoint.ref
                        if (!skip && endRef != null) {
                            val comparison = SDTContent.compareRefs(nodeRef, endRef)
                            if (comparison > 0) {
                                skip = true
                            } else if (comparison == 0) {
                                val offset = leaf.endPoint.offset
                                if (offset == null) {
                                    skip = true
                                } else {
                                    end = offset
                                }
                            }
                        }
                        if (!skip && end > start) {
                            spans.add(SDTTextNodeSpan(leaf.block, node, nodeRef, start, end))
                        }
                    }
                }
            }
            return spans
        }
    }
}

object SDTDeltaMap {

    private fun pairs(deltaMap: String): List<Pair<Int, Int>> {
        val parts = deltaMap.split(" ")
        val result = mutableListOf<Pair<Int, Int>>()
        var index = 0
        while (index < parts.size - 1) {
            result.add((jsParseInt(parts[index]) ?: 0) to (jsParseInt(parts[index + 1]) ?: 0))
            index += 2
        }
        return result
    }

    fun delta(deltaMap: String?, nfcPosition: Int): Int {
        if (deltaMap.isNullOrEmpty()) return 0
        var delta = 0
        for ((position, deltaValue) in pairs(deltaMap)) {
            if (position > nfcPosition) break
            delta = deltaValue
        }
        return delta
    }

    fun nfcToOriginal(deltaMap: String?, nfcPosition: Int): Int {
        return nfcPosition - delta(deltaMap, nfcPosition)
    }

    fun nfcToOriginalLocal(deltaMap: String?, entryStartNFC: Int, localNFCPosition: Int): Int {
        if (deltaMap.isNullOrEmpty()) return localNFCPosition
        val entryDelta = delta(deltaMap, entryStartNFC)
        val positionDelta = delta(deltaMap, entryStartNFC + localNFCPosition)
        return localNFCPosition - (positionDelta - entryDelta)
    }

    fun localOriginalToNFC(deltaMap: String?, entryStartNFC: Int, localOriginal: Int, maxNFC: Int): Int {
        if (deltaMap.isNullOrEmpty()) return localOriginal.coerceIn(0, maxNFC)
        var low = 0
        var high = maxNFC
        while (low < high) {
            val middle = (low + high) / 2
            if (nfcToOriginalLocal(deltaMap, entryStartNFC, middle) < localOriginal) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        return low
    }
}

private object EPUBSelectorMap {

    data class Entry(val length: Int, val path: String)

    private const val conformsTo = "http://www.idpf.org/epub/linking/cfi/epub-cfi.html"

    fun expand(blockSelectorMap: String, selectorMap: String): String {
        if (selectorMap.isEmpty()) return blockSelectorMap
        val entries = entries(selectorMap)
        if (entries != null) {
            return entries.joinToString("\n") { "${it.length} $blockSelectorMap${it.path}" }
        }
        return blockSelectorMap + selectorMap
    }

    fun entries(selectorMap: String): List<Entry>? {
        if (selectorMap.startsWith("/")) return null
        return selectorMap.split("\n").map { line ->
            val space = line.indexOf(' ')
            if (space == -1) {
                Entry(0, line)
            } else {
                Entry(jsParseInt(line.substring(0, space)) ?: 0, line.substring(space + 1))
            }
        }
    }

    fun resolve(selectorMap: String, start: Int, end: Int, deltaMap: String?): ReaderSourcePosition {
        val entries = entries(selectorMap)
        if (entries != null) {
            return resolveMultiEntry(entries, start, end, deltaMap)
        }
        val originalStart = SDTDeltaMap.nfcToOriginal(deltaMap, start)
        val originalEnd = SDTDeltaMap.nfcToOriginal(deltaMap, end)
        if (originalEnd == originalStart + 1) {
            return selector("epubcfi($selectorMap:$originalStart)")
        }
        return selector("epubcfi($selectorMap,:$originalStart,:$originalEnd)")
    }

    private fun resolveMultiEntry(entries: List<Entry>, start: Int, end: Int, deltaMap: String?): ReaderSourcePosition {
        val startEntry = entryWithCumulative(entries, start)
        val endEntry = entryWithCumulative(entries, end - 1)
        val originalStartLocal = SDTDeltaMap.nfcToOriginalLocal(deltaMap, startEntry.cumulative, startEntry.local)
        val originalEndLocal = SDTDeltaMap.nfcToOriginalLocal(deltaMap, endEntry.cumulative, endEntry.local) + 1

        if (startEntry.path == endEntry.path) {
            if (originalEndLocal == originalStartLocal + 1) {
                return selector("epubcfi(${startEntry.path}:$originalStartLocal)")
            }
            return selector("epubcfi(${startEntry.path},:$originalStartLocal,:$originalEndLocal)")
        }
        return resolveRange(startEntry.path, originalStartLocal, endEntry.path, originalEndLocal)
    }

    private data class EntryCumulative(val path: String, val local: Int, val cumulative: Int)

    private fun entryWithCumulative(entries: List<Entry>, offset: Int): EntryCumulative {
        var cumulative = 0
        for (entry in entries) {
            if (offset < cumulative + entry.length) {
                return EntryCumulative(entry.path, offset - cumulative, cumulative)
            }
            cumulative += entry.length
        }
        val last = entries.lastOrNull() ?: return EntryCumulative("", 0, 0)
        return EntryCumulative(last.path, last.length, cumulative - last.length)
    }

    private fun commonPath(lhs: String, rhs: String): Triple<String, String, String> {
        if (lhs == rhs) return Triple(lhs, "", "")
        val lhsSteps = steps(lhs)
        val rhsSteps = steps(rhs)
        var commonCount = 0
        for (index in 0 until minOf(lhsSteps.size, rhsSteps.size)) {
            if (lhsSteps[index] != rhsSteps[index]) break
            commonCount = index + 1
        }
        return Triple(
            lhsSteps.subList(0, commonCount).joinToString(""),
            lhsSteps.subList(commonCount, lhsSteps.size).joinToString(""),
            rhsSteps.subList(commonCount, rhsSteps.size).joinToString("")
        )
    }

    private fun steps(path: String): List<String> {
        val steps = mutableListOf<String>()
        for (character in path) {
            if (character == '/') {
                steps.add("/")
            } else if (steps.isNotEmpty()) {
                steps[steps.size - 1] = steps[steps.size - 1] + character
            }
        }
        return steps
    }

    fun resolveRange(
        startSelectorMap: String,
        startOffset: Int,
        endSelectorMap: String,
        endOffset: Int,
        startDeltaMap: String? = null,
        endDeltaMap: String? = null
    ): ReaderSourcePosition {
        if (startSelectorMap == endSelectorMap) {
            return resolve(startSelectorMap, startOffset, endOffset, startDeltaMap)
        }
        val start = resolveOnePoint(startSelectorMap, startOffset, startDeltaMap)
        val end = resolveOnePoint(endSelectorMap, endOffset, endDeltaMap)

        if (start.first == end.first) {
            return selector("epubcfi(${start.first},:${start.second},:${end.second})")
        }
        val (common, startRemainder, endRemainder) = commonPath(start.first, end.first)
        return selector("epubcfi($common,$startRemainder:${start.second},$endRemainder:${end.second})")
    }

    private fun resolveOnePoint(selectorMap: String, offset: Int, deltaMap: String?): Pair<String, Int> {
        val entries = entries(selectorMap)
        if (entries != null) {
            val entry = entryWithCumulative(entries, offset)
            return entry.path to SDTDeltaMap.nfcToOriginalLocal(deltaMap, entry.cumulative, entry.local)
        }
        return selectorMap to SDTDeltaMap.nfcToOriginal(deltaMap, offset)
    }

    private fun selector(value: String): ReaderSourcePosition {
        return JsonObject().apply {
            addProperty("type", "FragmentSelector")
            addProperty("conformsTo", conformsTo)
            addProperty("value", value)
        }
    }
}

private class EPUBPositionMapper(structure: JsonObject) {

    private data class PathEntry(val ref: SDTContent.Ref, val path: String, val nodeCharStart: Int, val length: Int, val deltaMap: String?)

    private data class BlockEntry(val ref: SDTContent.Ref, val path: String)

    private val content: JsonArray
    private val pathEntries: List<PathEntry>
    private val blockEntries: List<BlockEntry>

    init {
        val content = structure.get("content") as? JsonArray ?: JsonArray()
        val pathEntries = mutableListOf<PathEntry>()
        val blockEntries = mutableListOf<BlockEntry>()

        SDTContent.walkContentRangeLeafBlocks(content, listOf(0) to listOf(content.size())) { leaf ->
            val blockSelectorMap = (leaf.block.get("anchor") as? JsonObject)?.get("selectorMap")?.asString
            if (!blockSelectorMap.isNullOrEmpty()) {
                blockEntries.add(BlockEntry(leaf.ref, stripAssertions(blockSelectorMap)))

                val nodes = leaf.block.get("content") as? JsonArray
                if (nodes != null) {
                    for ((index, value) in nodes.withIndex()) {
                        val node = value as? JsonObject ?: continue
                        val text = SDTContent.text(node) ?: continue
                        val textAnchor = node.get("anchor") as? JsonObject ?: continue
                        val selectorMap = textAnchor.get("selectorMap")?.asString ?: continue
                        val deltaMap = textAnchor.get("deltaMap")?.asString
                        val expanded = EPUBSelectorMap.expand(blockSelectorMap, selectorMap)
                        val nodeRef = leaf.ref + index
                        val entries = EPUBSelectorMap.entries(expanded)
                        if (entries != null) {
                            var cumulative = 0
                            for (entry in entries) {
                                pathEntries.add(PathEntry(nodeRef, stripAssertions(entry.path), cumulative, entry.length, deltaMap))
                                cumulative += entry.length
                            }
                        } else {
                            pathEntries.add(PathEntry(nodeRef, stripAssertions(expanded), 0, text.length, deltaMap))
                        }
                    }
                }
            }
        }

        this.content = content
        this.pathEntries = pathEntries
        this.blockEntries = blockEntries
    }

    fun sourcePosition(position: SDTPosition): ReaderSourcePosition? {
        val spans = SDTTextNodeSpan.spans(content, position)
        val first = spans.firstOrNull() ?: return null
        val last = spans.lastOrNull() ?: return null
        val startMap = expandedSelectorMap(first) ?: return null
        val endMap = expandedSelectorMap(last) ?: return null
        val startDeltaMap = (first.node.get("anchor") as? JsonObject)?.get("deltaMap")?.asString
        val endDeltaMap = (last.node.get("anchor") as? JsonObject)?.get("deltaMap")?.asString
        if (spans.size == 1) {
            return EPUBSelectorMap.resolve(startMap, first.start, first.end, startDeltaMap)
        }
        return EPUBSelectorMap.resolveRange(startMap, first.start, endMap, last.end, startDeltaMap, endDeltaMap)
    }

    fun sdtPosition(source: ReaderSourcePosition): SDTPosition? {
        if (source.get("type")?.asString != "FragmentSelector") return null
        val value = source.get("value")?.asString ?: return null
        val range = parseCFIRange(value) ?: return null
        val start = contentPoint(range.startPath, range.startOffset, isEnd = false) ?: return null
        val end = contentPoint(range.endPath, range.endOffset, isEnd = true) ?: return null
        return SDTPosition(start, end)
    }

    private fun contentPoint(path: String, offset: Int?, isEnd: Boolean): SDTContent.Ref? {
        val strippedPath = stripAssertions(path)

        for (entry in pathEntries) {
            if (entry.path != strippedPath) continue
            val localOffset = if (offset != null) {
                SDTDeltaMap.localOriginalToNFC(entry.deltaMap, entry.nodeCharStart, offset, entry.length)
            } else if (isEnd) {
                entry.length
            } else {
                0
            }
            return entry.ref + (entry.nodeCharStart + localOffset)
        }

        for (entry in blockEntries) {
            if (!cfiPathStartsWith(strippedPath, entry.path)) continue
            if (isEnd) {
                val end = entry.ref.toMutableList()
                end[end.size - 1] = end[end.size - 1] + 1
                return end
            }
            return entry.ref
        }

        return null
    }

    private fun expandedSelectorMap(span: SDTTextNodeSpan): String? {
        val blockSelectorMap = (span.block.get("anchor") as? JsonObject)?.get("selectorMap")?.asString
        if (blockSelectorMap.isNullOrEmpty()) return null
        val selectorMap = (span.node.get("anchor") as? JsonObject)?.get("selectorMap")?.asString ?: return null
        return EPUBSelectorMap.expand(blockSelectorMap, selectorMap)
    }

    companion object {
        private fun stripAssertions(path: String): String {
            return path.replace(Regex("\\[[^]]*]"), "")
        }

        private fun cfiPathStartsWith(path: String, prefix: String): Boolean {
            if (!path.startsWith(prefix)) return false
            if (prefix.length >= path.length) return true
            val nextChar = path[prefix.length]
            return nextChar == '/' || nextChar == ':' || nextChar == '!'
        }

        private data class CFIRange(val startPath: String, val startOffset: Int?, val endPath: String, val endOffset: Int?)

        private fun parseCFIRange(value: String): CFIRange? {
            val inner = firstMatch("^epubcfi\\((.*)\\)$", value)?.getOrNull(1) ?: return null
            val parts = splitTopLevel(inner)
            val startRaw: String
            val endRaw: String
            when (parts.size) {
                3 -> {
                    startRaw = parts[0] + parts[1]
                    endRaw = parts[0] + parts[2]
                }

                1 -> {
                    startRaw = parts[0]
                    endRaw = parts[0]
                }

                else -> return null
            }
            val start = splitOffset(startRaw)
            val end = splitOffset(endRaw)
            return CFIRange(start.first, start.second, end.first, end.second)
        }

        private fun splitTopLevel(value: String): List<String> {
            val parts = mutableListOf<String>()
            var depth = 0
            val current = StringBuilder()
            for (char in value) {
                when {
                    char == '[' -> depth += 1
                    char == ']' -> depth = maxOf(0, depth - 1)
                    char == ',' && depth == 0 -> {
                        parts.add(current.toString())
                        current.setLength(0)
                        continue
                    }
                }
                current.append(char)
            }
            parts.add(current.toString())
            return parts
        }

        private fun splitOffset(path: String): Pair<String, Int?> {
            val groups = firstMatch("^(.*?):(\\d+)(?:\\[[^]]*])?$", path) ?: return path to null
            val offset = groups.getOrNull(2)?.toIntOrNull() ?: return path to null
            return (groups.getOrNull(1) ?: "") to offset
        }
    }
}

class SnapshotPositionMapper(structure: JsonObject) {
    fun sourcePosition(position: SDTPosition): ReaderSourcePosition? = TODO("Ported in N14b-3e")
    fun sdtPosition(source: ReaderSourcePosition): SDTPosition? = TODO("Ported in N14b-3e")
}

private fun jsParseInt(value: String): Int? {
    var text = value.trimStart()
    var sign = 1
    if (text.startsWith("-") || text.startsWith("+")) {
        sign = if (text[0] == '-') -1 else 1
        text = text.substring(1)
    }
    val digits = text.takeWhile { it in '0'..'9' }
    if (digits.isEmpty()) return null
    return digits.toIntOrNull()?.let { sign * it }
}

private fun firstMatch(pattern: String, input: String): List<String>? {
    return Regex(pattern, RegexOption.DOT_MATCHES_ALL).find(input)?.groupValues
}