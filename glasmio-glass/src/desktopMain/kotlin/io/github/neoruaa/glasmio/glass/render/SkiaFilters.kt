package io.github.neoruaa.glasmio.glass.render

import androidx.compose.ui.graphics.TileMode
import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Blender
import org.jetbrains.skia.ColorFilter
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal fun skiaEffect(program: SkiaProgram, child: String) =
    ImageFilter.makeRuntimeShader(program.builder, child, null)

internal fun skiaBlend(background: ImageFilter?, foreground: ImageFilter?, mode: BlendMode) =
    ImageFilter.makeBlend(mode, background, foreground, null)

internal fun skiaColor(filter: ColorFilter) = ImageFilter.makeColorFilter(filter, null, null)

internal fun skiaBlur(radiusX: Float, radiusY: Float, tileMode: TileMode, input: ImageFilter? = null): ImageFilter {
    // Match the Android RenderEffect radius convention; Skia's API accepts sigma.
    fun sigma(radius: Float) = if (radius > 0f) radius * 0.57735f + 0.5f else 0f
    val mode = when (tileMode) {
        TileMode.Clamp -> FilterTileMode.CLAMP
        TileMode.Decal -> FilterTileMode.DECAL
        TileMode.Mirror -> FilterTileMode.MIRROR
        TileMode.Repeated -> FilterTileMode.REPEAT
        else -> error("Unsupported glass tile mode $tileMode")
    }
    return ImageFilter.makeBlur(sigma(radiusX), sigma(radiusY), mode, input)
}

private val skiaBlenderSupport by lazy {
    runCatching {
        RuntimeEffect.makeForBlender("half4 main(half4 s, half4 d) { return s * 0.5 + d * 0.5; }").use {
            it.makeBlender(null).close()
        }
    }.isSuccess
}

internal fun supportsSkiaBlenders() = skiaBlenderSupport

/**
 * Skiko exposes runtime blenders through immutable Data, not a RuntimeShaderBuilder.
 * The private material programs declare only tightly packed float and floatN uniforms.
 * Derive their byte offsets once per program; validate all writes before entering Skia.
 */
internal class SkiaBlender(source: String) {
    private val effect = RuntimeEffect.makeForBlender(source)
    private data class Slot(val offset: Int, val count: Int)
    private val slots = mutableMapOf<String, Slot>()
    private val data: ByteBuffer
    private var last: Blender? = null

    init {
        var size = 0
        for (match in uniform.findAll(source)) {
            val type = match.groupValues[1]
            val count = when (type) {
                "float", "half" -> 1
                "float2", "half2" -> 2
                "float3", "half3" -> 3
                "float4", "half4" -> 4
                else -> error("Unsupported blender uniform: $type")
            }
            slots[match.groupValues[2]] = Slot(size, count)
            size += count * Float.SIZE_BYTES
        }
        data = ByteBuffer.allocate(size).order(ByteOrder.nativeOrder())
    }

    fun setFloatUniform(name: String, value: Float) {
        val slot = slots.getValue(name)
        require(slot.count == 1)
        update(slot.offset, value)
    }

    fun setFloatUniform(name: String, values: FloatArray) {
        val slot = slots.getValue(name)
        require(slot.count == values.size)
        for (i in values.indices) update(slot.offset + Float.SIZE_BYTES * i, values[i])
    }

    private fun update(offset: Int, value: Float) {
        if (data.getInt(offset) == value.toRawBits()) return
        data.putFloat(offset, value)
        last?.close()
        last = null
    }

    fun snapshot(): Blender = last ?: Data.makeFromBytes(data.array()).use {
        effect.makeBlender(it).also { result -> last = result }
    }

    private companion object {
        val uniform = Regex("""\buniform\s+(\w+)\s+(\w+)\s*;""")
    }
}

