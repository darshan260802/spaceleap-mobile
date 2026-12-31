package app.spaceleap.control

import android.content.Context
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptSandbox
import app.spaceleap.core.CommandError
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Runs the small programs a model writes for a drawing. They run in a process of Android's own that can reach neither files, the network nor
 * anything of Spaceleap's, and are ended when they take too long. All that comes back is a list of shapes.
 */
class DrawingBox(private val context: Context) {
    suspend fun run(script: String): String {
        if (!JavaScriptSandbox.isSupported()) throw CommandError("drawing needs a newer Android System WebView. Update it in the Play Store")
        val sandbox = try { JavaScriptSandbox.createConnectedInstanceAsync(context).await() } catch (error: CancellationException) { throw error } catch (_: Exception) { throw CommandError("the drawing tool did not start") }
        return sandbox.use {
            val limits = IsolateStartupParameters().apply { if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) maxHeapSizeBytes = 64L shl 20 }
            sandbox.createIsolate(limits).use { isolate ->
                try { withTimeoutOrNull(3000) { isolate.evaluateJavaScriptAsync(script).await() } } catch (error: CancellationException) { throw error } catch (error: Exception) { """{"error":"the program stopped"}""" }
            }
        } ?: """{"error":"the program took too long. Use fewer shapes"}"""
    }

    private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { waiting ->
        addListener({ try { waiting.resume(get()) } catch (error: ExecutionException) { waiting.resumeWithException(error.cause ?: error) } catch (error: CancellationException) { waiting.cancel(error) } }, Runnable::run)
        waiting.invokeOnCancellation { cancel(true) }
    }
}
