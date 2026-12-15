package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeNull
import org.junit.Test

class SDTPositionMapperTest {

    @Test
    fun `isn't created for PDF`() {
        val structure = document("pdf", emptyList())

        SDTPositionMapper.create(structure).shouldBeNull()
    }

    @Test
    fun `passes SDT positions through`() {
        val mapper = SDTPositionMapper.create(epub(emptyList()))

        val position = mapper?.sdtPosition(startEnd(listOf(0, 0, 1), listOf(0, 0, 2)))

        position?.start shouldBeEqualTo listOf(0, 0, 1)
        position?.end shouldBeEqualTo listOf(0, 0, 2)
    }

    private val epubStructure = epub(
        listOf(
            paragraph("/6/4!/4/2", listOf(textNode("Hello world.", selectorMap = "/1"))),
            paragraph("/6/4!/4/4", listOf(textNode("Next one.", selectorMap = "/1")))
        )
    )

    @Test
    fun `maps a range within a text node to a CFI range`() {
        val source = SDTPositionMapper.create(epubStructure)?.sourcePosition(SDTPosition(listOf(0, 0, 0), listOf(0, 0, 5)))

        source?.get("type")?.asString shouldBeEqualTo "FragmentSelector"
        source?.get("value")?.asString shouldBeEqualTo "epubcfi(/6/4!/4/2/1,:0,:5)"
    }

    @Test
    fun `maps a single character to a CFI point`() {
        val source = SDTPositionMapper.create(epubStructure)?.sourcePosition(SDTPosition(listOf(0, 0, 6), listOf(0, 0, 7)))

        source?.get("value")?.asString shouldBeEqualTo "epubcfi(/6/4!/4/2/1:6)"
    }

    @Test
    fun `maps a range across blocks to a CFI range with a common path`() {
        val source = SDTPositionMapper.create(epubStructure)?.sourcePosition(SDTPosition(listOf(0, 0, 6), listOf(1, 0, 4)))

        source?.get("value")?.asString shouldBeEqualTo "epubcfi(/6/4!/4,/2/1:6,/4/1:4)"
    }

    @Test
    fun `maps a CFI range back to an SDT position`() {
        val position = SDTPositionMapper.create(epubStructure)?.sdtPosition(cfi("epubcfi(/6/4!/4,/2/1:6,/4/1:4)"))

        position?.start shouldBeEqualTo listOf(0, 0, 6)
        position?.end shouldBeEqualTo listOf(1, 0, 4)
    }

    @Test
    fun `ignores CFI assertions`() {
        val position = SDTPositionMapper.create(epubStructure)?.sdtPosition(cfi("epubcfi(/6/4[chap01]!/4[body01]/2/1:3)"))

        position?.start shouldBeEqualTo listOf(0, 0, 3)
        position?.end shouldBeEqualTo listOf(0, 0, 3)
    }

    @Test
    fun `falls back to block boundaries for paths without a text node`() {
        val position = SDTPositionMapper.create(epubStructure)?.sdtPosition(cfi("epubcfi(/6/4!/4/4/3:0)"))

        position?.start shouldBeEqualTo listOf(1)
        position?.end shouldBeEqualTo listOf(2)
    }

    @Test
    fun `translates offsets between NFC and the original text`() {
        val structure = epub(listOf(paragraph("/4/2", listOf(textNode("café", selectorMap = "/1", deltaMap = "4 -1")))))
        val mapper = SDTPositionMapper.create(structure)

        mapper?.sourcePosition(SDTPosition(listOf(0, 0, 0), listOf(0, 0, 4)))?.get("value")?.asString shouldBeEqualTo "epubcfi(/4/2/1,:0,:5)"
        mapper?.sdtPosition(cfi("epubcfi(/4/2/1,:0,:5)"))?.end shouldBeEqualTo listOf(0, 0, 4)
    }

    private val snapshotStructure = snapshot(
        domMap = listOf(domMapNode("p", 0, 1, 0, 12), domMapNode("p", 1, 6, 12, 10)),
        content = listOf(snapshotParagraph("Hello world.", 0), snapshotParagraph("Second one", 12))
    )

    @Test
    fun `maps a whole element to a CSS selector`() {
        val source = SDTPositionMapper.create(snapshotStructure)?.sourcePosition(SDTPosition(listOf(0, 0, 0), listOf(0, 0, 12)))

        source?.get("type")?.asString shouldBeEqualTo "CssSelector"
        source?.get("value")?.asString shouldBeEqualTo "body > p:first-child"
        source?.get("refinedBy").shouldBeNull()
    }

    @Test
    fun `refines a CSS selector by a text position`() {
        val source = SDTPositionMapper.create(snapshotStructure)?.sourcePosition(SDTPosition(listOf(1, 0, 0), listOf(1, 0, 6)))
        val refinedBy = source?.get("refinedBy") as? JsonObject

        source?.get("value")?.asString shouldBeEqualTo "body > p:last-child"
        refinedBy?.get("type")?.asString shouldBeEqualTo "TextPositionSelector"
        refinedBy?.get("start")?.asInt shouldBeEqualTo 0
        refinedBy?.get("end")?.asInt shouldBeEqualTo 6
    }

    @Test
    fun `maps a range across elements to a body text position`() {
        val source = SDTPositionMapper.create(snapshotStructure)?.sourcePosition(SDTPosition(listOf(0, 0, 6), listOf(1, 0, 6)))

        source?.get("type")?.asString shouldBeEqualTo "TextPositionSelector"
        source?.get("start")?.asInt shouldBeEqualTo 6
        source?.get("end")?.asInt shouldBeEqualTo 18
    }

    @Test
    fun `maps a refined CSS selector back to an SDT position`() {
        val source = cssSelector("body > p:last-child", refinedByStart = 0, refinedByEnd = 6)

        val position = SDTPositionMapper.create(snapshotStructure)?.sdtPosition(source)

        position?.start shouldBeEqualTo listOf(1, 0, 0)
        position?.end shouldBeEqualTo listOf(1, 0, 6)
    }

    @Test
    fun `maps a body text position back to an SDT position`() {
        val position = SDTPositionMapper.create(snapshotStructure)?.sdtPosition(textPositionSelector(6, 18))

        position?.start shouldBeEqualTo listOf(0, 0, 6)
        position?.end shouldBeEqualTo listOf(1, 0, 6)
    }

    @Test
    fun `roots selectors at the nearest element with an id, escaped like CSS escape`() {
        val structure = snapshot(
            domMap = listOf(domMapNode("section", 0, 3, 0, 5, id = "1a")),
            content = listOf(snapshotParagraph("Hello", 0))
        )
        val mapper = SDTPositionMapper.create(structure)

        mapper?.sourcePosition(SDTPosition(listOf(0, 0, 0), listOf(0, 0, 5)))?.get("value")?.asString shouldBeEqualTo "#\\31 a"
        mapper?.sdtPosition(cssSelector("#\\31 a"))?.end shouldBeEqualTo listOf(0, 0, 5)
    }

    private fun document(processorType: String, content: List<JsonObject>): JsonObject {
        return JsonObject().apply {
            add("metadata", JsonObject().apply { add("processor", JsonObject().apply { addProperty("type", processorType) }) })
            add("content", JsonArray().apply { content.forEach { add(it) } })
        }
    }

    private fun epub(content: List<JsonObject>): JsonObject = document("epub", content)

    private fun paragraph(selectorMap: String, content: List<JsonObject>): JsonObject {
        return JsonObject().apply {
            addProperty("type", "paragraph")
            add("anchor", JsonObject().apply { addProperty("selectorMap", selectorMap) })
            add("content", JsonArray().apply { content.forEach { add(it) } })
        }
    }

    private fun textNode(text: String, selectorMap: String? = null, deltaMap: String? = null, stream: Int? = null): JsonObject {
        return JsonObject().apply {
            addProperty("text", text)
            if (selectorMap != null || deltaMap != null || stream != null) {
                add(
                    "anchor",
                    JsonObject().apply {
                        if (selectorMap != null) addProperty("selectorMap", selectorMap)
                        if (deltaMap != null) addProperty("deltaMap", deltaMap)
                        if (stream != null) addProperty("stream", stream)
                    }
                )
            }
        }
    }

    private fun cfi(value: String): JsonObject {
        return JsonObject().apply {
            addProperty("type", "FragmentSelector")
            addProperty("value", value)
        }
    }

    private fun startEnd(start: List<Int>, end: List<Int>): JsonObject {
        return JsonObject().apply {
            add("start", JsonArray().apply { start.forEach { add(it) } })
            add("end", JsonArray().apply { end.forEach { add(it) } })
        }
    }

    private fun domMapNode(tag: String, index: Int, flags: Int, textStart: Int, textLength: Int, id: String? = null): JsonObject {
        return JsonObject().apply {
            addProperty("tag", tag)
            addProperty("index", index)
            addProperty("flags", flags)
            addProperty("textStart", textStart)
            addProperty("textLength", textLength)
            if (id != null) addProperty("id", id)
        }
    }

    private fun snapshot(domMap: List<JsonObject>, content: List<JsonObject>): JsonObject {
        return JsonObject().apply {
            add("metadata", JsonObject().apply { add("processor", JsonObject().apply { addProperty("type", "snapshot") }) })
            add("catalog", JsonObject().apply { add("domMap", JsonArray().apply { domMap.forEach { add(it) } }) })
            add("content", JsonArray().apply { content.forEach { add(it) } })
        }
    }

    private fun snapshotParagraph(text: String, stream: Int): JsonObject {
        return JsonObject().apply {
            addProperty("type", "paragraph")
            add("content", JsonArray().apply { add(textNode(text, stream = stream)) })
        }
    }

    private fun cssSelector(value: String, refinedByStart: Int? = null, refinedByEnd: Int? = null): JsonObject {
        return JsonObject().apply {
            addProperty("type", "CssSelector")
            addProperty("value", value)
            if (refinedByStart != null && refinedByEnd != null) {
                add(
                    "refinedBy",
                    JsonObject().apply {
                        addProperty("type", "TextPositionSelector")
                        addProperty("start", refinedByStart)
                        addProperty("end", refinedByEnd)
                    }
                )
            }
        }
    }

    private fun textPositionSelector(start: Int, end: Int): JsonObject {
        return JsonObject().apply {
            addProperty("type", "TextPositionSelector")
            addProperty("start", start)
            addProperty("end", end)
        }
    }
}