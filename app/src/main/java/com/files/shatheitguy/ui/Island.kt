package com.files.shatheitguy.ui

// Shared by Phone, Messages, Files and Photos (copied into each app with its package name).

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/**
 * What the island shows. [left] and [right] sit either side of the camera; [card] is the big
 * view (long-press, or [open] to show it straight away, like an incoming call).
 */
class IslandSpec(
    val key: String,
    val left: @Composable () -> Unit,
    val right: @Composable () -> Unit,
    val card: (@Composable (close: () -> Unit) -> Unit)? = null,
    val open: Boolean = false,
    val onTap: (() -> Unit)? = null,
    /** Room either side of the camera. */
    val side: Dp = 66.dp,
)

/**
 * A black pill around the front camera that shows what's going on, like Motorola's and iPhone's
 * Dynamic Island. It floats over every app, so it needs "Display over other apps".
 */
object Island {
    private const val Pref = "cameraIsland"
    var spec by mutableStateOf<IslandSpec?>(null)
        private set
    private var expanded by mutableStateOf(false)
    private var root: FrameLayout? = null
    private var owner: OverlayOwner? = null

    fun enabled(ctx: Context) = ctx.getSharedPreferences("island", Context.MODE_PRIVATE).getBoolean(Pref, true)
    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences("island", Context.MODE_PRIVATE).edit().putBoolean(Pref, on).apply()
        if (!on) hideAll()
        if (on && !allowed(ctx)) askPermission(ctx)
    }

    fun allowed(ctx: Context) = Settings.canDrawOverlays(ctx)
    fun available(ctx: Context) = enabled(ctx) && allowed(ctx) && cutout(ctx) != null

    fun askPermission(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    /** Shows [s] (replacing whatever is there). Returns false if the island can't be shown. */
    fun show(ctx: Context, s: IslandSpec): Boolean {
        if (!available(ctx)) { hide(s.key); return false }
        if (spec?.key != s.key) expanded = s.open
        else if (s.open) expanded = true
        spec = s
        attach(ctx.applicationContext)
        return true
    }

    fun hide(key: String) {
        if (spec?.key != key) return
        hideAll()
    }

    private fun hideAll() {
        spec = null
        expanded = false
        val r = root ?: return
        root = null
        runCatching { r.context.getSystemService(WindowManager::class.java)?.removeView(r) }
        owner?.destroy(); owner = null
    }

    /** The camera hole at the top of the screen, in pixels, or null when there isn't one. */
    private fun cutout(ctx: Context): Rect? {
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return null
        val cut = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.windowInsets.displayCutout
        else null
        val r = cut?.boundingRectTop?.takeIf { !it.isEmpty } ?: return null
        val w = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width() else return null
        // A notch wider than a third of the screen isn't a camera hole; leave those phones alone.
        return r.takeIf { it.width() < w / 3 }
    }

    private fun attach(ctx: Context) {
        if (root != null) return
        val wm = ctx.getSystemService(WindowManager::class.java) ?: return
        val hole = cutout(ctx) ?: return
        val screenW = if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.width() else return
        val o = OverlayOwner()
        val frame = object : FrameLayout(ctx) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                // A tap outside closes the big card.
                if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    if (expanded && spec?.open != true) expanded = false
                    return false
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        frame.setViewTreeLifecycleOwner(o)
        frame.setViewTreeSavedStateRegistryOwner(o)
        frame.setViewTreeViewModelStoreOwner(o)
        val pad = (ctx.resources.displayMetrics.density * 5).toInt()
        frame.addView(ComposeView(ctx).apply {
            setContent { IslandView(hole, screenW) }
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = hole.centerX() - screenW / 2
            y = (hole.top - pad).coerceAtLeast(0)
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "Island"
        }
        if (runCatching { wm.addView(frame, lp) }.isSuccess) { root = frame; owner = o } else o.destroy()
    }

    @Composable
    private fun IslandView(hole: Rect, screenW: Int) {
        val s = spec ?: return
        val d = LocalDensity.current
        val holeW = with(d) { hole.width().toDp() }
        val holeH = with(d) { hole.height().toDp() }
        val pillH = holeH + 10.dp
        val side = s.side
        val cardW = with(d) { (screenW - 2 * kotlin.math.abs(hole.centerX() - screenW / 2)).toDp() } - 20.dp
        val big = expanded && s.card != null
        val w by animateDpAsState(if (big) cardW else holeW + 16.dp + side * 2, spring(dampingRatio = 0.72f, stiffness = 420f), label = "w")
        val radius by animateDpAsState(if (big) 40.dp else pillH / 2, spring(dampingRatio = 0.8f, stiffness = 420f), label = "r")
        Box(
            Modifier.width(w).clip(RoundedCornerShape(radius)).background(Color.Black)
                .pointerInput(s.key, big) {
                    detectTapGestures(
                        onTap = { if (big && s.open) Unit else if (big) expanded = false else s.onTap?.invoke() },
                        onLongPress = { if (s.card != null) expanded = true },
                    )
                },
        ) {
            AnimatedContent(big, transitionSpec = { fadeIn(tween(180, 90)) togetherWith fadeOut(tween(90)) }, label = "island") { open ->
                if (open) {
                    Box(Modifier.fillMaxWidth().padding(top = pillH - 4.dp, bottom = 16.dp, start = 18.dp, end = 18.dp)) {
                        s.card?.invoke { expanded = false }
                    }
                } else {
                    Row(Modifier.fillMaxWidth().height(pillH).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { s.left() }
                        Spacer(Modifier.width(holeW + 4.dp))
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { s.right() }
                    }
                }
            }
        }
    }

    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val reg = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry: SavedStateRegistry get() = saved.savedStateRegistry
        override val viewModelStore = ViewModelStore()

        init {
            saved.performRestore(null)
            reg.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            reg.currentState = Lifecycle.State.DESTROYED
            viewModelStore.clear()
        }
    }
}

// ---------- Bits the apps put in the island ----------

/** A small ring that fills as something finishes; spins while the amount isn't known. */
@Composable
fun IslandRing(progress: Float?, color: Color = Color(0xFF0A84FF), size: Dp = 20.dp) {
    val spin = rememberInfiniteTransition(label = "spin")
    val turn by spin.animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Canvas(Modifier.size(size)) {
        val st = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        val inset = st.width / 2
        val arc = Size(this.size.width - st.width, this.size.height - st.width)
        drawArc(Color.White.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), arc, style = st)
        if (progress == null) drawArc(color, turn, 80f, false, Offset(inset, inset), arc, style = st)
        else drawArc(color, -90f, 360f * progress.coerceIn(0f, 1f), false, Offset(inset, inset), arc, style = st)
    }
}

/** Little bars that bounce, like the iPhone's call audio meter. */
@Composable
fun IslandWave(color: Color = Color(0xFF30D158)) {
    val t = rememberInfiniteTransition(label = "wave")
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "p")
    Canvas(Modifier.size(width = 26.dp, height = 16.dp)) {
        val n = 5
        val bw = 2.6.dp.toPx()
        val gap = (size.width - n * bw) / (n - 1)
        for (i in 0 until n) {
            val h = (0.35f + 0.65f * kotlin.math.abs(kotlin.math.sin((phase + i * 0.17f) * Math.PI * 2)).toFloat()) * size.height
            val x = i * (bw + gap) + bw / 2
            drawLine(color, Offset(x, (size.height - h) / 2), Offset(x, (size.height + h) / 2), bw, StrokeCap.Round)
        }
    }
}

@Composable
fun IslandText(text: String, color: Color = Color.White) {
    Text(text, color = color, fontSize = 14.sp, maxLines = 1, softWrap = false)
}

/** The download pill every app shows while an update downloads. */
fun islandUpdate(ctx: Context, app: String, progress: Float?) {
    if (progress == null) { Island.hide("update"); return }
    Island.show(
        ctx,
        IslandSpec(
            "update",
            left = { IslandText(if (progress >= 1f) "Installing" else "Updating") },
            right = { IslandRing(if (progress <= 0.01f) null else progress) },
            card = { _ ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IslandRing(if (progress <= 0.01f) null else progress, size = 34.dp)
                    Spacer(Modifier.width(14.dp))
                    Column {
                        Text("Updating $app", color = Color.White, fontSize = 17.sp)
                        Text("${(progress * 100).toInt()}% downloaded", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                    }
                }
            },
        ),
    )
}

// ---------- Jobs: copying, moving, saving ----------

private val main = android.os.Handler(android.os.Looper.getMainLooper())
private var jobSeq = 0

/**
 * Shows a job in the island: a spinner and a word ("Copying") beside the camera; long-press for
 * the whole line. Returns false when the island isn't available, so the app can show its own.
 */
fun islandWorking(ctx: Context, short: String, full: String = short): Boolean {
    jobSeq++
    return Island.show(
        ctx,
        IslandSpec(
            "job", side = 104.dp,
            left = { IslandRing(null, color = Color.White, size = 18.dp) },
            right = { IslandText(short) },
            card = { _ -> JobCard(full) { IslandRing(null, color = Color.White, size = 30.dp) } },
        ),
    )
}

/** The job finished: a green tick (or a red cross) and what happened, then the island tucks away. */
fun islandDone(ctx: Context, short: String, full: String = short, ok: Boolean = true) {
    if (Island.spec?.key != "job") return
    val col = if (ok) Color(0xFF30D158) else Color(0xFFFF453A)
    val mark: @Composable (Dp) -> Unit = { sz ->
        Box(Modifier.size(sz).clip(androidx.compose.foundation.shape.CircleShape).background(col), contentAlignment = Alignment.Center) {
            Text(if (ok) "✓" else "✕", color = Color.White, fontSize = (sz.value * 0.55f).sp, lineHeight = (sz.value * 0.55f).sp)
        }
    }
    Island.show(
        ctx,
        IslandSpec(
            "job", side = 104.dp,
            left = { mark(18.dp) },
            right = { IslandText(short, col) },
            card = { _ -> JobCard(full) { mark(30.dp) } },
        ),
    )
    val seq = jobSeq
    main.postDelayed({ if (seq == jobSeq) Island.hide("job") }, 1800)
}

@Composable
private fun JobCard(text: String, icon: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        icon()
        Spacer(Modifier.width(14.dp))
        Text(text, color = Color.White, fontSize = 17.sp, maxLines = 2)
    }
}
