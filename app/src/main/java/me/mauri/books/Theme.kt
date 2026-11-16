package me.mauri.books

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The A.R.T. tablet dashboard look (joint-launcher Dashboard.kt): orange accent, near-black, glass tiles with a faint ring.
/** The adjustable A.R.T. accent ([AccentStore]); Compose state, so the screens follow a change at once. */
val Accent get() = AccentStore.color
val Ink = Color(0xFF050505)
val Muted = Color(0xFF8A8A8E)
val Glass = Color(0x8C3A3A3E) // #3a3a3e at 55 %
val Ring = Color(0x1AFFFFFF)  // white at 10 %

val Dark get() = darkColorScheme(
    primary = Accent, onPrimary = Ink, secondary = Accent,
    background = Ink, onBackground = Color.White,
    surface = Color(0xFF1C1C1E), onSurface = Color.White,
    surfaceVariant = Glass, onSurfaceVariant = Muted,
    secondaryContainer = Accent.copy(alpha = 0x55 / 255f), onSecondaryContainer = Color.White,
    outline = Color(0x33FFFFFF), outlineVariant = Ring,
)

/** A dashboard tile: glass fill, 1.5 dp inset ring, rounded corners. */
fun Modifier.tile(radius: Dp = 16.dp) = RoundedCornerShape(radius).let { s -> clip(s).background(Glass, s).border(1.5.dp, Ring, s) }

/** A book on the shelf as a dashboard tile: the cover picture, or its title on glass; a shaded spine on the left. */
@Composable
fun BookTile(title: String, cover: ImageBitmap?) {
    Box(Modifier.fillMaxWidth().aspectRatio(0.7f).tile(12.dp), contentAlignment = Alignment.Center) {
        cover?.let { Image(it, title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            ?: Text(title, color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, fontSize = 15.sp,
                maxLines = 6, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp))
        Box(Modifier.fillMaxHeight().width(8.dp).align(Alignment.CenterStart).background(Brush.horizontalGradient(listOf(Color(0x66000000), Color.Transparent))))
    }
}

/** Shelf cover width: three across on a phone, ~8 on the tablet. */
@Composable
fun coverWidth() = if (LocalConfiguration.current.screenWidthDp < 600) 100.dp else 130.dp

/** Dashboard chip: a lit chip gets the accent ring, an unlit one the faint ring. */
@Composable
fun chipRing(selected: Boolean) = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected,
    borderColor = Color(0x1FFFFFFF), selectedBorderColor = Accent, borderWidth = 1.dp, selectedBorderWidth = 1.5.dp)

/** Settings → Accent colour: a swatch, then where it applies (the A.R.T. accent spec). */
@Composable
fun AccentPicker() {
    var pick by remember { mutableIntStateOf(AccentStore.override ?: AccentStore.shared ?: AccentStore.ORANGE) }
    var note by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t("Accent colour", "Color de acento"), fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White)
        Text(AccentStore.override?.let { t("This device only: ", "Solo este dispositivo: ") + AccentStore.hex(it) }
            ?: AccentStore.shared?.let { t("All devices: ", "Todos los dispositivos: ") + AccentStore.hex(it) }
            ?: if (AccentStore.canShare) t("All devices: the A.R.T. orange (default)", "Todos los dispositivos: el naranja de A.R.T. (predeterminado)") else t("The A.R.T. orange (default)", "El naranja de A.R.T. (predeterminado)"), fontSize = 13.sp, color = Muted)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AccentStore.SWATCHES.forEach { c ->
                Box(Modifier.size(38.dp).clip(CircleShape).background(Color(c))
                    .border(3.dp, if (c == pick) Color.White else Color.Transparent, CircleShape)
                    .clickable { pick = c }
                    .semantics { contentDescription = AccentStore.hex(c) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (AccentStore.canShare) Button(onClick = {
                note = t("Saving for all devices…", "Guardando para todos los dispositivos…")
                scope.launch {
                    note = runCatching { withContext(Dispatchers.IO) { AccentStore.writeShared(pick) } }
                        .fold({ null }, { t("Couldn't save it for all devices: ", "No se pudo guardar para todos los dispositivos: ") + it.message })
                }
            }) { Text(t("All devices", "Todos los dispositivos")) }
            OutlinedButton(onClick = { AccentStore.setOverride(pick); note = null }) { Text(t("This device only", "Solo este dispositivo")) }
            TextButton(onClick = { AccentStore.setOverride(null); note = null }) { Text(if (AccentStore.canShare) t("Follow shared", "Seguir el compartido") else t("Default orange", "Naranja predeterminado")) }
        }
        note?.let { Text(it, fontSize = 13.sp, color = Muted) }
    }
}
