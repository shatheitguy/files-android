package com.files.shatheitguy

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import com.files.shatheitguy.data.FileStore
import com.files.shatheitguy.ui.AccessGate
import com.files.shatheitguy.ui.FilesRoot
import com.files.shatheitguy.ui.FilesTheme

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        useHighRefreshRate()
        val store = FileStore.get(this)
        // Once: allow notifications, so copying and updates show as Live Updates in the status bar.
        val asked = getSharedPreferences("perm", MODE_PRIVATE)
        if (android.os.Build.VERSION.SDK_INT >= 33 && !asked.getBoolean("notif", false) &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            asked.edit().putBoolean("notif", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 71)
        }
        setContent {
            FilesTheme {
                AccessGate(resumeTick.intValue) { FilesRoot(store) }
            }
        }
    }

    private val mountReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) { FileStore.get(c).changed() }
    }

    override fun onStart() {
        super.onStart()
        val f = android.content.IntentFilter().apply {
            addAction(android.content.Intent.ACTION_MEDIA_MOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(android.content.Intent.ACTION_MEDIA_EJECT)
            addAction(android.content.Intent.ACTION_MEDIA_REMOVED)
            addAction(android.content.Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        androidx.core.content.ContextCompat.registerReceiver(this, mountReceiver, f, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(mountReceiver) }
    }

    override fun onResume() {
        super.onResume()
        useHighRefreshRate()
        resumeTick.intValue++
        FileStore.get(this).changed()
    }

}
