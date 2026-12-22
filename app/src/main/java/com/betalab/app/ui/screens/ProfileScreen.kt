package com.betalab.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.betalab.app.model.ClimberProfile
import com.betalab.app.model.ClimbingRoute
import com.betalab.app.model.GradeOptions
import com.betalab.app.model.RouteStatus
import com.betalab.app.model.parseGradeRank
import com.betalab.app.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    profile: ClimberProfile,
    routes: List<ClimbingRoute>,
    jsonExport: String,
    onUpdateProfile: (ClimberProfile) -> Unit,
    onImportJson: (String) -> Boolean,
    onResetDemoData: () -> Unit
) {
    val context = LocalContext.current
    var showRestoreDialog by remember { mutableStateOf(false) }

    val closedRoutes = remember(routes) {
        routes.filter { it.status == RouteStatus.SENT || it.status == RouteStatus.FLASH }
    }
    val flashCount = remember(routes) { routes.count { it.status == RouteStatus.FLASH } }
    val sentCount = remember(routes) { routes.count { it.status == RouteStatus.SENT } }
    val projectCount = remember(routes) { routes.count { it.status == RouteStatus.PROJECT } }

    // Hardest grade among closed routes (fallback to hardest logged route if none closed yet)
    val autoHardestGrade = remember(routes, closedRoutes) {
        val pool = closedRoutes.ifEmpty { routes }
        pool.maxByOrNull { parseGradeRank(it.grade) }?.grade ?: "V0"
    }
    val isManualGrade = profile.manualClimbingGrade != null
    val displayedGrade = profile.manualClimbingGrade ?: autoHardestGrade

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "פרופיל מטפס",
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = TextPrimary
        )

        // Stats Summary Row: Closed Routes + Climbing Grade
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = AccentGreen, modifier = Modifier.size(18.dp))
                        Text("מסלולים שנסגרו", fontSize = 12.sp, color = TextSecondary)
                    }
                    Text(
                        "${closedRoutes.size}",
                        fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = AccentGreen
                    )
                    Text(
                        "Flash: $flashCount  •  נשלחו: $sentCount",
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                    Text(
                        "פרויקטים פתוחים: $projectCount",
                        fontSize = 11.sp,
                        color = AccentAmber
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .weight(1f)
                    .border(1.dp, AccentOrange.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(Icons.Rounded.EmojiEvents, contentDescription = null, tint = AccentOrange, modifier = Modifier.size(18.dp))
                        Text("דירוג טיפוס", fontSize = 12.sp, color = TextSecondary)
                    }
                    Text(
                        displayedGrade,
                        fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = AccentOrange
                    )
                    Text(
                        if (isManualGrade) "נקבע ידנית" else "אוטומטי (שיא)",
                        fontSize = 11.sp,
                        color = if (isManualGrade) AccentCyan else TextSecondary
                    )
                    Text(
                        if (closedRoutes.isNotEmpty()) "שיא רשום: $autoHardestGrade" else "טרם נסגרו מסלולים",
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }
            }
        }

        // Climbing Grade Configuration Card (Auto vs Manual)
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("הגדרת דירוג טיפוס", fontWeight = FontWeight.Bold, color = AccentOrange)
                    FilterChip(
                        selected = !isManualGrade,
                        onClick = {
                            if (isManualGrade) {
                                onUpdateProfile(profile.copy(manualClimbingGrade = null))
                            } else {
                                onUpdateProfile(profile.copy(manualClimbingGrade = autoHardestGrade))
                            }
                        },
                        label = {
                            Text(
                                if (!isManualGrade) "מצב אוטומטי ✓" else "חזור לאוטומטי",
                                fontSize = 11.sp
                            )
                        }
                    )
                }

                Text(
                    if (!isManualGrade) {
                        "הדירוג מחושב אוטומטית לפי המסלול הקשה ביותר שנסגר ($autoHardestGrade). לחץ על דירוג למטה לשינוי ידני:"
                    } else {
                        "בחרת דירוג ידני ($displayedGrade). ניתן לשנות בכל עת או לחזור לחישוב אוטומטי:"
                    },
                    fontSize = 12.sp,
                    color = TextSecondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GradeOptions.forEach { g ->
                        val selected = displayedGrade == g
                        FilterChip(
                            selected = selected,
                            onClick = { onUpdateProfile(profile.copy(manualClimbingGrade = g)) },
                            label = {
                                Text(
                                    g,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        )
                    }
                }
            }
        }

        // Mannequin Proportions Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("פרופורציות הדמות (2-Bone IK)", fontWeight = FontWeight.Bold, color = AccentCyan)

                Text("גובה: ${profile.heightCm} ס״מ", color = TextPrimary, fontSize = 14.sp)
                Slider(
                    value = profile.heightCm.toFloat(),
                    onValueChange = { onUpdateProfile(profile.copy(heightCm = it.toInt())) },
                    valueRange = 145f..205f,
                    colors = SliderDefaults.colors(thumbColor = AccentOrange, activeTrackColor = AccentOrange)
                )

                val apeSign = if (profile.apeIndexCm >= 0) "+${profile.apeIndexCm}" else "${profile.apeIndexCm}"
                Text("Ape Index (מוטת ידיים יחסית): $apeSign ס״מ", color = TextPrimary, fontSize = 14.sp)
                Slider(
                    value = profile.apeIndexCm.toFloat(),
                    onValueChange = { onUpdateProfile(profile.copy(apeIndexCm = it.toInt())) },
                    valueRange = -10f..15f,
                    colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan)
                )

                Text(
                    "ערכים אלו משמשים לכיול גודל הדמות ביחס לקיר ולזיהוי מתיחת יתר.",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
        }

        // Hidden Backup / Restore Entry Button ("שחזור")
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("שחזור", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = TextPrimary)
                    Text(
                        "גיבוי, שחזור מקובץ JSON ואיפוס נתונים",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                }
                OutlinedButton(onClick = { showRestoreDialog = true }) {
                    Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("פתח שחזור")
                }
            }
        }
    }

    if (showRestoreDialog) {
        RestoreDialog(
            jsonExport = jsonExport,
            onDismiss = { showRestoreDialog = false },
            onImportJson = { raw ->
                val ok = onImportJson(raw)
                Toast.makeText(
                    context,
                    if (ok) "הנתונים שוחזרו בהצלחה!" else "קובץ JSON לא תקין — השחזור בוטל",
                    Toast.LENGTH_SHORT
                ).show()
                if (ok) showRestoreDialog = false
            },
            onResetDemoData = {
                onResetDemoData()
                Toast.makeText(context, "נתוני הדמו שוחזרו", Toast.LENGTH_SHORT).show()
                showRestoreDialog = false
            }
        )
    }
}

@Composable
private fun RestoreDialog(
    jsonExport: String,
    onDismiss: () -> Unit,
    onImportJson: (String) -> Unit,
    onResetDemoData: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var showRawBackup by remember { mutableStateOf(false) }
    var pasteInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.Restore, contentDescription = null, tint = AccentCyan)
                Text("שחזור", fontWeight = FontWeight.Bold)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("גיבוי נתונים מקומי (JSON):", fontWeight = FontWeight.SemiBold, color = TextPrimary, fontSize = 13.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            clipboard.setText(AnnotatedString(jsonExport))
                            Toast.makeText(context, "גיבוי ה-JSON הועתק ללוח", Toast.LENGTH_SHORT).show()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = Color(0xFF041A24), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("העתק גיבוי", color = Color(0xFF041A24), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { showRawBackup = !showRawBackup },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (showRawBackup) "הסתר JSON" else "הצג JSON", fontSize = 12.sp)
                    }
                }

                if (showRawBackup) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .background(BgDark, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = jsonExport,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = TextSecondary
                        )
                    }
                }

                HorizontalDivider(color = BorderSubtle)

                Text("שחזור מגיבוי JSON:", fontWeight = FontWeight.SemiBold, color = TextPrimary, fontSize = 13.sp)
                OutlinedTextField(
                    value = pasteInput,
                    onValueChange = { pasteInput = it },
                    placeholder = { Text("הדבק כאן טקסט JSON מגיבוי קודם...", fontSize = 12.sp) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onImportJson(pasteInput) },
                    enabled = pasteInput.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("שחזר נתונים מהטקסט", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold)
                }

                HorizontalDivider(color = BorderSubtle)

                OutlinedButton(
                    onClick = onResetDemoData,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("אפס ושחזר מסלולי דמו", color = DangerRed)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("סגור") }
        }
    )
}
