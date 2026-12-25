package org.zotero.android.screens.reader.readaloud

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import org.zotero.android.screens.reader.readaloud.voiceselection.ReadAloudVoiceSelectionState
import org.zotero.android.screens.reader.readaloud.voiceselection.ReadAloudVoiceSelectionViewEffect
import org.zotero.android.screens.reader.readaloud.voiceselection.ReadAloudVoiceSelectionViewModel
import org.zotero.android.uicomponents.CustomScaffoldM3
import org.zotero.android.uicomponents.Strings
import org.zotero.android.uicomponents.themem3.AppThemeM3

@Composable
internal fun ReadAloudVoicePickerScreen(
    onBack: () -> Unit,
    navigateToLanguagePicker: () -> Unit,
    viewModel: ReadAloudVoiceSelectionViewModel = hiltViewModel(),
) {
    viewModel.init()
    val viewState by viewModel.viewStates.observeAsState(ReadAloudVoiceSelectionState())
    val viewEffect by viewModel.viewEffects.observeAsState()

    BackHandler(onBack = viewModel::onDone)
    AppThemeM3(darkTheme = isSystemInDarkTheme()) {
        LaunchedEffect(key1 = viewEffect) {
            when (viewEffect?.consume()) {
                null -> Unit
                is ReadAloudVoiceSelectionViewEffect.OnBack -> onBack()
                is ReadAloudVoiceSelectionViewEffect.ShowLanguagePicker -> navigateToLanguagePicker()
            }
        }
        CustomScaffoldM3(
            topBar = {
                VoicePickerTopBar(onClose = viewModel::onDone)
            },
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                VoiceTypeToggle(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    selected = viewState.type,
                    onSelected = viewModel::onTypeSelected,
                )
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    if (viewState.canShowLanguage) {
                        item {
                            LanguageRow(state = viewState, onClick = viewModel::onLanguageClicked)
                        }
                    }
                    if (viewState.currentRegions.size > 1) {
                        regionSection(viewState, viewModel::onRegionSelected)
                    }
                    voiceListSection(
                        state = viewState,
                        onVoiceSelected = viewModel::onVoiceSelected,
                        onRetry = viewModel::loadVoices,
                    )
                }
            }
        }
    }
}

@Composable
private fun VoicePickerTopBar(onClose: () -> Unit) {
    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer
        ),
        title = {
            Text(
                text = stringResource(Strings.speech_voice),
                style = MaterialTheme.typography.titleMedium,
            )
        },
        actions = {
            TextButton(onClick = onClose) {
                Text(text = stringResource(Strings.close))
            }
        },
    )
}