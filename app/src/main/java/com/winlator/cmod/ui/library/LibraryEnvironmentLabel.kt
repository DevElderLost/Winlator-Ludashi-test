package com.winlator.cmod.ui.library

import android.content.Context
import androidx.compose.runtime.Composable
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.contents.ContentsManager
import com.winlator.cmod.core.WineInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun environmentText(
    context: Context,
    contents: ContentsManager,
    shortcutPath: String,
    fallback: String,
    shortcuts: Map<String, Shortcut>
): String = runCatching {
    val shortcut = shortcuts[shortcutPath] ?: return@runCatching fallback
    val info = WineInfo.fromIdentifier(context, contents, shortcut.container.getWineVersion())
    var version = info.fullVersion()
    if (version.endsWith(".0")) version = version.dropLast(2)
    val runtime = (if (info.type.equals("proton", true)) "Proton " else "Wine ") + version + " " + info.getArch()
    val renderer = when {
        shortcut.getUseOldDisplay() -> "Old Display"
        shortcut.getUseDisplayX() -> "DisplayX"
        shortcut.getRendererNative() -> "EGL"
        else -> "Vulkan"
    }
    "$runtime · $renderer"
}.getOrDefault(fallback)

// Reuse shortcut metadata from the loader; do not reopen and decode every shortcut again.
internal fun resolveLibraryEnvironmentLabels(context: Context, items: List<LibraryItem>): List<LibraryItem> = runCatching {
    if (items.none { it.wineVersion != null }) return items
    val contents = ContentsManager(context).apply { syncContents() }
    val runtimes = mutableMapOf<String, String>()
    items.map { item ->
        val identifier = item.wineVersion ?: return@map item
        val runtime = runtimes.getOrPut(identifier) {
            val info = WineInfo.fromIdentifier(context, contents, identifier)
            var version = info.fullVersion()
            if (version.endsWith(".0")) version = version.dropLast(2)
            (if (info.type.equals("proton", true)) "Proton " else "Wine ") + version + " " + info.getArch()
        }
        item.copy(containerName = "$runtime · ${item.renderer ?: "Vulkan"}")
    }
}.getOrDefault(items)

@Composable internal fun libraryEnvironmentLabel(item: LibraryItem): String = item.containerName
