package dev.pocket.agent

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One screen capture.
 *
 * The owner's consent comes first, and Android shows its own dialog for it. Only one frame is
 * taken: the projection is stopped and the reader is closed as soon as the bitmap exists, so no
 * screen recording stays on after the picture.
 */
object ScreenGrabber {
    /** What the picture is handed to. A Java caller can pass a lambda for it. */
    fun interface Captured {
        fun onCaptured(bitmap: Bitmap?)
    }

    /** The system dialog that asks the owner to allow one capture. */
    @JvmStatic
    fun requestIntent(context: Context): Intent {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        return manager.createScreenCaptureIntent()
    }

    /** Captures one frame and stops, and answers on the main thread. */
    @JvmStatic
    fun capture(context: Context, resultCode: Int, data: Intent, done: Captured) {
        val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            manager.getMediaProjection(resultCode, data)
        } catch (error: Exception) {
            null
        }
        if (projection == null) {
            done.onCaptured(null)
            return
        }
        val metrics = context.resources.displayMetrics
        val width = maxOf(1, metrics.widthPixels)
        val height = maxOf(1, metrics.heightPixels)
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val handler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        var virtual: android.hardware.display.VirtualDisplay? = null

        val finish: (Bitmap?) -> Unit = { bitmap ->
            try { virtual?.release() } catch (ignored: Exception) {}
            try { projection.stop() } catch (ignored: Exception) {}
            try { reader.close() } catch (ignored: Exception) {}
            handler.post { done.onCaptured(bitmap) }
        }

        // Android 14+ (targetSdk 34+) requires registering a MediaProjection.Callback BEFORE
        // createVirtualDisplay(), otherwise createVirtualDisplay throws IllegalStateException.
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (finished.compareAndSet(false, true)) finish(null)
            }
        }, handler)

        virtual = try {
            projection.createVirtualDisplay(
                "pockobots-screenshot", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler
            )
        } catch (error: Exception) {
            if (finished.compareAndSet(false, true)) finish(null)
            return
        }

        reader.setOnImageAvailableListener({ source ->
            if (!finished.compareAndSet(false, true)) return@setOnImageAvailableListener
            var frame: android.media.Image? = null
            val bitmap = try {
                frame = source.acquireLatestImage()
                val plane = frame!!.planes[0]
                val rowStride = plane.rowStride
                val pixelStride = plane.pixelStride
                val padded = width + (rowStride - pixelStride * width) / pixelStride
                val full = Bitmap.createBitmap(padded, height, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                val cropped = Bitmap.createBitmap(full, 0, 0, width, height)
                if (cropped !== full) full.recycle()
                cropped
            } catch (error: Exception) {
                null
            } finally {
                try { frame?.close() } catch (ignored: Exception) {}
            }
            finish(bitmap)
        }, handler)

        // A phone that never hands over a frame must not wait for ever.
        handler.postDelayed({
            if (finished.compareAndSet(false, true)) finish(null)
        }, 5000)
    }
}
