// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

/** Only one upcoming episode. The main thread never waits for a speculative read. */
internal class EpisodeHead<T : Any>(private val owner: T) {
    @Volatile private var ready: ByteArray? = null

    fun matches(source: T) = owner === source

    // Called once on the prefetch executor. Never publish partial data.
    fun fill(total: Long, read: (Long, Int) -> ByteArray): Int {
        if (total <= 0) return 0
        val size = minOf(total, MAX_BYTES.toLong()).toInt()
        val bytes = read(0L, size)
        if (bytes.size != size) return 0
        ready = bytes
        return size
    }

    fun forSource(source: T): ByteArray? = if (matches(source)) ready else null

    companion object {
        const val MAX_BYTES = 2 * 1024 * 1024

        fun canQueue(codec: String, quality: Int, nextCodec: String, nextQuality: Int,
                     size: Long, available: Long): Boolean {
            return codec.isNotBlank() && codec != "bytevc2" && codec == nextCodec &&
                quality > 0 && quality == nextQuality && size in 1L..(14L * 1024 * 1024) &&
                available >= size + 36L * 1024 * 1024
        }

        fun shouldStart(remainingMs: Long, bufferedMs: Long, speed: Float): Boolean {
            if (remainingMs <= 0 || speed <= 0f) return false
            // Give the current episode priority when its buffer is running low.
            return remainingMs <= 20_000 * speed &&
                (bufferedMs >= 8_000 * speed || bufferedMs >= remainingMs - 250)
        }
    }
}
