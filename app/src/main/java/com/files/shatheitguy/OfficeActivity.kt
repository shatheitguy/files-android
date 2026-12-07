package com.files.shatheitguy

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import com.files.shatheitguy.ui.FilesTheme
import com.files.shatheitguy.ui.OfficeViewer
import java.io.File

/** Opens Word, Excel and PowerPoint files right inside Files — from the app, or when another app opens one. */
class OfficeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        useHighRefreshRate()
        val path = intent?.getStringExtra(ExtraPath)
        val uri = intent?.data ?: path?.let { runCatching { Uri(it) }.getOrNull() }
        if (uri == null) { finish(); return }
        // A plain file:// address from another app: read the file directly.
        val localPath = path ?: uri.takeIf { it.scheme == "file" }?.path
        val mime = intent?.type
        setContent { FilesTheme { OfficeViewer(uri, localPath, mime, onClose = { finish() }) } }
    }

    private fun Uri(path: String) = FileProvider.getUriForFile(this, "com.files.shatheitguy.provider", File(path))

    companion object {
        private const val ExtraPath = "path"

        fun open(ctx: Context, path: String) {
            val i = Intent(ctx, OfficeActivity::class.java).putExtra(ExtraPath, path)
            if (ctx !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(i)
        }
    }

    override fun onResume() {
        super.onResume()
        useHighRefreshRate()
    }
}
