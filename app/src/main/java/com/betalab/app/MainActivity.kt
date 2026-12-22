package com.betalab.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessibilityNew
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
                    icon = { Icon(Icons.Rounded.AccessibilityNew, contentDescription = "הדמיה") },
                    label = { Text("הדמיה") },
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
                    selectedRouteId = selectedRoute?.id,
                    onSelectAndOpenRoute = { id ->
                        vm.selectRoute(id)
                        currentTab = 1
                    },
                    onAddRoute = { name, location, grade, angle, date, status, notes, img, vid, flashAllHolds ->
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
                            flashAllHoldsMode = flashAllHolds
                        ) { _, hasImage ->
                            if (hasImage) {
                                currentTab = 1
                            }
                        }
                    },
                    onDeleteRoute = vm::deleteRoute
                )
                1 -> SimulationScreen(
                    route = selectedRoute,
                    profile = db.profile,
                    detectionState = detectionState,
                    loadWallBitmap = vm::loadWallBitmap,
                    onAddHoldSmart = vm::addHoldSmart,
                    onUpdateHold = vm::updateHold,
                    onDeleteHold = vm::deleteHold,
                    onUpdatePoseFrame = vm::updatePoseFrame,
                    onAddPoseFrame = vm::addPoseFrame,
                    onDeletePoseFrame = vm::deletePoseFrame,
                    onUpdateMannequinScale = vm::updateMannequinScale,
                    onRecalibrateMannequin = vm::recalibrateMannequinToWall,
                    onAttachImage = { routeId, uri -> vm.attachImageToRoute(routeId, uri, autoScan = true) },
                    onAttachVideo = vm::attachVideoToRoute,
                    onScanRoutes = vm::scanRoutesInImage,
                    onScanWallFeatures = vm::scanWallFeaturesInImage,
                    onScanFlashAllHolds = vm::scanAllHoldsFlashMode,
                    onDetectFeatureAtPointForPicker = vm::detectSingleFeatureForPicker,
                    onApplyDetectedCandidate = vm::applyDetectedCandidate,
                    onApplySelectedFeatures = vm::applySelectedFeatures,
                    onApplyFlashSelectedHolds = vm::applyFlashSelectedHolds,
                    onDismissDetectionPicker = vm::dismissDetectionPicker,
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
