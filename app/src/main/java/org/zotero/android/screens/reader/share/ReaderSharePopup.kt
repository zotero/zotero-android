package org.zotero.android.screens.reader.share

import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import org.zotero.android.uicomponents.Drawables
import org.zotero.android.uicomponents.Strings
import org.zotero.android.uicomponents.foundation.safeStringResource

@Composable
internal fun ReaderSharePopup(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onExportPdf: () -> Unit,
    onExportAnnotatedPdf: () -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        ReaderShareMenuItem(
            text = safeStringResource(id = Strings.pdf_export_export),
            onClick = onExportPdf,
        )
        ReaderShareMenuItem(
            text = safeStringResource(id = Strings.pdf_export_export_annotated),
            onClick = onExportAnnotatedPdf,
        )
    }
}

@Composable
private fun ReaderShareMenuItem(
    text: String,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(text = text) },
        onClick = onClick,
        trailingIcon = {
            Icon(
                modifier = Modifier.size(20.dp),
                painter = painterResource(Drawables.share_24),
                contentDescription = null,
            )
        },
    )
}