package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonElement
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

private class SnapshotDomMap private constructor(val roots: List<Node>, private val nodes: List<Node>) {

    class Node(dictionary: JsonObject, val parent: Node?) {
        val tag: String = dictionary.get("tag")?.asString ?: ""
        val index: Int = SDTContent.integer(dictionary.get("index")) ?: 0
        val flags: Int = SDTContent.integer(dictionary.get("flags")) ?: 0
        val id: String? = dictionary.get("id")?.asString
        val previousId: String? = dictionary.get("prevId")?.asString
        val textStart: Int = SDTContent.integer(dictionary.get("textStart")) ?: 0
        val textLength: Int = SDTContent.integer(dictionary.get("textLength")) ?: 0
        val children: MutableList<Node> = mutableListOf()
    }

    private data class Segment(
        var tag: String? = null,
        var pseudo: String? = null,
        var n: Int? = null,
        var id: String? = null,
        var previousId: String? = null
    )

    private sealed class Anchor {
        object Body : Anchor()
        data class Id(val value: String) : Anchor()
    }

    fun deepestNode(start: Int, end: Int): Node? {
        var result: Node? = null
        var candidates = roots
        while (true) {
            val next = candidates.firstOrNull { it.textStart <= start && end <= it.textStart + it.textLength } ?: break
            result = next
            candidates = next.children
        }
        return result
    }

    fun node(selector: String): Node? {
        val parsed = parseSelectorPath(selector) ?: return null
        var match: Node? = null
        for (node in nodes) {
            if (matches(node, parsed.first, parsed.second)) {
                if (match != null) return null
                match = node
            }
        }
        return match
    }

    companion object {
        private const val firstOfType = 1
        private const val lastOfType = 2
        private const val lastChild = 4

        fun create(domMap: JsonElement?): SnapshotDomMap? {
            val array = domMap as? JsonArray ?: return null
            if (array.size() == 0) return null
            val nodes = mutableListOf<Node>()
            val roots = mutableListOf<Node>()
            for (element in array) {
                val dictionary = element as? JsonObject ?: continue
                roots.add(build(dictionary, null, nodes))
            }
            return SnapshotDomMap(roots, nodes)
        }

        private fun build(dictionary: JsonObject, parent: Node?, nodes: MutableList<Node>): Node {
            val node = Node(dictionary, parent)
            nodes.add(node)
            val children = dictionary.get("children") as? JsonArray
            if (children != null) {
                for (child in children) {
                    val childObject = child as? JsonObject ?: continue
                    node.children.add(build(childObject, node, nodes))
                }
            }
            return node
        }

        fun selector(node: Node): String {
            val segments = mutableListOf<String>()
            var current: Node? = node
            while (current != null) {
                val id = current.id
                if (id != null) {
                    segments.add(0, "#" + cssEscape(id))
                    return segments.joinToString(" > ")
                }
                segments.add(0, segmentFor(current))
                current = current.parent
            }
            segments.add(0, "body")
            return segments.joinToString(" > ")
        }

        private fun segmentFor(node: Node): String {
            val pseudo = when {
                node.flags and firstOfType != 0 && node.flags and lastOfType != 0 -> ""
                node.index == 0 -> ":first-child"
                node.flags and firstOfType != 0 -> ":first-of-type"
                node.flags and lastChild != 0 -> ":last-child"
                node.flags and lastOfType != 0 -> ":last-of-type"
                else -> ":nth-child(${node.index + 1})"
            }
            return node.tag + pseudo
        }

        private fun parseSelectorPath(selector: String): Pair<Anchor?, List<Segment>>? {
            val parts = selector.split(" > ").toMutableList()
            var anchor: Anchor? = null
            var firstSegment: Segment? = null
            val first = parts[0]
            if (first == "body") {
                if (parts.size == 1) return null
                anchor = Anchor.Body
                parts.removeAt(0)
            } else if (first.startsWith("#")) {
                val plusIndex = first.indexOf(" + ")
                if (plusIndex != -1) {
                    val segment = parseSegment(first.substring(plusIndex + 3)) ?: return null
                    segment.previousId = first.substring(1, plusIndex)
                    firstSegment = segment
                } else if (parts.size == 1) {
                    firstSegment = Segment(id = first.substring(1))
                } else {
                    anchor = Anchor.Id(first.substring(1))
                }
                parts.removeAt(0)
            }
            val segments = mutableListOf<Segment>()
            firstSegment?.let { segments.add(it) }
            for (part in parts) {
                segments.add(parseSegment(part) ?: return null)
            }
            if (segments.isEmpty()) return null
            return anchor to segments
        }

        private fun parseSegment(part: String): Segment? {
            val pattern = "^([a-zA-Z][a-zA-Z0-9-]*)(?::(first-child|first-of-type|last-child|last-of-type|nth-child\\((\\d+)\\)))?$"
            if (part.isEmpty()) return null
            val groups = firstMatch(pattern, part) ?: return null
            val segment = Segment(tag = groups[1].lowercase())
            if (groups[2].isNotEmpty()) {
                if (groups[3].isNotEmpty()) {
                    segment.pseudo = "nth-child"
                    segment.n = groups[3].toIntOrNull()
                } else {
                    segment.pseudo = groups[2]
                }
            }
            return segment
        }

        private fun matches(node: Node, anchor: Anchor?, segments: List<Segment>): Boolean {
            var current: Node? = node
            for (segment in segments.asReversed()) {
                val n = current ?: return false
                if (!matchesSegment(n, segment)) return false
                current = n.parent
            }
            return when (anchor) {
                is Anchor.Body -> current == null
                is Anchor.Id -> {
                    val nodeId = current?.id ?: return false
                    cssEscape(nodeId) == anchor.value
                }
                null -> true
            }
        }

        private fun matchesSegment(node: Node, segment: Segment): Boolean {
            val id = segment.id
            if (id != null) {
                val nodeId = node.id ?: return false
                return cssEscape(nodeId) == id
            }
            if (node.tag != segment.tag) return false
            val previousId = segment.previousId
            if (previousId != null) {
                val nodePreviousId = node.previousId ?: return false
                if (cssEscape(nodePreviousId) != previousId) return false
            }
            return when (segment.pseudo) {
                null -> true
                "first-child" -> node.index == 0
                "first-of-type" -> node.flags and firstOfType != 0
                "last-child" -> node.flags and lastChild != 0
                "last-of-type" -> node.flags and lastOfType != 0
                "nth-child" -> node.index + 1 == segment.n
                else -> false
            }
        }

        fun cssEscape(value: String): String {
            val result = StringBuilder()
            val firstUnit = value.firstOrNull()?.code
            for ((index, char) in value.withIndex()) {
                val unit = char.code
                if (unit == 0) {
                    result.append('�')
                    continue
                }
                if ((unit in 0x0001..0x001F) || unit == 0x007F ||
                    (index == 0 && unit in 0x0030..0x0039) ||
                    (index == 1 && unit in 0x0030..0x0039 && firstUnit == 0x002D)
                ) {
                    result.append('\\')
                    result.append(unit.toString(16))
                    result.append(' ')
                    continue
                }
                if (index == 0 && value.length == 1 && unit == 0x002D) {
                    result.append('\\')
                    result.append(char)
                    continue
                }
                if (unit >= 0x0080 || unit == 0x002D || unit == 0x005F ||
                    unit in 0x0030..0x0039 ||
                    unit in 0x0041..0x005A ||
                    unit in 0x0061..0x007A
                ) {
                    result.append(char)
                    continue
                }
                result.append('\\')
                result.append(char)
            }
            return result.toString()
        }
    }
}

private class SnapshotPositionMapper(structure: JsonObject) {

    private data class StreamEntry(
        val ref: SDTContent.Ref,
        val stream: Int,
        val rawLength: Int,
        val nfcLength: Int,
        val deltaMap: String?,
        val isBlock: Boolean
    )

    private val content: JsonArray
    private val domMap: SnapshotDomMap?
    private val entries: List<StreamEntry>
    private val entriesByRef: Map<SDTContent.Ref, StreamEntry>

    init {
        val content = structure.get("content") as? JsonArray ?: JsonArray()
        val domMap = SnapshotDomMap.create((structure.get("catalog") as? JsonObject)?.get("domMap"))
        val entries = mutableListOf<StreamEntry>()

        SDTContent.walkContentRangeLeafBlocks(content, listOf(0) to listOf(content.size())) { leaf ->
            var addedTextEntry = false
            val nodes = leaf.block.get("content") as? JsonArray
            if (nodes != null) {
                for ((index, value) in nodes.withIndex()) {
                    val node = value as? JsonObject ?: continue
                    SDTContent.text(node) ?: continue
                    val anchor = node.get("anchor") as? JsonObject ?: continue
                    val stream = SDTContent.integer(anchor.get("stream")) ?: continue
                    val deltaMap = anchor.get("deltaMap")?.asString
                    val nfcLength = SDTContent.text(node)?.length ?: continue
                    entries.add(
                        StreamEntry(
                            ref = leaf.ref + index,
                            stream = stream,
                            rawLength = SDTDeltaMap.nfcToOriginalLocal(deltaMap, 0, nfcLength),
                            nfcLength = nfcLength,
                            deltaMap = deltaMap,
                            isBlock = false
                        )
                    )
                    addedTextEntry = true
                }
            }
            if (!addedTextEntry) {
                val selectorMap = (leaf.block.get("anchor") as? JsonObject)?.get("selectorMap")?.asString
                if (!selectorMap.isNullOrEmpty()) {
                    val matched = domMap?.node(selectorMap)
                    if (matched != null) {
                        entries.add(StreamEntry(leaf.ref, matched.textStart, matched.textLength, 0, null, true))
                    }
                }
            }
        }

        val sortedEntries = entries.withIndex()
            .sortedWith(compareBy({ it.value.stream }, { it.index }))
            .map { it.value }
        val entriesByRef = mutableMapOf<SDTContent.Ref, StreamEntry>()
        for (entry in entries) {
            entriesByRef[entry.ref] = entry
        }

        this.content = content
        this.domMap = domMap
        this.entries = sortedEntries
        this.entriesByRef = entriesByRef
    }

    fun sourcePosition(position: SDTPosition): ReaderSourcePosition? {
        var start: Int? = null
        var end: Int? = null
        for (span in SDTTextNodeSpan.spans(content, position)) {
            val entry = entriesByRef[span.ref] ?: continue
            if (start == null) {
                start = entry.stream + SDTDeltaMap.nfcToOriginalLocal(entry.deltaMap, 0, span.start)
            }
            end = entry.stream + SDTDeltaMap.nfcToOriginalLocal(entry.deltaMap, 0, span.end)
        }
        val startValue = start ?: return null
        val endValue = end ?: return null
        if (endValue <= startValue) return null
        return selector(startValue, endValue)
    }

    fun sdtPosition(source: ReaderSourcePosition): SDTPosition? {
        val range = streamRange(source) ?: return null
        val start = contentPoint(range.first, isEnd = false) ?: return null
        val end = if (range.second == range.first) start else contentPoint(range.second, isEnd = true)
        if (end == null || SDTContent.compareRefs(start, end) > 0) return null
        return SDTPosition(start, end)
    }

    private fun selector(start: Int, end: Int): ReaderSourcePosition {
        val containing = domMap?.deepestNode(start, end)
        if (containing == null) {
            return JsonObject().apply {
                addProperty("type", "TextPositionSelector")
                addProperty("start", start)
                addProperty("end", end)
            }
        }
        val value = SnapshotDomMap.selector(containing)
        if (start == containing.textStart && end == containing.textStart + containing.textLength) {
            return JsonObject().apply {
                addProperty("type", "CssSelector")
                addProperty("value", value)
            }
        }
        return JsonObject().apply {
            addProperty("type", "CssSelector")
            addProperty("value", value)
            add(
                "refinedBy",
                JsonObject().apply {
                    addProperty("type", "TextPositionSelector")
                    addProperty("start", start - containing.textStart)
                    addProperty("end", end - containing.textStart)
                }
            )
        }
    }

    private fun streamRange(source: ReaderSourcePosition): Pair<Int, Int>? {
        return when (source.get("type")?.asString) {
            "TextPositionSelector" -> {
                val start = SDTContent.integer(source.get("start")) ?: return null
                val end = SDTContent.integer(source.get("end")) ?: return null
                start to end
            }

            "CssSelector" -> {
                val value = source.get("value")?.asString ?: return null
                val matched = domMap?.node(value) ?: return null
                val refinedBy = source.get("refinedBy") as? JsonObject
                if (refinedBy != null && refinedBy.get("type")?.asString == "TextPositionSelector") {
                    val start = SDTContent.integer(refinedBy.get("start")) ?: return null
                    val end = SDTContent.integer(refinedBy.get("end")) ?: return null
                    (matched.textStart + start) to (matched.textStart + end)
                } else {
                    matched.textStart to (matched.textStart + matched.textLength)
                }
            }

            else -> null
        }
    }

    private fun contentPoint(streamPosition: Int, isEnd: Boolean): SDTContent.Ref? {
        val entry = (if (isEnd) lastEntry(streamPosition) else firstEntry(streamPosition)) ?: return null
        if (entry.isBlock) return entry.ref
        val localRaw = (streamPosition - entry.stream).coerceIn(0, entry.rawLength)
        return entry.ref + SDTDeltaMap.localOriginalToNFC(entry.deltaMap, 0, localRaw, entry.nfcLength)
    }

    private fun firstEntry(streamPosition: Int): StreamEntry? {
        var low = 0
        var high = entries.size
        while (low < high) {
            val middle = (low + high) / 2
            if (entries[middle].stream + entries[middle].rawLength <= streamPosition) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        return if (low < entries.size) entries[low] else null
    }

    private fun lastEntry(streamPosition: Int): StreamEntry? {
        var low = 0
        var high = entries.size
        while (low < high) {
            val middle = (low + high) / 2
            if (entries[middle].stream < streamPosition) {
                low = middle + 1
            } else {
                high = middle
            }
        }
        return if (low > 0) entries[low - 1] else null
    }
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