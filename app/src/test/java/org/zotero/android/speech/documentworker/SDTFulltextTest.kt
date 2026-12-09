package org.zotero.android.speech.documentworker

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.zotero.android.utils.TestFilesUtils

class SDTFulltextTest {

    @Test
    fun `uses half-open page content ranges over top-level blocks`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(2)), listOf(listOf(2), listOf(3))),
            content = listOf(
                paragraph("abcdef"),
                list(listItem("hello"), listItem("world")),
                paragraph("outside")
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "abcdef\n\nhello\nworld"
        fulltext(structure, listOf(1)) shouldBeEqualTo "outside"
        fulltext(structure, listOf(1, 0)) shouldBeEqualTo "outside\n\nabcdef\n\nhello\nworld"
    }

    @Test
    fun `emits continuation chains once when all parts are in the selected pages`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(2))),
            content = listOf(
                paragraph("abcdef", nextPart = listOf(1)),
                paragraph("ghij", previousPart = listOf(0))
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "abcdef ghij"
    }

    @Test
    fun `keeps page-split slices of a block together in part chains`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(0, 0, 11)), listOf(listOf(0, 0, 11), listOf(2))),
            content = listOf(
                paragraph("first-half second-half", nextPart = listOf(1)),
                paragraph("continuation.", previousPart = listOf(0))
            )
        )

        fulltext(structure, listOf(0, 1)) shouldBeEqualTo "first-half second-half continuation."
        fulltext(structure, listOf(0)) shouldBeEqualTo "first-half"
        fulltext(structure, listOf(1)) shouldBeEqualTo "second-half continuation."
    }

    @Test
    fun `drops hard hyphen at explicit part boundaries`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(2))),
            content = listOf(
                paragraph("hyphen-", nextPart = listOf(1)),
                paragraph("ated", previousPart = listOf(0))
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "hyphenated"
    }

    @Test
    fun `keeps hard hyphen when the next part is not a lowercase continuation`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(2))),
            content = listOf(
                paragraph("Object-", nextPart = listOf(1)),
                paragraph("Shape", previousPart = listOf(0))
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "Object-Shape"
    }

    @Test
    fun `treats a nested end boundary as before that child`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(1, 0)), listOf(listOf(1, 0), listOf(2))),
            content = listOf(
                paragraph("before list"),
                list(listItem("first item"), listItem("second item"))
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "before list"
        fulltext(structure, listOf(1)) shouldBeEqualTo "first item\nsecond item"
    }

    @Test
    fun `keeps separators when selected pages split sibling children of one container`() {
        val structure = document(
            pages = listOf(listOf(listOf(0, 0), listOf(0, 1)), listOf(listOf(0, 1), listOf(0, 2))),
            content = listOf(list(listItem("first item"), listItem("second item")))
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "first item"
        fulltext(structure, listOf(1)) shouldBeEqualTo "second item"
        fulltext(structure, listOf(0, 1)) shouldBeEqualTo "first item\nsecond item"
    }

    @Test
    fun `emits nested continuation chains once`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(2))),
            content = listOf(
                list(listItem("programming", nextPart = listOf(1, 0))),
                list(listItem("and is used", previousPart = listOf(0, 0)))
            )
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "programming and is used"
    }

    @Test
    fun `respects text-offset page boundaries`() {
        val structure = document(
            pages = listOf(
                listOf(listOf(0, 0, 0), listOf(0, 0, 3)),
                listOf(listOf(0, 0, 3), listOf(0, 0, 6))
            ),
            content = listOf(paragraph("abcdef"))
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "abc"
        fulltext(structure, listOf(1)) shouldBeEqualTo "def"
        fulltext(structure, listOf(0, 1)) shouldBeEqualTo "abcdef"
        fulltext(structure, listOf(1, 0)) shouldBeEqualTo "defabc"
    }

    @Test
    fun `respects text-offset boundaries across multiple blocks`() {
        val structure = document(
            pages = listOf(listOf(listOf(0, 0, 1), listOf(2, 0, 2))),
            content = listOf(paragraph("abc"), paragraph("def"), paragraph("ghi"))
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo "bc\n\ndef\n\ngh"
    }

    @Test
    fun `treats equal boundaries as known empty pages`() {
        val structure = document(
            pages = listOf(listOf(listOf(0), listOf(0)), listOf(listOf(0), listOf(1)), listOf(listOf(1), listOf(1))),
            content = listOf(paragraph("visible"))
        )

        fulltext(structure, listOf(0)) shouldBeEqualTo ""
        fulltext(structure, listOf(1)) shouldBeEqualTo "visible"
        fulltext(structure, listOf(2)) shouldBeEqualTo ""
    }

    @Test
    fun `produces expected full text for 1_epub`() = assertFixtureFulltext("1_epub")

    @Test
    fun `produces expected full text for 1_advanced_epub`() = assertFixtureFulltext("1_advanced_epub")

    @Test
    fun `produces expected full text for 2_epub`() = assertFixtureFulltext("2_epub")

    @Test
    fun `produces expected full text for 2_advanced_epub`() = assertFixtureFulltext("2_advanced_epub")

    @Test
    fun `produces expected full text for 3_epub`() = assertFixtureFulltext("3_epub")

    @Test
    fun `produces expected full text for 1_html`() = assertFixtureFulltext("1_html")

    private fun assertFixtureFulltext(fixture: String) {
        val structure = JsonParser.parseString(TestFilesUtils.loadTextFile("${fixture}_structured_text.json")).asJsonObject
        val pageCount = structure.getAsJsonObject("catalog").getAsJsonArray("pages").size()
        val expected = TestFilesUtils.loadTextFile("${fixture}_fulltext.txt")

        fulltext(structure, (0 until pageCount).toList()) shouldBeEqualTo expected
    }

    private fun fulltext(structure: JsonObject, pageIndexes: List<Int>): String {
        return SDTFulltext.fulltext(structure, pageIndexes)
    }

    private fun document(pages: List<List<List<Int>>>, content: List<JsonObject>): JsonObject {
        return JsonObject().apply {
            add(
                "catalog",
                JsonObject().apply {
                    add(
                        "pages",
                        JsonArray().apply {
                            pages.forEach { range ->
                                add(
                                    JsonObject().apply {
                                        add(
                                            "contentRange",
                                            JsonArray().apply {
                                                range.forEach { boundary ->
                                                    add(JsonArray().apply { boundary.forEach { add(it) } })
                                                }
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    )
                }
            )
            add("content", JsonArray().apply { content.forEach { add(it) } })
        }
    }

    private fun list(vararg items: JsonObject): JsonObject {
        return JsonObject().apply {
            addProperty("type", "list")
            add("content", JsonArray().apply { items.forEach { add(it) } })
        }
    }

    private fun paragraph(text: String, previousPart: List<Int>? = null, nextPart: List<Int>? = null): JsonObject {
        return JsonObject().apply {
            addProperty("type", "paragraph")
            add("content", JsonArray().apply { add(JsonObject().apply { addProperty("text", text) }) })
            if (previousPart != null) {
                add("previousPart", JsonArray().apply { previousPart.forEach { add(it) } })
            }
            if (nextPart != null) {
                add("nextPart", JsonArray().apply { nextPart.forEach { add(it) } })
            }
        }
    }

    private fun listItem(text: String, previousPart: List<Int>? = null, nextPart: List<Int>? = null): JsonObject {
        return paragraph(text, previousPart, nextPart).apply { addProperty("type", "listitem") }
    }
}