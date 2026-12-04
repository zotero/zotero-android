package org.zotero.android.screens.addnote.web

import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test

class EmbeddedImageSourceTest {

    @Test
    fun `png data url`() {
        EmbeddedImageSource.parse("data:image/png;base64,iVBORw0KGgo=") shouldBeEqualTo
                EmbeddedImageSource(mimeType = "image/png", base64Data = "iVBORw0KGgo=")
    }

    @Test
    fun `jpeg data url keeps all of the data including slashes and plus signs`() {
        EmbeddedImageSource.parse("data:image/jpeg;base64,/9j/4AAQ+SkZJRg==") shouldBeEqualTo
                EmbeddedImageSource(mimeType = "image/jpeg", base64Data = "/9j/4AAQ+SkZJRg==")
    }

    @Test
    fun `parameters between the mime type and the data are skipped`() {
        EmbeddedImageSource.parse("data:image/svg+xml;charset=utf-8;base64,PHN2Zz48L3N2Zz4=") shouldBeEqualTo
                EmbeddedImageSource(mimeType = "image/svg+xml", base64Data = "PHN2Zz48L3N2Zz4=")
    }

    @Test
    fun `data url is created again from its parts`() {
        EmbeddedImageSource(mimeType = "image/gif", base64Data = "R0lGOD").toDataUrl() shouldBeEqualTo "data:image/gif;base64,R0lGOD"
    }

    @Test
    fun `things that are not base64 image data urls are rejected`() {
        EmbeddedImageSource.parse("https://example.com/image.png") shouldBeEqualTo null
        EmbeddedImageSource.parse("data:text/html;base64,PGh0bWw+") shouldBeEqualTo null
        EmbeddedImageSource.parse("data:image/png,rawdata") shouldBeEqualTo null
        EmbeddedImageSource.parse("data:image/png;base64,") shouldBeEqualTo null
        EmbeddedImageSource.parse("data:;base64,AAAA") shouldBeEqualTo null
        EmbeddedImageSource.parse("") shouldBeEqualTo null
    }
}