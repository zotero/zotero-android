package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.amshove.kluent.shouldBeEqualTo
import org.amshove.kluent.shouldBeFalse
import org.amshove.kluent.shouldBeTrue
import org.junit.Test
import org.zotero.android.utils.TestFilesUtils

class SDTReadAloudSegmentsTest {

    @Test
    fun `joins the parts of a paragraph and drops a hard hyphen continued in lowercase`() {
        val structure = document(
            paragraph(listOf(textNode("A hyphen-")), nextPart = listOf(1)),
            paragraph(listOf(textNode("ated word.")), previousPart = listOf(0))
        )

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("A hyphenated word.")
        segments.first().start shouldBeEqualTo listOf(0, 0, 0)
        segments.first().end shouldBeEqualTo listOf(1, 0, 10)
        segments.first().isParagraphStart.shouldBeTrue()
    }

    @Test
    fun `separates words of adjacent parts with a space`() {
        val structure = document(
            paragraph(listOf(textNode("First")), nextPart = listOf(1)),
            paragraph(listOf(textNode("second.")), previousPart = listOf(0))
        )

        SDTReadAloudSegments.segments(structure).map { it.text } shouldBeEqualTo listOf("First second.")
    }

    @Test
    fun `leaves out a bracket group that is mostly linked text`() {
        val structure = document(
            paragraph(listOf(textNode("Claim "), textNode("[12]", hasRefs = true), textNode(" holds.")))
        )

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("Claim holds.")
        segments.first().start shouldBeEqualTo listOf(0, 0, 0)
        segments.first().end shouldBeEqualTo listOf(0, 2, 7)
    }

    @Test
    fun `positions text after a group that was left out partway through its node`() {
        val structure = document(
            paragraph(
                listOf(
                    textNode("Claim (see "),
                    textNode("Smith 2020", hasRefs = true),
                    textNode(") holds. Next sentence.")
                )
            )
        )

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("Claim holds.", "Next sentence.")
        segments.last().start shouldBeEqualTo listOf(0, 2, 9)
        segments.last().end shouldBeEqualTo listOf(0, 2, 23)
    }

    @Test
    fun `keeps a parenthesized aside without links`() {
        val structure = document(paragraph(listOf(textNode("Text (see above) here."))))

        SDTReadAloudSegments.segments(structure).map { it.text } shouldBeEqualTo listOf("Text (see above) here.")
    }

    @Test
    fun `leaves out a linked superscript marker`() {
        val structure = document(
            paragraph(
                listOf(
                    textNode("Fact."),
                    textNode("3", hasRefs = true, isSuperscript = true),
                    textNode(" Next fact.")
                )
            )
        )

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("Fact.", "Next fact.")
        segments.map { it.isParagraphStart } shouldBeEqualTo listOf(true, false)
    }

    @Test
    fun `skips blocks with an excluded top-level flowClass`() {
        val excludedBlock = JsonObject().apply {
            addProperty("type", "paragraph")
            addProperty("flowClass", "excluded")
            add("content", JsonArray().apply { add(textNode("12")) })
        }
        val structure = document(excludedBlock, paragraph(listOf(textNode("Body."))))

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("Body.")
        segments.first().start shouldBeEqualTo listOf(1, 0, 0)
        segments.first().end shouldBeEqualTo listOf(1, 0, 5)
    }

    @Test
    fun `anchors positions to nodes with visible text`() {
        val structure = document(paragraph(listOf(textNode("   "), textNode("Word."))))

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("Word.")
        segments.first().start shouldBeEqualTo listOf(0, 1, 0)
        segments.first().end shouldBeEqualTo listOf(0, 1, 5)
    }

    @Test
    fun `reads every leaf block as its own paragraph`() {
        val list = JsonObject().apply {
            addProperty("type", "list")
            add(
                "content",
                JsonArray().apply {
                    add(listItem(listOf(textNode("First item"))))
                    add(listItem(listOf(textNode("Second item"))))
                }
            )
        }
        val structure = document(list)

        val segments = SDTReadAloudSegments.segments(structure)

        segments.map { it.text } shouldBeEqualTo listOf("First item", "Second item")
        segments.map { it.isParagraphStart } shouldBeEqualTo listOf(true, true)
        segments.map { it.start } shouldBeEqualTo listOf(listOf(0, 0, 0, 0), listOf(0, 1, 0, 0))
    }

    @Test
    fun `builds well-formed segments for 1_epub`() = assertWellFormedSegments("1_epub")

    @Test
    fun `builds well-formed segments for 1_advanced_epub`() = assertWellFormedSegments("1_advanced_epub")

    @Test
    fun `builds well-formed segments for 2_epub`() = assertWellFormedSegments("2_epub")

    @Test
    fun `builds well-formed segments for 2_advanced_epub`() = assertWellFormedSegments("2_advanced_epub")

    @Test
    fun `builds well-formed segments for 3_epub`() = assertWellFormedSegments("3_epub")

    @Test
    fun `builds well-formed segments for 1_html`() = assertWellFormedSegments("1_html")

    private fun assertWellFormedSegments(fixture: String) {
        val structure = JsonParser.parseString(TestFilesUtils.loadTextFile("${fixture}_structured_text.json")).asJsonObject

        val segments = SDTReadAloudSegments.segments(structure)

        segments.isNotEmpty().shouldBeTrue()
        segments.first().isParagraphStart.shouldBeTrue()
        for (segment in segments) {
            segment.text.isNotEmpty().shouldBeTrue()
            segment.text shouldBeEqualTo segment.text.trim()
            segment.text.contains("  ").shouldBeFalse()
            isTextPoint(segment.start, structure).shouldBeTrue()
            isTextPoint(segment.end, structure).shouldBeTrue()
            (SDTContent.compareRefs(segment.start, segment.end) <= 0).shouldBeTrue()
        }
    }

    private fun isTextPoint(point: List<Int>, structure: JsonObject): Boolean {
        val offset = point.lastOrNull() ?: return false
        val text = SDTContent.text(SDTContent.node(point.dropLast(1), structure)) ?: return false
        return offset >= 0 && offset <= text.length
    }

    private fun document(vararg content: JsonObject): JsonObject {
        return JsonObject().apply { add("content", JsonArray().apply { content.forEach { add(it) } }) }
    }

    private fun paragraph(nodes: List<JsonObject>, previousPart: List<Int>? = null, nextPart: List<Int>? = null): JsonObject {
        return JsonObject().apply {
            addProperty("type", "paragraph")
            add("content", JsonArray().apply { nodes.forEach { add(it) } })
            if (previousPart != null) {
                add("previousPart", JsonArray().apply { previousPart.forEach { add(it) } })
            }
            if (nextPart != null) {
                add("nextPart", JsonArray().apply { nextPart.forEach { add(it) } })
            }
        }
    }

    private fun listItem(nodes: List<JsonObject>): JsonObject {
        return paragraph(nodes).apply { addProperty("type", "listitem") }
    }

    private fun textNode(text: String, hasRefs: Boolean = false, isSuperscript: Boolean = false): JsonObject {
        return JsonObject().apply {
            addProperty("text", text)
            if (hasRefs) {
                add("refs", JsonArray().apply { add(JsonObject().apply { addProperty("type", "reference") }) })
            }
            if (isSuperscript) {
                add("style", JsonObject().apply { addProperty("sup", true) })
            }
        }
    }
}