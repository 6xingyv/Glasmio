/*
 * Copyright 2026 Glasmio contributors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.github.neoruaa.glasmio.glass.render

import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

/**
 * Shares only the CPU-compiled SkSL program. Skiko's builder retains its own
 * native reference to the effect and has independent uniforms and children.
 * GPU pipelines and mutable builders do not enter this cache.
 */
internal class SkiaShaderPrograms(
    private val capacity: Int = 128,
    private val compile: (String) -> RuntimeEffect = { RuntimeEffect.makeForShader(it) },
) : AutoCloseable {
    init { require(capacity > 0) }

    private val lock = Any()
    // Exact source, for makeForShader with default options only. A different
    // compile mode (e.g. makeForBlender) or options require a separate cache/key.
    private val entries = LinkedHashMap<String, RuntimeEffect>(16, .75f, true)
    private var closed = false

    fun newBuilder(source: String): RuntimeShaderBuilder {
        synchronized(lock) {
            check(!closed)
            // Hold the lock until the builder acquires its native reference.
            entries[source]?.let { return RuntimeShaderBuilder(it) }
        }

        // Compiling distinct cold sources must not block warm cache hits. Racing
        // misses may compile twice; only one program is published to the cache.
        val candidate = compile(source)
        var retained = false
        var evicted: RuntimeEffect? = null
        try {
            return synchronized(lock) {
                check(!closed)
                entries[source]?.let { return@synchronized RuntimeShaderBuilder(it) }
                val builder = RuntimeShaderBuilder(candidate)
                if (source.length <= MaxCachedSourceChars) {
                    entries[source] = candidate
                    retained = true
                    if (entries.size > capacity) {
                        val oldest = entries.entries.iterator()
                        evicted = oldest.next().value
                        oldest.remove()
                    }
                }
                builder
            }
        } finally {
            if (!retained) candidate.close()
            evicted?.close()
        }
    }

    override fun close() {
        val previous = synchronized(lock) {
            if (closed) return
            closed = true
            entries.values.toList().also { entries.clear() }
        }
        previous.forEach(RuntimeEffect::close)
    }

    private companion object {
        const val MaxCachedSourceChars = 65_536
    }
}
