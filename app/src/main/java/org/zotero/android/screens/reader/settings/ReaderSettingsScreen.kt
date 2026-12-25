package org.zotero.android.screens.reader.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import org.zotero.android.screens.reader.settings.data.ReaderSettingsArgs
import org.zotero.android.uicomponents.themem3.AppThemeM3

@Composable
internal fun ReaderSettingsScreen(
    args: ReaderSettingsArgs,
    onBack: () -> Unit,
    viewModelKey: String? = null,
    contentModifier: Modifier = Modifier,
    viewModel: ReaderSettingsViewModel = hiltViewModel(key = viewModelKey),
) {
    val applyParamsAndBack: () -> Unit = {
        viewModel.applyChangesImmediately()
        onBack()
    }

    BackHandler(onBack = {
        applyParamsAndBack()
    })
    LaunchedEffect(Unit) {
        viewModel.init(args = args)
    }

    viewModel.setOsTheme(isDark = isSystemInDarkTheme())
    val viewState by viewModel.viewStates.observeAsState(ReaderSettingsViewState())
    AppThemeM3(
        darkTheme = viewState.isDark,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .then(contentModifier)
        ) {
            ReaderSettingsTopBar(
                onDone = applyParamsAndBack,
                onSave = applyParamsAndBack,
            )
            ReaderSettingsTable(viewState, viewModel)
        }
    }
}
