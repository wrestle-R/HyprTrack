package app.hyprtrack

import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage

// Compose waits at most two seconds for a frame commit before PixelCopy.
// Under a busy software renderer a node can already have semantics while
// the window is still waiting for its first frame. Request another redraw
// of the same node only. Never repeat input, assertions or a pixel check.
internal fun SemanticsNodeInteraction.captureCommittedImage(): ImageBitmap {
    repeat(2) {
        try {
            return captureToImage()
        } catch (_: ComposeTimeoutException) {
            Log.i("HTMetrics", "capture_frame_timeout=1")
        }
    }
    return captureToImage()
}
