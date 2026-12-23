package com.betalab.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.betalab.app.model.ClimbingRoute
import com.betalab.app.model.GradeOptions
import com.betalab.app.model.ImageEditParams
import com.betalab.app.model.RouteStatus
import com.betalab.app.model.SavedWall
import com.betalab.app.ui.components.ImageCropDialog
import com.betalab.app.ui.components.drawDefaultClimbingWall
import com.betalab.app.ui.components.drawSculptedHold
import com.betalab.app.ui.theme.*
import java.time.LocalDate

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutesScreen(
    routes: List<ClimbingRoute>,
    savedWalls: List<SavedWall>,
    selectedRouteId: String?,
    loadPreviewBitmap: (Uri) -> Bitmap?,
    onSelectAndOpenRoute: (String) -> Unit,
    onAddRoute: (
        name: String,
        location: String,
        grade: String,
        wallAngleDeg: Int,
        date: String,
        status: RouteStatus,
        notes: String,
        imageUri: Uri?,
        videoUri: Uri?,
        imageEdit: ImageEditParams,
        flashAllHoldsMode: Boolean
    ) -> Unit,
    onCreateRouteFromWall: (
        wallId: String,
        name: String,
        grade: String,
        date: String,
        status: RouteStatus,
        notes: String
    ) -> Unit,
    onDeleteSavedWall: (String) -> Unit,
    onDeleteRoute: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf<RouteStatus?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var routePendingDelete by remember { mutableStateOf<ClimbingRoute?>(null) }

    val filtered = remember(routes, searchQuery, statusFilter) {
        routes.filter { route ->
            val matchesQuery = searchQuery.isBlank() ||
                route.name.contains(searchQuery, ignoreCase = true) ||
                route.location.contains(searchQuery, ignoreCase = true) ||
                route.grade.contains(searchQuery, ignoreCase = true)
            val matchesStatus = statusFilter == null || route.status == statusFilter
            matchesQuery && matchesStatus
        }
    }

    Scaffold(
        containerColor = BgDark,
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = AccentOrange,
                contentColor = Color(0xFF1A0D06),
                icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                text = { Text("מסלול חדש", fontWeight = FontWeight.Bold) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "BetaLab",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = TextPrimary
                    )
                    Text(
                        "יומן מסלולי טיפוס וניתוח Beta",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SurfaceElevated
                ) {
                    Text(
                        text = "${routes.size} מסלולים",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        color = AccentOrange,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("חיפוש לפי שם, מכון או דירוג (למשל V5)...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentOrange,
                    unfocusedBorderColor = BorderSubtle,
                    focusedContainerColor = SurfaceDark,
                    unfocusedContainerColor = SurfaceDark
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = statusFilter == null,
                    onClick = { statusFilter = null },
                    label = { Text("הכל") }
                )
                RouteStatus.entries.forEach { st ->
                    FilterChip(
                        selected = statusFilter == st,
                        onClick = { statusFilter = if (statusFilter == st) null else st },
                        label = { Text(st.labelHe) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "לא נמצאו מסלולים תואמים. לחץ על + להוספת מסלול.",
                        color = TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(filtered, key = { it.id }) { route ->
                        RouteCard(
                            route = route,
                            isSelected = route.id == selectedRouteId,
                            onClick = { onSelectAndOpenRoute(route.id) },
                            onDelete = { routePendingDelete = route }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddRouteDialog(
            savedWalls = savedWalls,
            loadPreviewBitmap = loadPreviewBitmap,
            onDismiss = { showAddDialog = false },
            onDeleteSavedWall = onDeleteSavedWall,
            onConfirmFromWall = { wallId, name, grade, date, status, notes ->
                onCreateRouteFromWall(wallId, name, grade, date, status, notes)
                showAddDialog = false
            },
            onConfirm = { name, location, grade, angle, date, status, notes, img, vid, imgEdit, flashAllHolds ->
                onAddRoute(name, location, grade, angle, date, status, notes, img, vid, imgEdit, flashAllHolds)
                showAddDialog = false
            }
        )
    }

    routePendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { routePendingDelete = null },
            containerColor = SurfaceDark,
            title = { Text("מחיקת מסלול", fontWeight = FontWeight.Bold) },
            text = { Text("למחוק את המסלול \"${target.name}\"? הפעולה אינה ניתנת לביטול.") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteRoute(target.id)
                        routePendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed)
                ) {
                    Text("מחק", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { routePendingDelete = null }) { Text("ביטול") }
            }
        )
    }
}

@Composable
private fun RouteCard(
    route: ClimbingRoute,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val statusColor = when (route.status) {
        RouteStatus.PROJECT -> AccentAmber
        RouteStatus.SENT -> AccentGreen
        RouteStatus.FLASH -> AccentCyan
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isSelected) 1.5.dp else 1.dp,
                color = if (isSelected) AccentOrange else BorderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Route thumbnail
            Box(
                modifier = Modifier
                    .size(width = 76.dp, height = 96.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(SurfaceElevated)
            ) {
                if (route.imageUri != null) {
                    AsyncImage(
                        model = route.imageUri,
                        contentDescription = route.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawDefaultClimbingWall()
                        route.holds.forEach { hold ->
                            drawSculptedHold(hold, isSelected = false, showStepBadge = false)
                        }
                    }
                }
                if (route.videoUri != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(4.dp)
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC0F1419)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Rounded.Videocam,
                            contentDescription = "יש וידאו",
                            tint = AccentCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        color = AccentOrange.copy(alpha = 0.2f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            route.grade,
                            color = AccentOrange,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        color = statusColor.copy(alpha = 0.18f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            route.status.labelHe,
                            color = statusColor,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Delete,
                            contentDescription = "מחק מסלול",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    route.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "${route.location}  •  שיפוע ${route.wallAngleDeg}°",
                    fontSize = 12.sp,
                    color = TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${route.holds.size} אחיזות",
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                    if (route.videoUri != null) {
                        Text(
                            "כולל וידאו",
                            fontSize = 11.sp,
                            color = AccentCyan
                        )
                    }
                    Text(
                        route.date,
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddRouteDialog(
    savedWalls: List<SavedWall>,
    loadPreviewBitmap: (Uri) -> Bitmap?,
    onDismiss: () -> Unit,
    onDeleteSavedWall: (String) -> Unit,
    onConfirmFromWall: (
        wallId: String,
        name: String,
        grade: String,
        date: String,
        status: RouteStatus,
        notes: String
    ) -> Unit,
    onConfirm: (
        name: String,
        location: String,
        grade: String,
        wallAngleDeg: Int,
        date: String,
        status: RouteStatus,
        notes: String,
        imageUri: Uri?,
        videoUri: Uri?,
        imageEdit: ImageEditParams,
        flashAllHoldsMode: Boolean
    ) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var location by remember { mutableStateOf("") }
    var grade by remember { mutableStateOf("V4") }
    var angle by remember { mutableStateOf(15f) }
    var status by remember { mutableStateOf(RouteStatus.PROJECT) }
    var notes by remember { mutableStateOf("") }
    var selectedWallId by remember { mutableStateOf<String?>(null) }
    var pickedImage by remember { mutableStateOf<Uri?>(null) }
    var pickedImageEdit by remember { mutableStateOf(ImageEditParams()) }
    var showCropEditor by remember { mutableStateOf(false) }
    var pickedVideo by remember { mutableStateOf<Uri?>(null) }
    var flashAllHoldsMode by remember { mutableStateOf(false) }
    val today = remember { LocalDate.now().toString() }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pickedImage = uri
            pickedImageEdit = ImageEditParams()
            showCropEditor = true
        }
    }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) pickedVideo = uri }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = { Text("הוספת מסלול טיפוס", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("שם המסלול") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = { Text("מיקום / מכון") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("דירוג:", fontSize = 13.sp, color = TextSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GradeOptions.forEach { g ->
                        FilterChip(
                            selected = grade == g,
                            onClick = { grade = g },
                            label = { Text(g) }
                        )
                    }
                }

                Text("זווית קיר: ${angle.toInt()}°", fontSize = 13.sp, color = TextSecondary)
                Slider(
                    value = angle,
                    onValueChange = { angle = it },
                    valueRange = -15f..60f,
                    steps = 14
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RouteStatus.entries.forEach { st ->
                        FilterChip(
                            selected = status == st,
                            onClick = { status = st },
                            label = { Text(st.labelHe) }
                        )
                    }
                }

                // Optional Spray Wall template selector (if user saved any walls)
                if (savedWalls.isNotEmpty()) {
                    Text("בנייה מהירה על קיר ספריי שמור:", fontSize = 12.sp, color = AccentCyan, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        savedWalls.forEach { wall ->
                            val isSel = selectedWallId == wall.id
                            FilterChip(
                                selected = isSel,
                                onClick = {
                                    selectedWallId = if (isSel) null else wall.id
                                    if (!isSel) {
                                        pickedImage = null
                                        if (location.isBlank()) location = wall.location
                                    }
                                },
                                leadingIcon = {
                                    Icon(Icons.Rounded.GridView, contentDescription = null, modifier = Modifier.size(14.dp))
                                },
                                label = { Text("${wall.name} (${wall.holds.size})", fontSize = 11.sp) }
                            )
                        }
                    }
                    if (selectedWallId != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("המסלול ייפתח מיד לבחירת אחיזות מהקיר השמור", fontSize = 11.sp, color = AccentCyan)
                            TextButton(
                                onClick = {
                                    selectedWallId?.let(onDeleteSavedWall)
                                    selectedWallId = null
                                },
                                contentPadding = PaddingValues(horizontal = 4.dp)
                            ) { Text("מחק קיר", fontSize = 11.sp, color = DangerRed) }
                        }
                    }
                }

                if (selectedWallId == null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { imagePicker.launch(arrayOf("image/*")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (pickedImage != null) "תמונה נבחרה ✓" else "בחר תמונה", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { videoPicker.launch(arrayOf("video/*")) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (pickedVideo != null) "וידאו נבחר ✓" else "בחר וידאו", fontSize = 12.sp)
                    }
                }

                // Edit / Crop Margins button right after picking a photo
                if (pickedImage != null) {
                    OutlinedButton(
                        onClick = { showCropEditor = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Crop, contentDescription = null, tint = AccentOrange, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (pickedImageEdit.isDefault) "ערוך וחתוך שוליים מהתמונה" else "עריכת חיתוך (התמונה חתוכה ✓)",
                            color = if (pickedImageEdit.isDefault) TextPrimary else AccentOrange,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                }

                // Opt-in Flash All-Holds mode (explicitly OFF by default)
                if (selectedWallId == null && pickedImage != null) {
                    Surface(
                        color = SurfaceElevated,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { flashAllHoldsMode = !flashAllHoldsMode }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Checkbox(
                                checked = flashAllHoldsMode,
                                onCheckedChange = { flashAllHoldsMode = it }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "העלאת Flash — זהה כל האחיזות בקיר",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (flashAllHoldsMode) AccentCyan else TextPrimary
                                )
                                Text(
                                    "לא ברירת מחדל: מאפשר לבחור ידנית אחיזות מתוך כלל האחיזות בקיר",
                                    fontSize = 11.sp,
                                    color = TextSecondary
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("הערות כלליות / Beta") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val wId = selectedWallId
                    if (wId != null) {
                        onConfirmFromWall(wId, name, grade, today, status, notes)
                    } else {
                        onConfirm(name, location, grade, angle.toInt(), today, status, notes, pickedImage, pickedVideo, pickedImageEdit, flashAllHoldsMode)
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
            ) {
                Text(
                    if (selectedWallId != null) "בנה על קיר שמור" else "שמור מסלול",
                    color = Color(0xFF1A0D06),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ביטול") }
        }
    )

    val cropTarget = pickedImage
    if (showCropEditor && cropTarget != null) {
        ImageCropDialog(
            imageUri = cropTarget,
            initialEdit = pickedImageEdit,
            loadBitmap = loadPreviewBitmap,
            confirmLabel = "שמור חיתוך",
            skipLabel = "ללא חיתוך",
            showRescanToggle = false,
            onConfirm = { edit, _ ->
                pickedImageEdit = edit
                showCropEditor = false
            },
            onDismiss = { showCropEditor = false }
        )
    }
}
