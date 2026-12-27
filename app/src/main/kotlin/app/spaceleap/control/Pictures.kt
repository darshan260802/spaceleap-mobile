package app.spaceleap.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import app.spaceleap.core.ImageSizer
import app.spaceleap.core.Rect
import app.spaceleap.core.ScreenImage
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine

/** Pictures of the window in front. Spaceleap's own pill is a separate window, so it is never in them. */
class Pictures(private val service: AccessibilityService) {
    sealed interface Shot {
        class Taken(val bitmap: Bitmap) : Shot
        /** The app forbids pictures, as banking and payment apps do. */
        data object Protected : Shot
        data class Failed(val code: Int) : Shot
    }

    suspend fun take(windowId: Int): Shot {
        repeat(4) {
            val shot = once(windowId)
            // Android allows only a few pictures a second.
            if (shot != Shot.Failed(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)) return shot
            delay(180)
        }
        return Shot.Failed(AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT)
    }

    private suspend fun once(windowId: Int): Shot = suspendCancellableCoroutine { waiting ->
        service.takeScreenshotOfWindow(windowId, Dispatchers.Default.asExecutor(), object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val picture = result.hardwareBuffer.use { buffer -> Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false) }
                waiting.resume(if (picture == null) Shot.Failed(-1) else Shot.Taken(picture))
            }

            override fun onFailure(errorCode: Int) =
                waiting.resume(if (errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW) Shot.Protected else Shot.Failed(errorCode))
        })
    }

    companion object {
        fun overview(bitmap: Bitmap, region: Rect): ScreenImage = image(bitmap, region)

        /** The same picture at full sharpness, cut to `area`. */
        fun closeUp(bitmap: Bitmap, region: Rect, area: Rect): ScreenImage? {
            val scale = bitmap.width / region.width
            val part = area.grow(8.0).intersect(region)
            if (part.width < 8 || part.height < 8) return null
            val x = ((part.left - region.left) * scale).toInt().coerceIn(0, bitmap.width - 1)
            val y = ((part.top - region.top) * scale).toInt().coerceIn(0, bitmap.height - 1)
            val cut = Bitmap.createBitmap(bitmap, x, y, (part.width * scale).toInt().coerceIn(1, bitmap.width - x), (part.height * scale).toInt().coerceIn(1, bitmap.height - y))
            return image(cut, part)
        }

        private fun image(bitmap: Bitmap, region: Rect): ScreenImage {
            val (width, height) = ImageSizer.fit(bitmap.width, bitmap.height, 1568)
            val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
            val bytes = ByteArrayOutputStream(200_000)
            small.compress(Bitmap.CompressFormat.JPEG, 72, bytes)
            return ScreenImage(bytes.toByteArray(), width, height, region)
        }
    }
}
