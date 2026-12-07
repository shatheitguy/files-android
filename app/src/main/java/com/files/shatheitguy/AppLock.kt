package com.files.shatheitguy

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * App lock: when it's on, the app asks for the phone's own fingerprint, face, PIN, pattern or password
 * before showing anything, using Android's secure unlock prompt. The app never sees or stores the secret.
 */
object AppLock {
    private const val Prefs = "app_lock"

    /** How long the app may be away before it locks again. */
    enum class After(val label: String, val ms: Long) {
        Immediately("Immediately", 10_000L), OneMinute("After 1 Minute", 60_000L), FiveMinutes("After 5 Minutes", 300_000L),
    }

    var locked by mutableStateOf(false)
        private set
    private var leftAt = 0L
    private var everUnlocked = false
    private var prompting = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(Prefs, Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("on", false)
    fun after(ctx: Context) = After.entries.getOrElse(prefs(ctx).getInt("after", 0)) { After.Immediately }
    fun setAfter(ctx: Context, a: After) = prefs(ctx).edit().putInt("after", a.ordinal).apply()

    /** True when the phone has a fingerprint, face, PIN, pattern or password set up. */
    fun available(ctx: Context): Boolean = ctx.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Turning the lock on or off asks for the unlock first, so nobody else can change it. */
    fun setEnabled(act: Activity, on: Boolean, done: (Boolean) -> Unit) {
        if (on && !available(act)) { done(false); return }
        authenticate(act, if (on) "Turn On App Lock" else "Turn Off App Lock") { ok ->
            if (ok) {
                prefs(act).edit().putBoolean("on", on).apply()
                everUnlocked = true
                locked = false
            }
            done(ok)
        }
    }

    private var started = 0
    private var installed = false

    /** Follows every Files screen, so moving between them doesn't lock; leaving the app does. */
    fun install(act: Activity) {
        if (installed) return
        installed = true
        onStart(act)
        started = 1
        act.application.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { if (started++ == 0) onStart(a) }
            override fun onActivityStopped(a: Activity) { if (--started <= 0) { started = 0; onStop() } }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Call from onStart of every screen the user can reach. */
    fun onStart(ctx: Context) {
        if (!enabled(ctx)) { locked = false; return }
        val away = SystemClock.elapsedRealtime() - leftAt
        if (!everUnlocked || (leftAt > 0 && away > after(ctx).ms)) locked = true
    }

    /** Call from onStop; the time away is counted from here. */
    fun onStop() {
        if (!prompting) leftAt = SystemClock.elapsedRealtime()
    }

    fun unlock(act: Activity) {
        if (prompting) return
        authenticate(act, act.applicationInfo.loadLabel(act.packageManager).toString()) { ok ->
            if (ok) {
                everUnlocked = true
                locked = false
                leftAt = 0
            }
        }
    }

    private fun authenticate(act: Activity, title: String, done: (Boolean) -> Unit) {
        prompting = true
        val b = BiometricPrompt.Builder(act).setTitle(title).setSubtitle("Use your fingerprint, face or screen lock")
        if (Build.VERSION.SDK_INT >= 30) {
            b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        } else {
            @Suppress("DEPRECATION")
            b.setDeviceCredentialAllowed(true)
        }
        val finish = { ok: Boolean -> prompting = false; done(ok) }
        runCatching {
            b.build().authenticate(CancellationSignal(), act.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = finish(true)
                override fun onAuthenticationError(code: Int, msg: CharSequence) {
                    // Say why, unless the person just cancelled.
                    if (code != BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED && code != BiometricPrompt.BIOMETRIC_ERROR_CANCELED) {
                        android.widget.Toast.makeText(act, msg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    finish(false)
                }
            })
        }.onFailure {
            android.widget.Toast.makeText(act, "Couldn't show the unlock prompt.", android.widget.Toast.LENGTH_SHORT).show()
            finish(false)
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

/** Shows [content] only while the app is unlocked; otherwise a lock screen that asks straight away. */
@Composable
fun AppLockGate(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val act = remember { ctx.findActivity() }
    remember { act?.let { AppLock.install(it) } }
    if (!AppLock.locked) { content(); return }
    LaunchedEffect(Unit) { act?.let { AppLock.unlock(it) } }
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    Box(Modifier.fillMaxSize().background(if (dark) Color.Black else Color(0xFFF2F2F7)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
            Box(Modifier.size(72.dp).clip(CircleShape).background(Color(0xFF8E8E93).copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                Text("🔒", fontSize = 32.sp)
            }
            Spacer(Modifier.height(18.dp))
            Text(
                "${ctx.applicationInfo.loadLabel(ctx.packageManager)} Is Locked", fontSize = 22.sp, fontWeight = FontWeight.Bold,
                color = if (dark) Color.White else Color.Black, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text("Unlock with your fingerprint, face or screen lock.", fontSize = 15.sp, color = Color(0xFF8E8E93), textAlign = TextAlign.Center)
            Spacer(Modifier.height(24.dp))
            Text(
                "Unlock", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(CircleShape).background(Color(0xFF0A84FF))
                    .clickable { act?.let { AppLock.unlock(it) } }
                    .padding(horizontal = 36.dp, vertical = 12.dp),
            )
        }
    }
}
