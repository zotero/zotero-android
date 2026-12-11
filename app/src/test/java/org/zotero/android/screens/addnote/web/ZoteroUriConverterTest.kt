package org.zotero.android.screens.addnote.web

import org.amshove.kluent.shouldBeEqualTo
import org.junit.Test
import org.zotero.android.database.objects.RCustomLibraryType
import org.zotero.android.sync.LibraryIdentifier

class ZoteroUriConverterTest {

    @Test
    fun `user item uri is an item of my library`() {
        ZoteroUriConverter.convert("http://zotero.org/users/123456/items/ABCD1234") shouldBeEqualTo
                ("ABCD1234" to LibraryIdentifier.custom(RCustomLibraryType.myLibrary))
    }

    @Test
    fun `local user item uri`() {
        ZoteroUriConverter.convert("http://zotero.org/users/local/AbCdEfGh/items/ABCD1234") shouldBeEqualTo null
        ZoteroUriConverter.convert("http://zotero.org/users/local/items/ABCD1234") shouldBeEqualTo
                ("ABCD1234" to LibraryIdentifier.custom(RCustomLibraryType.myLibrary))
    }

    @Test
    fun `group item uri`() {
        ZoteroUriConverter.convert("http://zotero.org/groups/987/items/WXYZ9876") shouldBeEqualTo
                ("WXYZ9876" to LibraryIdentifier.group(987))
    }

    @Test
    fun `https and a trailing query are fine`() {
        ZoteroUriConverter.convert("https://zotero.org/groups/987/items/WXYZ9876?x=1") shouldBeEqualTo
                ("WXYZ9876" to LibraryIdentifier.group(987))
    }

    @Test
    fun `group id has to be a number`() {
        ZoteroUriConverter.convert("http://zotero.org/groups/abc/items/WXYZ9876") shouldBeEqualTo null
    }

    @Test
    fun `other kinds of uris are rejected`() {
        ZoteroUriConverter.convert("http://zotero.org/other/1/items/ABCD1234") shouldBeEqualTo null
        ZoteroUriConverter.convert("http://zotero.org/users/1/items") shouldBeEqualTo null
        ZoteroUriConverter.convert("https://www.zotero.org") shouldBeEqualTo null
        ZoteroUriConverter.convert("not a uri at all") shouldBeEqualTo null
        ZoteroUriConverter.convert("") shouldBeEqualTo null
    }
}