package com.files.shatheitguy.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * Files was published as com.photos.files up to 1.0.9. Its updater installs this app (a new package)
 * next to it, so this offers to remove the old copy. Your files and photos belong to the phone, not
 * the app, so nothing is lost.
 */
object OldApp {
    const val Package = "com.photos.files"

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(Package, 0) }.isSuccess

    fun uninstall(ctx: Context) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$Package"))) }
    }
}

@Composable
fun MoveFromOldApp() {
    val ctx = LocalContext.current
    var old by remember { mutableStateOf(OldApp.installed(ctx)) }
    var later by rememberSaveable { mutableStateOf(false) }
    // Follow along while the uninstall dialog is open.
    LaunchedEffect(old) {
        while (old) { delay(1500); old = OldApp.installed(ctx) }
    }
    if (!old || later) return
    ConfirmDialog(
        "Remove the Old Files App",
        "This is the new Files app. Remove the old copy so there's only one Files on your home screen. Nothing on your phone is deleted.",
        "Remove", destructive = true,
        onDismiss = { later = true },
    ) { OldApp.uninstall(ctx) }
}
