package com.betalab.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel
import com.betalab.app.ui.screens.ProfileScreen
import com.betalab.app.ui.screens.RoutesScreen
import com.betalab.app.ui.screens.SimulationScreen
import com.betalab.app.ui.theme.AccentOrange
import com.betalab.app.ui.theme.BetaLabTheme
import com.betalab.app.ui.theme.BgDark
import com.betalab.app.ui.theme.SurfaceDark
import com.betalab.app.viewmodel.BetaLabViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            BetaLabTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    BetaLabApp()
                }
            }
        }
    }
}

@Composable
fun BetaLabApp(vm: BetaLabViewModel = viewModel()) {
    val db by vm.db.collectAsState()
    val selectedRouteId by vm.selectedRouteId.collectAsState()
    val detectionState by vm.detectionState.collectAsState()
    var currentTab by remember { mutableIntStateOf(0) }

    val selectedRoute = remember(db.routes, selectedRouteId) {
        db.routes.firstOrNull { it.id == selectedRouteId } ?: db.routes.firstOrNull()
    }

    Scaffold(
        containerColor = BgDark,
        bottomBar = {
            NavigationBar(containerColor = SurfaceDark) {
                NavigationBarItem(
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Icon(Icons.Rounded.Terrain, contentDescription = "מסלולים") },
                    label = { Text("מסלולים") },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = AccentOrange, selectedTextColor = AccentOrange)
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = { currentTab = 1 },
                    icon = { Icon(Icons.Rounded.Layers, contentDescription = "המסלול") },
                    label = { Text("המסלול") },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = AccentOrange, selectedTextColor = AccentOrange)
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = { currentTab = 2 },
                    icon = { Icon(Icons.Rounded.Person, contentDescription = "פרופיל") },
                    label = { Text("פרופיל") },
                    colors = NavigationBarItemDefaults.colors(selectedIconColor = AccentOrange, selectedTextColor = AccentOrange)
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (currentTab) {
                0 -> RoutesScreen(
                    routes = db.routes,
                    savedWalls = db.savedWalls,
                    selectedRouteId = selectedRoute?.id,
                    loadPreviewBitmap = vm::loadPreviewBitmap,
                    onSelectAndOpenRoute = { id ->
                        vm.selectRoute(id)
                        currentTab = 1
                    },
                    onAddRoute = { name, location, grade, angle, date, status, notes, img, vid, imgEdit, flashAllHolds ->
                        vm.addRoute(
                            name = name,
                            location = location,
                            grade = grade,
                            wallAngleDeg = angle,
                            date = date,
                            status = status,
                            notes = notes,
                            pickedImageUri = img,
                            pickedVideoUri = vid,
                            imageEdit = imgEdit,
                            flashAllHoldsMode = flashAllHolds
                        ) { _, hasImage ->
                            if (hasImage) {
                                currentTab = 1
                            }
                        }
                    },
                    onCreateRouteFromWall = { wallId, name, grade, date, status, notes ->
                        vm.createRouteFromSavedWall(wallId, name, grade, date, status, notes) {
                            currentTab = 1
                        }
                    },
                    onDeleteSavedWall = vm::deleteSavedWall,
                    onDeleteRoute = vm::deleteRoute
                )
                1 -> SimulationScreen(
                    route = selectedRoute,
                    detectionState = detectionState,
                    loadWallBitmap = vm::loadWallBitmap,
                    loadPreviewBitmap = vm::loadPreviewBitmap,
                    onAddHoldSmart = vm::addHoldSmart,
                    onAddRingHold = vm::addRingHold,
                    onAddPolygonFeature = vm::addPolygonFeature,
                    onSaveRouteAsWall = vm::saveRouteAsWall,
                    onUpdateHold = vm::updateHold,
                    onDeleteHold = vm::deleteHold,
                    onDeleteHolds = vm::deleteHolds,
                    onAttachImage = { routeId, uri, edit -> vm.attachImageToRoute(routeId, uri, edit = edit, autoScan = true) },
                    onCropExistingImage = vm::cropExistingRouteImage,
                    onAttachVideo = vm::attachVideoToRoute,
                    onScanRoutes = vm::scanRoutesInImage,
                    onScanWallFeatures = vm::scanWallFeaturesInImage,
                    onScanFlashAllHolds = vm::scanAllHoldsFlashMode,
                    onDetectPointDuringSelection = vm::detectPointDuringSelection,
                    onApplyDetectedCandidate = vm::applyDetectedCandidate,
                    onApplySelectedFeatures = vm::applySelectedFeatures,
                    onApplyFlashSelectedHolds = vm::applyFlashSelectedHolds,
                    onDismissSelectionMode = vm::dismissSelectionMode,
                    onExtractVideoFrame = vm::extractVideoFrameAsBackground
                )
                2 -> {
                    val jsonExport = remember(db) { vm.exportJsonString() }
                    ProfileScreen(
                        profile = db.profile,
                        routes = db.routes,
                        jsonExport = jsonExport,
                        onUpdateProfile = vm::updateProfile,
                        onImportJson = vm::importJsonBackup,
                        onResetDemoData = vm::resetDemoData
                    )
                }
            }
        }
    }
}
