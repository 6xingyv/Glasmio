// Desktop adaptation: Compose/Skia rendering and immutable filter snapshots.
/*
 * Copyright 2025 Kyant
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from AndroidLiquidGlass 2.0.1 generic capture/effect infrastructure.
 * Modified for Glasmio's owned namespace and Android material renderer.
 */

package io.github.neoruaa.glasmio.glass.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.asComposeShader as wrapShader

interface RuntimeShader {

    fun setFloatUniform(name: String, value: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float)
    fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float)
    fun setFloatUniform(name: String, values: FloatArray)

    fun setIntUniform(name: String, value: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int)
    fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int, value4: Int)
    fun setIntUniform(name: String, values: IntArray)

    fun setColorUniform(name: String, color: Color)
}

fun RuntimeShader(shaderString: String): RuntimeShader = SkiaProgram(shaderString)

fun RuntimeShader.asComposeShader(): Shader = asSkiaProgram().snapshot().wrapShader()

internal fun RuntimeShader.asSkiaProgram(): SkiaProgram = this as SkiaProgram

/** Each filter gets a snapshot; mutating a builder does not change an earlier recorded layer. */
class SkiaProgram(source: String) : RuntimeShader {
    internal val builder = org.jetbrains.skia.RuntimeEffect.makeForShader(source).use {
        org.jetbrains.skia.RuntimeShaderBuilder(it)
    }

    fun snapshot(): org.jetbrains.skia.Shader = builder.makeShader()
    fun setInputBuffer(name: String, shader: org.jetbrains.skia.Shader) = builder.child(name, shader)

    override fun setFloatUniform(name: String, value: Float) = builder.uniform(name, value)
    override fun setFloatUniform(name: String, value1: Float, value2: Float) = builder.uniform(name, value1, value2)
    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float) =
        builder.uniform(name, value1, value2, value3)
    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float) =
        builder.uniform(name, value1, value2, value3, value4)
    override fun setFloatUniform(name: String, values: FloatArray) = builder.uniform(name, values)

    override fun setIntUniform(name: String, value: Int) = builder.uniform(name, value)
    override fun setIntUniform(name: String, value1: Int, value2: Int) = builder.uniform(name, value1, value2)
    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int) =
        builder.uniform(name, value1, value2, value3)
    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int, value4: Int) =
        builder.uniform(name, value1, value2, value3, value4)
    override fun setIntUniform(name: String, values: IntArray) {
        when (values.size) {
            1 -> builder.uniform(name, values[0])
            2 -> builder.uniform(name, values[0], values[1])
            3 -> builder.uniform(name, values[0], values[1], values[2])
            4 -> builder.uniform(name, values[0], values[1], values[2], values[3])
            else -> error("Skiko does not expose an int-array uniform setter for $name")
        }
    }

    override fun setColorUniform(name: String, color: Color) {
        val srgb = color.convert(androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb)
        builder.uniform(name, srgb.red, srgb.green, srgb.blue, srgb.alpha)
    }
}
