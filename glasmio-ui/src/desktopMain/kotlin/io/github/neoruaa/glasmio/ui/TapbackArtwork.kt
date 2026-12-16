// Desktop adaptation: Compose for JVM; Android implementation remains in src/main.
package io.github.neoruaa.glasmio.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import org.jetbrains.skia.Image
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/** The same six animated WebP resources as the Android picker. */
enum class GlasmioMessageReactionArtwork {
    Heart, ThumbsUp, ThumbsDown, Laugh, Exclamation, Question,
}

internal suspend fun playTapback(
    artwork: GlasmioMessageReactionArtwork,
    present: suspend (ImageBitmap, Int) -> Unit,
) {
    val path = "/glasmio_tapback_${artwork.name.lowercase()}.webp"
    val bytes = withContext(Dispatchers.IO) {
        checkNotNull(GlasmioMessageReactionArtwork::class.java.getResourceAsStream(path)) { path }.use { it.readBytes() }
    }
    // Decode incrementally. The immutable frame published to Compose is independent of
    // the mutable codec buffer, including for WebP frames that depend on prior pixels.
    Data.makeFromBytes(bytes).use { data ->
        Codec.makeFromData(data).use { codec ->
            Bitmap().use { pixels ->
                check(pixels.allocN32Pixels(codec.width, codec.height))
                repeat(codec.frameCount) { index ->
                    coroutineContext.ensureActive()
                    val info = codec.getFrameInfo(index)
                    if (index > 0 && info.requiredFrame == index - 1) codec.readPixels(pixels, index, index - 1)
                    else codec.readPixels(pixels, index)
                    pixels.notifyPixelsChanged()
                    val frame = Image.makeFromBitmap(pixels).use { it.toComposeImageBitmap() }
                    present(frame, info.duration.coerceAtLeast(1))
                }
            }
        }
    }
}

/** Play once, then hold the last frame. A frame invalidates drawing, not the overlay composition. */
@Composable
internal fun TapbackArtwork(artwork: GlasmioMessageReactionArtwork, modifier: Modifier = Modifier) {
    val frame = produceState<ImageBitmap?>(null, artwork) {
        value = null
        withContext(Dispatchers.Default) {
            playTapback(artwork) { bitmap, duration ->
                value = bitmap
                delay(duration.toLong())
            }
        }
    }
    Canvas(modifier) {
        frame.value?.let { drawImage(it, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())) }
    }
}
