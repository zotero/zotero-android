package org.zotero.android.screens.addnote.web

import org.zotero.android.database.objects.RCustomLibraryType
import org.zotero.android.sync.LibraryIdentifier
import java.net.URI

internal object ZoteroUriConverter {
    fun convert(uri: String): Pair<String, LibraryIdentifier>? {
        val path = try {
            URI(uri).path
        } catch (e: Exception) {
            null
        } ?: return null

        val components = path.split("/")
        if (components.size != 5) {
            return null
        }
        return when (components[1]) {
            "users" -> components[4] to LibraryIdentifier.custom(RCustomLibraryType.myLibrary)

            "groups" -> {
                val groupId = components[2].toIntOrNull() ?: return null
                components[4] to LibraryIdentifier.group(groupId)
            }

            else -> null
        }
    }
}