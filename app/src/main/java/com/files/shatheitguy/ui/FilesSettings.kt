package com.files.shatheitguy.ui

import android.app.Activity
import android.content.Context
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FilesPrefKeys {
    const val OpenInPhotos = "openInPhotos"
    const val AspectThumbs = "aspectThumbs"
    const val CleanShare = "cleanShare"
}

/** Scans paper documents with the camera and saves them as a PDF in Documents/Scans. */
@Composable
fun rememberDocumentScanner(): () -> Unit {
    val ctx = LocalContext.current
    val app = LocalApp.current
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val pdf = GmsDocumentScanningResult.fromActivityResultIntent(r.data)?.pdf ?: return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Scans").apply { mkdirs() }
                    val name = "Scanned Document " + SimpleDateFormat("yyyy-MM-dd 'at' HH.mm.ss", Locale.getDefault()).format(Date()) + ".pdf"
                    val out = app.store.uniqueTarget(dir, name)
                    ctx.contentResolver.openInputStream(pdf.uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                        ?: error("Couldn't save the scan.")
                    out
                }
            }
            saved.onSuccess { f ->
                app.store.scan(listOf(f.absolutePath))
                app.store.changed()
                app.toast("Saved to Documents › Scans")
                app.push(Route.Folder(f.parent!!))
            }.onFailure { app.toast(it.message ?: "Couldn't save the scan.") }
        }
    }
    return remember {
        {
            val opts = GmsDocumentScannerOptions.Builder()
                .setGalleryImportAllowed(true)
                .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_PDF)
                .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                .build()
            val act = ctx.findActivity()
            if (act == null) app.toast("Scanner isn't available.")
            else GmsDocumentScanning.getClient(opts).getStartScanIntent(act)
                .addOnSuccessListener { launcher.launch(IntentSenderRequest.Builder(it).build()) }
                .addOnFailureListener { app.toast("Document scanning needs Google Play services.") }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** The ••• button on Browse: Edit, Connect to Server, Scan Documents, Settings… */
@Composable
fun BrowseMoreButton(editing: Boolean, onEdit: () -> Unit, onConnect: () -> Unit) {
    val app = LocalApp.current
    val scan = rememberDocumentScanner()
    val updates = LocalUpdates.current
    var open by remember { mutableStateOf(false) }
    if (editing) {
        GlassPill("Done", color = LocalIos.current.label) { onEdit() }
        return
    }
    Box {
        GlassCircle(IosIcons.More) { open = true }
        IosMenu(
            open, { open = false },
            listOf(
                MenuAction("Edit", IosIcons.Pencil) { onEdit() },
                MenuAction("Connect to Server", IosIcons.Phone) { onConnect() },
                MenuAction("Scan Documents", IosIcons.Doc) { scan() },
                MenuAction("Settings", IosIcons.Sliders, divider = true) { app.push(Route.Settings()) },
                MenuAction("Check for Updates", IosIcons.Download) { updates.checkNow("Files") },
            ),
        )
    }
}

@Composable
fun FilesSettingsScreen(about: Boolean) {
    val app = LocalApp.current
    val store = LocalFileStore.current
    val prefs = AppPrefs.get(LocalContext.current)
    SettingsPage("Settings", { app.pop() }, scrollToEnd = about) {
        item { SettingsGroup(header = "Appearance") { AppearanceRow(prefs) } }
        item {
            SettingsGroup(header = "Browsing") {
                val islandCtx = androidx.compose.ui.platform.LocalContext.current
                var island by remember { mutableStateOf(Island.enabled(islandCtx) && Island.allowed(islandCtx)) }
                SettingsToggle("Camera Island", island) { Island.setEnabled(islandCtx, it); island = it }
                SettingsToggle("Show Hidden Files", store.showHidden) { store.toggleHidden() }
                SettingsToggle("Show as List", store.listView) { store.toggleListView() }
                SettingsToggle("Aspect Ratio Thumbnails", prefs.flag(FilesPrefKeys.AspectThumbs, true), last = true) {
                    prefs.setFlag(FilesPrefKeys.AspectThumbs, it)
                }
            }
        }
        item {
            SettingsGroup(
                header = "Photos",
                footer = "When this is on, photos and videos open in the Photos app so you can swipe through the folder.",
            ) {
                SettingsToggle("Open in Photos", prefs.flag(FilesPrefKeys.OpenInPhotos, true), last = true) {
                    prefs.setFlag(FilesPrefKeys.OpenInPhotos, it)
                }
            }
        }
        item { AppLockSettings("Files") }
        item {
            SettingsGroup(
                header = "Privacy",
                footer = "Photos you share from Files are sent without their location, camera details and other hidden information. The originals aren't changed.",
            ) {
                SettingsToggle("Remove Metadata When Sharing", prefs.flag(FilesPrefKeys.CleanShare, true), last = true) {
                    prefs.setFlag(FilesPrefKeys.CleanShare, it)
                }
            }
        }
        commonSettings("Files", prefs)
    }
}

/** Lock the app with the phone's fingerprint, face, PIN, pattern or password. */
@Composable
fun AppLockSettings(app: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val act = remember {
        var c: android.content.Context? = ctx
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        c as? android.app.Activity
    }
    var on by remember { mutableStateOf(com.files.shatheitguy.AppLock.enabled(ctx)) }
    var after by remember { mutableStateOf(com.files.shatheitguy.AppLock.after(ctx)) }
    val available = remember { com.files.shatheitguy.AppLock.available(ctx) }
    SettingsGroup(
        header = "App Lock",
        footer = if (!available) "Set up a fingerprint, face unlock, PIN, pattern or password in your phone's settings to use App Lock."
        else "$app asks for your fingerprint, face, PIN, pattern or password when you open it.",
    ) {
        SettingsToggle("Lock $app", on, last = !on) { want ->
            if (!available) {
                android.widget.Toast.makeText(ctx, "Set up a screen lock in your phone's settings first.", android.widget.Toast.LENGTH_SHORT).show()
                return@SettingsToggle
            }
            val a = act ?: return@SettingsToggle
            com.files.shatheitguy.AppLock.setEnabled(a, want) { ok -> if (ok) on = want }
        }
        if (on) {
            com.files.shatheitguy.AppLock.After.entries.forEachIndexed { i, opt ->
                SettingsRow(
                    opt.label, chevron = false,
                    last = i == com.files.shatheitguy.AppLock.After.entries.lastIndex,
                    trailing = { if (after == opt) Text("✓", fontSize = 17.sp, color = systemAccent()) },
                ) {
                    after = opt
                    com.files.shatheitguy.AppLock.setAfter(ctx, opt)
                }
            }
        }
    }
}
