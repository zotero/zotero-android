package org.zotero.android.screens.onboarding

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.BottomAppBarDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import org.zotero.android.androidx.content.pxToDp
import org.zotero.android.architecture.ui.CustomLayoutSize
import org.zotero.android.uicomponents.Drawables
import org.zotero.android.uicomponents.Strings
import org.zotero.android.uicomponents.foundation.safeStringResource

private val onboardingPages =
    listOf(
        OnboardingPage(
            taglineRes = Strings.onboarding_access_tagline,
            descriptionRes = Strings.onboarding_access_description,
            drawableRes = Drawables.onboarding_access
        ),
        OnboardingPage(
            taglineRes = Strings.onboarding_annotate_tagline,
            descriptionRes = Strings.onboarding_annotate_description,
            drawableRes = Drawables.onboarding_annotate
        ),
        OnboardingPage(
            taglineRes = Strings.onboarding_share_tagline,
            descriptionRes = Strings.onboarding_share_description,
            drawableRes = Drawables.onboarding_share
        ),
        OnboardingPage(
            taglineRes = Strings.onboarding_sync_tagline,
            descriptionRes = Strings.onboarding_sync_description,
            drawableRes = Drawables.onboarding_sync
        ),
    )

@Composable
internal fun OnboardingScreen(
    viewModel: OnboardingViewModel = hiltViewModel(),
    navigateToLogin: (String) -> Unit,
) {

    val viewState by viewModel.viewStates.observeAsState(OnboardingViewState())
    val viewEffect by viewModel.viewEffects.observeAsState()

    LaunchedEffect(key1 = viewEffect) {
        when (val consumedEffect = viewEffect?.consume()) {
            null -> Unit
            is OnboardingViewEffect.ShowLoginEffect -> {
                navigateToLogin(consumedEffect.screenArgs)
            }
        }
    }

    val whiteColor = Color.White
    val blackColor = Color.Black
    val backgroundColor = if (isSystemInDarkTheme()) blackColor else whiteColor
    val layoutType = CustomLayoutSize.calculateLayoutType()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor)
            .windowInsetsPadding(BottomAppBarDefaults.windowInsets)
            .windowInsetsPadding(TopAppBarDefaults.windowInsets)
//            .verticalScroll(rememberScrollState())

            .padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        var contentAreaModifier = Modifier.fillMaxHeight()
        if (layoutType.isTablet()) {
            contentAreaModifier =
                contentAreaModifier.width((LocalWindowInfo.current.containerSize.height / 2).pxToDp())
        }

        Column(contentAreaModifier) {
            val uriHandler = LocalUriHandler.current
            val pagerState = rememberPagerState(pageCount = { onboardingPages.size })
            HorizontalPager(
                modifier = Modifier.weight(1f),
                state = pagerState,
            ) { pageIndex ->
                val onboardingPage = onboardingPages[pageIndex]
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .layout { measurable, constraints ->
                                val side = minOf(constraints.maxWidth, constraints.maxHeight)
                                val placeable = measurable.measure(Constraints.fixed(side, side))
                                layout(side, side) { placeable.place(0, 0) }
                            },
                        painter = painterResource(onboardingPage.drawableRes),
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Column(
                        modifier = Modifier.heightIn(min = 104.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = safeStringResource(onboardingPage.taglineRes),
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleLargeEmphasized
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = safeStringResource(onboardingPage.descriptionRes),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            OnboardingButtonSection(
                pagerState = pagerState,
                uriHandler = uriHandler,
                onSignInClick = viewModel::navigateToSignIn,
                onSignUpClick = viewModel::navigateToSignUp,
            )
        }

    }

}

