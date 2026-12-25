package org.zotero.android.screens.reader.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import org.zotero.android.screens.reader.ReaderViewModel
import org.zotero.android.screens.reader.ReaderViewState
import java.util.UUID

@Composable
internal fun ReaderSettingsView(
    viewState: ReaderViewState,
    viewModel: ReaderViewModel
) {
    val args = viewState.readerSettingsArgs ?: return
    val viewModelKey = remember { UUID.randomUUID().toString() }
    val settingsViewModel: ReaderSettingsViewModel = hiltViewModel(key = viewModelKey)
    val visibleState = remember { MutableTransitionState(false).apply { targetState = true } }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val panelMaxHeight = (maxHeight * 0.45f).coerceAtLeast(280.dp).coerceAtMost(maxHeight * 0.8f)
        val panelShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures {
                        settingsViewModel.applyChangesImmediately()
                        viewModel.hideSettingsView()
                    }
                }
        )
        AnimatedVisibility(
            modifier = Modifier.align(Alignment.BottomCenter),
            visibleState = visibleState,
            enter = slideInVertically(tween()) { it },
            exit = ExitTransition.None,
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = panelMaxHeight)
                    .shadow(8.dp, panelShape)
                    .clip(panelShape)
                    .pointerInput(Unit) {
                        detectTapGestures { }
                    }
            ) {
                ReaderSettingsScreen(
                    args = args,
                    viewModelKey = viewModelKey,
                    onBack = viewModel::hideSettingsView,
                    contentModifier = Modifier.navigationBarsPadding(),
                )
            }
        }
    }
}