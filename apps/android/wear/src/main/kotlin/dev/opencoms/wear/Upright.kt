package dev.opencoms.wear

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Surface
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView

/**
 * How far to turn the picture back, in degrees clockwise, when the watch has turned its screen a quarter.
 * Android's rotation says how far the drawing was turned clockwise. Upside down is left alone: that's how
 * a watch is set for the other wrist, and it can't be told apart from a tilt.
 */
internal fun turnBack(display: Int, chosen: Int): Float {
    val turned = when (display) {
        Surface.ROTATION_90 -> 90f
        Surface.ROTATION_270 -> -90f
        else -> return 0f
    }
    return if (chosen == Surface.ROTATION_180) turned else -turned
}

/** Some watches (Galaxy Watch 8 Classic) turn the screen with the wrist even though the manifest says not to. Touches turn along. */
@Composable
internal fun Upright(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val displays = remember(context) { context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager }
    fun now(): Float {
        val chosen = Settings.System.getInt(context.contentResolver, Settings.System.USER_ROTATION, Surface.ROTATION_0)
        return turnBack(view.display?.rotation ?: Surface.ROTATION_0, chosen)
    }
    var turn by remember { mutableFloatStateOf(now()) }
    DisposableEffect(displays, view) {
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) { if (id == view.display?.displayId) turn = now() }
        }
        displays.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        // It may have turned between the first drawing and now.
        turn = now()
        onDispose { displays.unregisterDisplayListener(listener) }
    }
    Turned(turn, content)
}

/** Only a screen as wide as it is high can be turned a quarter without cutting anything off. */
@Composable
internal fun Turned(degrees: Float, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().graphicsLayer { rotationZ = if (size.width == size.height) degrees else 0f }) { content() }
}
