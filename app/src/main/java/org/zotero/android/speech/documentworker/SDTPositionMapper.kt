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

class EPUBPositionMapper(structure: JsonObject) {
    fun sourcePosition(position: SDTPosition): ReaderSourcePosition? = TODO("Ported in N14b-3d")
    fun sdtPosition(source: ReaderSourcePosition): SDTPosition? = TODO("Ported in N14b-3d")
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