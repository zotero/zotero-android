
package org.zotero.android.architecture.navigation.tablet

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import org.zotero.android.architecture.EventBusConstants.FileWasSelected.CallPoint
import org.zotero.android.architecture.ScreenArguments
import org.zotero.android.architecture.navigation.CommonScreenDestinations
import org.zotero.android.architecture.navigation.ZoteroNavigation
import org.zotero.android.architecture.navigation.allItemsScreen
import org.zotero.android.architecture.navigation.dialogDynamicHeight
import org.zotero.android.architecture.navigation.dialogFixedMaxHeight
import org.zotero.android.architecture.navigation.imageViewerScreen
import org.zotero.android.architecture.navigation.itemDetailsScreen
import org.zotero.android.architecture.navigation.loadingScreen
import org.zotero.android.architecture.navigation.phone.ARG_ADD_BY_IDENTIFIER
import org.zotero.android.architecture.navigation.toImageViewerScreen
import org.zotero.android.architecture.navigation.toItemDetails
import org.zotero.android.architecture.navigation.toVideoPlayerScreen
import org.zotero.android.architecture.navigation.videoPlayerScreen
import org.zotero.android.screens.addbyidentifier.ui.AddByIdentifierScreen
import org.zotero.android.screens.citation.singlecitation.SingleCitationScreen
import org.zotero.android.screens.citbibexport.CitBibExportNavigation
import org.zotero.android.screens.collectionpicker.CollectionPickerScreen
import org.zotero.android.screens.creatoredit.CreatorEditNavigation
import org.zotero.android.screens.scanbarcode.ui.ScanBarcodeScreen
import org.zotero.android.screens.sortpicker.SortPickerNavigation
import org.zotero.android.screens.tagpicker.TagPickerScreen
import org.zotero.android.uicomponents.navigation.ZoteroNavHost
import org.zotero.android.uicomponents.singlepicker.SinglePickerScreen
import java.io.File

@Composable
internal fun TabletRightPaneNavigation(
    onPickFile: (callPoint: CallPoint) -> Unit,
    onOpenFile: (file: File, mimeType: String) -> Unit,
    onShowPdf: (String, String) -> Unit,
    onShowHtmlOrEpub: (String, String) -> Unit,
    onExportHtml: (file: File) -> Unit,
    toAddOrEditNote: (String) -> Unit,
    toZoteroWebViewScreen: (String) -> Unit,
    navigateToRetrieveMetadata: (params: String) -> Unit,
    onOpenWebpage: (url: String) -> Unit,
    navController: NavHostController,
    navigation: ZoteroNavigation,
) {
    LaunchedEffect(Unit) {
        val itemDetailsArgs = ScreenArguments.pendingItemDetailsArgs ?: return@LaunchedEffect
        ScreenArguments.pendingItemDetailsArgs = null
        navigation.toItemDetails(itemDetailsArgs)
    }

    ZoteroNavHost(
        navController = navController,
        startDestination = CommonScreenDestinations.ALL_ITEMS,
    ) {
        loadingScreen()
        allItemsScreen(
            onPickFile = { onPickFile(CallPoint.AllItems) },
            onOpenFile = onOpenFile,
            onOpenWebpage = onOpenWebpage,
            navigateToCollectionsScreen = {},//no-op
            navigateToItemDetails = navigation::toItemDetails,
            navigateToAddOrEditNote = toAddOrEditNote,
            navigateToSinglePicker = navigation::toSinglePickerDialog,
            navigateToAllItemsSort = navigation::toAllItemsSortDialog,
            navigateToAddByIdentifier = navigation::toAddByIdentifierDialog,
            navigateToVideoPlayerScreen = navigation::toVideoPlayerScreen,
            navigateToImageViewerScreen = navigation::toImageViewerScreen,
            navigateToZoterWebViewScreen = toZoteroWebViewScreen,
            navigateToTagFilter = { },
            navigateToCollectionPicker = navigation::toCollectionPickerDialog,
            navigateToScanBarcode = navigation::toScanBarcodeDialog,
            navigateToRetrieveMetadata = navigateToRetrieveMetadata,
            navigateToSingleCitation = navigation::toSingleCitationDialog,
            navigateToCitationBibliographyExport = navigation::toCitBibExportNavigation,
            onShowPdf = onShowPdf,
            onShowHtmlOrEpub = onShowHtmlOrEpub,
            isTablet = true,
        )
        itemDetailsScreen(
            navigateToCreatorEdit = navigation::toCreatorEditDialog,
            navigateToTagPicker = navigation::toTagPickerDialog,
            navigateToSinglePicker = navigation::toSinglePickerDialog,
            navigateToAddOrEditNote = toAddOrEditNote,
            navigateToVideoPlayerScreen = navigation::toVideoPlayerScreen,
            navigateToImageViewerScreen = navigation::toImageViewerScreen,
            navigateToZoterWebViewScreen = toZoteroWebViewScreen,
            onBack = navigation::onBack,
            onOpenFile = onOpenFile,
            onOpenWebpage = onOpenWebpage,
            onPickFile = { onPickFile(CallPoint.ItemDetails) },
            onShowPdf = onShowPdf,
            onShowHtmlOrEpub = onShowHtmlOrEpub,
        )
        videoPlayerScreen()
        imageViewerScreen(onBack = navigation::onBack)
        dialogDynamicHeight(
            route = TabletRightPaneDestinations.TAG_PICKER_DIALOG,
        ) {
            TagPickerScreen(onBack = { navController.popBackStack() })
        }

        dialogDynamicHeight(
            route = TabletRightPaneDestinations.COLLECTION_PICKER_DIALOG,
        ) {
            CollectionPickerScreen(onBack = { navController.popBackStack() })
        }

        dialogFixedMaxHeight(
            route = TabletRightPaneDestinations.ALL_ITEMS_SORT_DIALOG,
        ) {
            SortPickerNavigation()
        }
        dialogFixedMaxHeight(
            route = TabletRightPaneDestinations.CREATOR_EDIT_DIALOG,
        ) {
            CreatorEditNavigation()
        }
        dialogDynamicHeight(
            route = TabletRightPaneDestinations.SINGLE_PICKER_DIALOG,
        ) {
            SinglePickerScreen(
                onCloseClicked = { navController.popBackStack() }
            )
        }

        dialogFixedMaxHeight(
            route = "${TabletRightPaneDestinations.ADD_BY_IDENTIFIER_DIALOG}/{$ARG_ADD_BY_IDENTIFIER}",
            arguments = listOf(
                navArgument(ARG_ADD_BY_IDENTIFIER) { type = NavType.StringType },
            ),
        ) {
            AddByIdentifierScreen(
                onClose = {
                    navController.popBackStack()
                },
            )
        }

        dialogFixedMaxHeight(
            route = TabletRightPaneDestinations.SCAN_BARCODE_DIALOG,
            arguments = listOf(),
        ) {
            ScanBarcodeScreen(
                onClose = {
                    navController.popBackStack()
                },
            )
        }
        dialogDynamicHeight(
            route = TabletRightPaneDestinations.SINGLE_CITATION_PICKER_DIALOG,
        ) {
            SingleCitationScreen(onBack = { navController.popBackStack() })
        }

        dialogDynamicHeight(
            route = TabletRightPaneDestinations.CIT_BIB_EXPORT_NAVIGATION,
        ) {
            CitBibExportNavigation(onExportHtml = onExportHtml)
        }
    }
}

private object TabletRightPaneDestinations {
    const val ALL_ITEMS_SORT_DIALOG = "allItemsSortDialog"
    const val CREATOR_EDIT_DIALOG = "creatorEditDialog"
    const val SINGLE_PICKER_DIALOG = "singlePickerDialog"
    const val ADD_BY_IDENTIFIER_DIALOG = "addByIdentifierDialog"
    const val TAG_PICKER_DIALOG = "tagPickerDialog"
    const val COLLECTION_PICKER_DIALOG = "collectionPickerDialog"
    const val SCAN_BARCODE_DIALOG = "scanBarcodeDialog"
    const val SINGLE_CITATION_PICKER_DIALOG = "singleCitationPickerDialog"
    const val CIT_BIB_EXPORT_NAVIGATION ="citBibExportNavigation"

}

private fun ZoteroNavigation.toAllItemsSortDialog() {
    navController.navigate(TabletRightPaneDestinations.ALL_ITEMS_SORT_DIALOG)
}

private fun ZoteroNavigation.toCreatorEditDialog() {
    navController.navigate(TabletRightPaneDestinations.CREATOR_EDIT_DIALOG)
}

private fun ZoteroNavigation.toTagPickerDialog() {
    navController.navigate(TabletRightPaneDestinations.TAG_PICKER_DIALOG)
}

private fun ZoteroNavigation.toSinglePickerDialog() {
    navController.navigate(TabletRightPaneDestinations.SINGLE_PICKER_DIALOG)
}

private fun ZoteroNavigation.toAddByIdentifierDialog(params: String) {
    navController.navigate("${TabletRightPaneDestinations.ADD_BY_IDENTIFIER_DIALOG}/$params")
}

private fun ZoteroNavigation.toCollectionPickerDialog() {
    navController.navigate(TabletRightPaneDestinations.COLLECTION_PICKER_DIALOG)
}

private fun ZoteroNavigation.toScanBarcodeDialog() {
    navController.navigate(TabletRightPaneDestinations.SCAN_BARCODE_DIALOG)
}

private fun ZoteroNavigation.toSingleCitationDialog() {
    navController.navigate(TabletRightPaneDestinations.SINGLE_CITATION_PICKER_DIALOG)
}

private fun ZoteroNavigation.toCitBibExportNavigation() {
    navController.navigate(TabletRightPaneDestinations.CIT_BIB_EXPORT_NAVIGATION)
}