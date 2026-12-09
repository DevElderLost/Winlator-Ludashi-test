@file:JvmName("SidebarDrawerHeader")

package com.winlator.cmod.ui.drawer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.winlator.cmod.R

/**
 * Kepala menu samping sesi, ditiru persis dari SessionDrawer tiny_computer (display/SessionDrawer.kt): judul + pil Stop,
 * lalu deretan tab ikon yang tab terpilihnya menyala (cahaya sinyal + bingkai), yang lain memudar dan mengecil sedikit.
 * Isi halaman tetap panel View lama di bawahnya; ketuk tab = menekan item rail lama (logikanya tidak diubah).
 */
interface SidebarHeaderActions {
    fun onTab(itemId: Int)
    fun onPause()
    fun onStop()
}

/** Palet Graphite (bawaan Tiny Computer / DroidDeck). */
private object Pal {
    val background = Color(0xFF0A0B0D)
    val surfaceVariant = Color(0xFF1A1D22)
    val line = Color(0xFF262A31)
    val line2 = Color(0xFF343A43)
    val onBackground = Color(0xFFF2F4F7)
    val onSurfaceVariant = Color(0xFF9AA3AF)
    val signal = Color(0xFF1A9FFF)
    val error = Color(0xFFFF8A80)
    val surface = Color(0xFF121417)
}

/** Keadaan yang dibaca header; diubah dari Activity (thread UI). */
object SidebarDrawerState {
    private var selectedState by mutableIntStateOf(R.id.BTItemFPS)
    private var pausedState by mutableStateOf(false)

    @JvmStatic fun setSelected(itemId: Int) { selectedState = itemId }
    @JvmStatic fun setPaused(paused: Boolean) { pausedState = paused }
    internal val selected: Int get() = selectedState
    internal val paused: Boolean get() = pausedState
}

private class DrawerTabSpec(val itemId: Int, val icon: Int, val label: String)

private val TABS = listOf(
    DrawerTabSpec(R.id.BTItemGraphics, R.drawable.ic_sidebar_gpu, "Graphics"),
    DrawerTabSpec(R.id.BTItemScreen, R.drawable.ic_sidebar_effects, "Effects"),
    DrawerTabSpec(R.id.BTItemInput, R.drawable.icon_mouse, "Input"),
    DrawerTabSpec(R.id.BTItemDD, R.drawable.ic_sidebar_dd, "DroidDeck"),
    DrawerTabSpec(R.id.BTItemFPS, R.drawable.ic_sidebar_performance, "Stats"),
    DrawerTabSpec(R.id.BTItemTaskManager, R.drawable.ic_sidebar_task_manager, "Tasks"),
)

/** Dipanggil dari Java: memasang header Compose ke ComposeView di lembar menu. */
fun setupSidebarHeader(view: ComposeView, actions: SidebarHeaderActions) {
    view.setContent { SidebarHeader(actions) }
}

@Composable
private fun SidebarHeader(actions: SidebarHeaderActions) {
    var confirmStop by remember { mutableStateOf(false) }
    // layar pendek (lanskap): padding dan deretan tab dipadatkan, label tab disembunyikan (sama dengan Tiny)
    val short = LocalConfiguration.current.screenHeightDp < 440
    Column(Modifier.fillMaxWidth().padding(start = if (short) 10.dp else 14.dp, end = if (short) 10.dp else 14.dp, top = if (short) 10.dp else 14.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(start = 6.dp),
        ) {
            Text(
                "Display menu",
                fontSize = if (short) 18.sp else 20.sp, fontWeight = FontWeight.Bold, color = Pal.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            PausePill(SidebarDrawerState.paused) { actions.onPause() }
            StopPill("Shutdown") { confirmStop = true }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = if (short) 4.dp else 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TABS.forEach { tab ->
                DrawerTab(tab, tab.itemId == SidebarDrawerState.selected, short, Modifier.weight(1f)) { actions.onTab(tab.itemId) }
            }
        }
    }
    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            containerColor = Pal.surface,
            titleContentColor = Pal.onBackground,
            textContentColor = Pal.onBackground,
            title = { Text("Shutdown") },
            text = { Text("Stop everything running in this session and close it?") },
            confirmButton = {
                TextButton(onClick = { confirmStop = false; actions.onStop() }) { Text("Shutdown", color = Pal.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) { Text("Close", color = Pal.onSurfaceVariant) }
            },
        )
    }
}

/** Tab ikon: yang terpilih menyala (cahaya sinyal + bingkai), yang lain memudar dan mengecil sedikit. */
@Composable
private fun DrawerTab(tab: DrawerTabSpec, selected: Boolean, compact: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val motion = tween<Float>(300, easing = FastOutSlowInEasing)
    val glow by animateFloatAsState(if (selected) 1f else 0f, motion, label = "tabGlow")
    val scale by animateFloatAsState(if (selected) 1f else 0.9f, motion, label = "tabScale")
    val alpha by animateFloatAsState(if (selected) 1f else 0.65f, motion, label = "tabAlpha")
    val tint by animateColorAsState(if (selected) Pal.onBackground else Pal.onSurfaceVariant, tween(300), label = "tabTint")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.heightIn(min = if (compact) 46.dp else 62.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .clip(shape)
            .background(Brush.radialGradient(listOf(Pal.signal.copy(alpha = 0.34f * glow), Pal.signal.copy(alpha = 0.10f * glow), Color.Transparent)))
            .border(1.dp, if (selected) Pal.signal.copy(alpha = 0.7f) else Color.Transparent, shape)
            .semantics { contentDescription = tab.label }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(vertical = 6.dp),
    ) {
        Icon(painterResource(tab.icon), contentDescription = null, tint = tint, modifier = Modifier.size(if (compact) 22.dp else 26.dp))
        if (!compact) Text(tab.label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}

/** Tombol Stop kecil di sudut judul: garis dan ikon merah, isi merah tipis. */
@Composable
private fun StopPill(description: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = description }
            .clip(shape).background(Pal.error.copy(alpha = 0.10f)).border(1.dp, Pal.error.copy(alpha = 0.55f), shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(start = 12.dp, end = 14.dp),
    ) {
        Icon(Icons.Outlined.PowerSettingsNew, contentDescription = null, tint = Pal.error, modifier = Modifier.size(18.dp))
        Text(description, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Pal.error)
    }
}

/** Pil Pause/Resume dengan bentuk yang sama dengan pil Stop tetapi netral (garis dan ikon senada tab). */
@Composable
private fun PausePill(paused: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val description = if (paused) "Resume" else "Pause"
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.heightIn(min = 44.dp).semantics { contentDescription = description }
            .clip(shape).background(Pal.surfaceVariant).border(1.dp, if (paused) Pal.signal.copy(alpha = 0.7f) else Pal.line2, shape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp),
    ) {
        Icon(
            painterResource(if (paused) R.drawable.icon_play else R.drawable.icon_pause), contentDescription = null,
            tint = if (paused) Pal.signal else Pal.onBackground, modifier = Modifier.size(20.dp),
        )
    }
}
