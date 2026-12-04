package org.zotero.android.screens.addnote.web

internal data class EmbeddedImageSource(val mimeType: String, val base64Data: String) {

    fun toDataUrl(): String {
        return "data:$mimeType;base64,$base64Data"
    }

    companion object {
        private const val DATA_PREFIX = "data:"
        private const val BASE64_MARKER = "base64,"

        fun parse(src: String): EmbeddedImageSource? {
            if (!src.startsWith(DATA_PREFIX)) {
                return null
            }
            val mimeEnd = src.indexOf(';')
            if (mimeEnd <= DATA_PREFIX.length) {
                return null
            }
            val mimeType = src.substring(DATA_PREFIX.length, mimeEnd)
            if (!mimeType.startsWith("image/")) {
                return null
            }
            val dataStart = src.indexOf(BASE64_MARKER, startIndex = mimeEnd)
            if (dataStart == -1) {
                return null
            }
            val base64Data = src.substring(dataStart + BASE64_MARKER.length)
            if (base64Data.isEmpty()) {
                return null
            }
            return EmbeddedImageSource(mimeType = mimeType, base64Data = base64Data)
        }
    }
}