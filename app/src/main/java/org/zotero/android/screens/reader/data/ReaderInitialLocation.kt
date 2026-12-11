package org.zotero.android.screens.reader.data

import com.google.gson.JsonObject

data class ReaderInitialLocation(
    val pageIndex: Int? = null,
    val pageLabel: String? = null,
    val position: JsonObject? = null,
)