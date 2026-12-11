package org.zotero.android.screens.addnote.web

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test

class NoteEditorMessageTest {

    private val gson = Gson()

    private fun parse(json: String) = NoteEditorMessage.parse(gson, json)

    private fun messageHandler(body: String) = """{"handlerName":"messageHandler","message":$body}"""

    @Test
    fun `initialized message`() {
        parse(messageHandler("""{"action":"initialized"}""")) shouldBeEqualTo NoteEditorMessage.Initialized
    }

    @Test
    fun `editor started message`() {
        parse(messageHandler("""{"action":"readerInitialized"}""")) shouldBeEqualTo NoteEditorMessage.EditorStarted
    }

    @Test
    fun `update message carries the note html`() {
        parse(messageHandler("""{"action":"update","value":"<div data-schema-version=\"9\"><p>Hi \"there\"</p>\n</div>"}""")) shouldBeEqualTo
                NoteEditorMessage.Update(value = "<div data-schema-version=\"9\"><p>Hi \"there\"</p>\n</div>")
    }

    @Test
    fun `update message with null value is what forceSave answers when nothing changed`() {
        parse(messageHandler("""{"action":"update","value":null}""")) shouldBeEqualTo NoteEditorMessage.Update(value = null)
    }

    @Test
    fun `update message without a value`() {
        parse(messageHandler("""{"action":"update"}""")) shouldBeEqualTo NoteEditorMessage.Update(value = null)
    }

    @Test
    fun `empty note is an empty string and not null`() {
        parse(messageHandler("""{"action":"update","value":""}""")) shouldBeEqualTo NoteEditorMessage.Update(value = "")
    }

    @Test
    fun `log message`() {
        parse("""{"handlerName":"logHandler","message":"Notify subscription: abc"}""") shouldBeEqualTo
                NoteEditorMessage.Log(text = "Notify subscription: abc")
    }

    @Test
    fun `subscribe message for an image`() {
        parse(messageHandler("""{"action":"subscribe","subscription":{"id":"ABCD1234","type":"image","data":{"attachmentKey":"ABCD1234"}}}""")) shouldBeEqualTo
                NoteEditorMessage.Subscribe(id = "ABCD1234", type = "image", attachmentKey = "ABCD1234")
    }

    @Test
    fun `subscribe message without attachment data`() {
        parse(messageHandler("""{"action":"subscribe","subscription":{"id":"x","type":"image"}}""")) shouldBeEqualTo
                NoteEditorMessage.Subscribe(id = "x", type = "image", attachmentKey = null)
    }

    @Test
    fun `subscribe message without a subscription is unknown`() {
        parse(messageHandler("""{"action":"subscribe"}""")) shouldBeEqualTo NoteEditorMessage.Unknown(action = "subscribe")
    }

    @Test
    fun `unsubscribe message`() {
        parse(messageHandler("""{"action":"unsubscribe","id":"ABCD1234","type":"image"}""")) shouldBeEqualTo
                NoteEditorMessage.Unsubscribe(id = "ABCD1234")
    }

    @Test
    fun `import images message skips malformed entries`() {
        parse(messageHandler("""{"action":"importImages","images":[{"nodeID":"n1","src":"data:image/png;base64,AAAA"},{"nodeID":"n2"},"x",{"src":"s"}]}""")) shouldBeEqualTo
                NoteEditorMessage.ImportImages(
                    images = listOf(NoteEditorMessage.ImportImages.ImageToImport(nodeId = "n1", src = "data:image/png;base64,AAAA"))
                )
    }

    @Test
    fun `import images message without images is unknown`() {
        parse(messageHandler("""{"action":"importImages"}""")) shouldBeEqualTo NoteEditorMessage.Unknown(action = "importImages")
    }

    @Test
    fun `open url message`() {
        parse(messageHandler("""{"action":"openURL","url":"https://www.zotero.org"}""")) shouldBeEqualTo
                NoteEditorMessage.OpenUrl(url = "https://www.zotero.org")
    }

    @Test
    fun `open annotation message`() {
        val position = JsonParser.parseString("""{"pageIndex":3,"rects":[[10.5,20,30.25,40]]}""").asJsonObject
        parse(messageHandler("""{"action":"openAnnotation","attachmentURI":"http://zotero.org/users/1/items/ABCD1234","position":{"pageIndex":3,"rects":[[10.5,20,30.25,40]]}}""")) shouldBeEqualTo
                NoteEditorMessage.OpenAnnotation(attachmentUri = "http://zotero.org/users/1/items/ABCD1234", position = position)
    }

    @Test
    fun `open annotation message without a position is unknown`() {
        parse(messageHandler("""{"action":"openAnnotation","attachmentURI":"http://zotero.org/users/1/items/ABCD1234"}""")) shouldBeEqualTo
                NoteEditorMessage.Unknown(action = "openAnnotation")
    }

    @Test
    fun `open citation page message uses the first citation item and uri`() {
        parse(messageHandler("""{"action":"openCitationPage","citation":{"citationItems":[{"uris":["http://zotero.org/users/1/items/AAAA1111","http://zotero.org/users/1/items/BBBB2222"],"locator":"12"},{"uris":["x"]}]}}""")) shouldBeEqualTo
                NoteEditorMessage.OpenCitationPage(CitationReference(uri = "http://zotero.org/users/1/items/AAAA1111", locator = "12"))
    }

    @Test
    fun `show citation item message without a locator`() {
        parse(messageHandler("""{"action":"showCitationItem","citation":{"citationItems":[{"uris":["http://zotero.org/groups/5/items/AAAA1111"]}]}}""")) shouldBeEqualTo
                NoteEditorMessage.ShowCitationItem(CitationReference(uri = "http://zotero.org/groups/5/items/AAAA1111", locator = null))
    }

    @Test
    fun `citation without items or uris is unknown`() {
        parse(messageHandler("""{"action":"showCitationItem","citation":{"citationItems":[]}}""")) shouldBeEqualTo
                NoteEditorMessage.Unknown(action = "showCitationItem")
        parse(messageHandler("""{"action":"openCitationPage","citation":{"citationItems":[{"uris":[]}]}}""")) shouldBeEqualTo
                NoteEditorMessage.Unknown(action = "openCitationPage")
    }

    @Test
    fun `actions that are not handled are reported as unknown`() {
        parse(messageHandler("""{"action":"showNote"}""")) shouldBeEqualTo NoteEditorMessage.Unknown(action = "showNote")
    }

    @Test
    fun `message without an action is unknown`() {
        parse(messageHandler("""{"value":"x"}""")) shouldBeEqualTo NoteEditorMessage.Unknown(action = null)
    }

    @Test
    fun `unknown handler`() {
        parse("""{"handlerName":"somethingElse","message":{"action":"update","value":"x"}}""") shouldBeEqualTo
                NoteEditorMessage.Unknown(action = null)
    }

    @Test
    fun `message that is not an object does not crash`() {
        parse(messageHandler(""""initialized"""")) shouldBeEqualTo NoteEditorMessage.Unknown(action = null)
    }

    @Test
    fun `malformed json does not crash`() {
        parse("not json") shouldBeEqualTo NoteEditorMessage.Unknown(action = null)
        parse("") shouldBeEqualTo NoteEditorMessage.Unknown(action = null)
        parse("""{"message":{"action":"initialized"}}""") shouldBeEqualTo NoteEditorMessage.Unknown(action = null)
    }
}