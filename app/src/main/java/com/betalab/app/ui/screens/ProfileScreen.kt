package com.betalab.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.betalab.app.model.ClimberProfile
import com.betalab.app.ui.theme.*

@Composable
fun ProfileScreen(
    profile: ClimberProfile,
    jsonExport: String,
    onUpdateProfile: (ClimberProfile) -> Unit,
    onResetDemoData: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "פרופיל מטפס ונתונים",
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = TextPrimary
        )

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
                Text("פרופורציות הדמות (2-Bone IK)", fontWeight = FontWeight.Bold, color = AccentOrange)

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
                    "ערכים אלו משפיעים בזמן אמת על אורך הגפיים וזיהוי מתיחת היתר של הדמות בהדמיה.",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
        }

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
                    Text("גיבוי JSON מקומי", fontWeight = FontWeight.Bold, color = AccentCyan)
                    TextButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(jsonExport))
                            Toast.makeText(context, "ה-JSON הועתק ללוח", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("העתק")
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .background(BgDark, RoundedCornerShape(10.dp))
                        .padding(10.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = jsonExport,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = TextSecondary
                    )
                }

                OutlinedButton(
                    onClick = {
                        onResetDemoData()
                        Toast.makeText(context, "נתוני הדמו שוחזרו", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("שחזר מסלולי דמו")
                }
            }
        }
    }
}
