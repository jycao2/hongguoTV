// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EpisodeHeadTest {
    @Test fun onlyQueueMatchingStreamsWithMemoryToSpare() {
        val mb=1024L*1024L
        assertTrue(EpisodeHead.canQueue("h265",720,"h265",720,6*mb,64*mb))
        assertFalse(EpisodeHead.canQueue("h265",720,"h264",720,6*mb,64*mb))
        assertFalse(EpisodeHead.canQueue("h265",720,"h265",1080,6*mb,64*mb))
        assertFalse(EpisodeHead.canQueue("bytevc2",720,"bytevc2",720,6*mb,64*mb))
        assertFalse(EpisodeHead.canQueue("",720,"",720,6*mb,64*mb))
        assertFalse(EpisodeHead.canQueue("h265",720,"h265",720,6*mb,32*mb))
        assertFalse(EpisodeHead.canQueue("h265",720,"h265",720,22*mb,80*mb))
    }
    @Test fun boundedReadAndSourceIdentity() {
        val owner = String(charArrayOf('a'))
        val head = EpisodeHead(owner)
        val total = 15L * 1024 * 1024
        val n = head.fill(total) { offset, size ->
            assertEquals(0L, offset)
            assertEquals(2 * 1024 * 1024, size)
            ByteArray(size) { (it % 251).toByte() }
        }
        assertEquals(EpisodeHead.MAX_BYTES, n)
        assertNull(head.forSource(String(charArrayOf('a'))))
        assertEquals(n, head.forSource(owner)!!.size)
        assertEquals(((n-1) % 251).toByte(), head.forSource(owner)!!.last())
    }

    @Test fun smallEpisodeIsReadExactlyOnce() {
        val head = EpisodeHead(this)
        val data = byteArrayOf(2, 3, 4)
        assertEquals(3, head.fill(3) { _, size -> assertEquals(3, size); data })
        assertArrayEquals(data, head.forSource(this))
    }

    @Test fun invalidOrFailedReadFallsBack() {
        val head = EpisodeHead(this)
        assertEquals(0, head.fill(-1) { _, _ -> error("should not read") })
        assertEquals(0, head.fill(5) { _, _ -> ByteArray(4) })
        assertNull(head.forSource(this))
        try {
            head.fill(5) { _, _ -> throw IOException("cancelled") }
            fail("expected cancellation")
        } catch (_: IOException) { assertNull(head.forSource(this)) }
    }

    @Test fun switchingDuringReadDoesNotWaitOrSharePartialData() {
        val head = EpisodeHead(this)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val worker = thread {
            head.fill(4) { _, _ ->
                started.countDown()
                finish.await(3, TimeUnit.SECONDS)
                ByteArray(4)
            }
        }
        try {
            assertTrue(started.await(2, TimeUnit.SECONDS))
            assertNull(head.forSource(this))
        } finally { finish.countDown(); worker.join(3000) }
        assertNotNull(head.forSource(this))
    }

    @Test fun currentPlaybackHasPriority() {
        assertFalse(EpisodeHead.shouldStart(22_000, 22_000, 1f))
        assertFalse(EpisodeHead.shouldStart(15_000, 1_000, 1f))
        assertTrue(EpisodeHead.shouldStart(19_000, 10_000, 1f))
        assertTrue(EpisodeHead.shouldStart(4_000, 3_950, 1f))
        assertFalse(EpisodeHead.shouldStart(0, 0, 1f))
        assertTrue(EpisodeHead.shouldStart(36_000, 18_000, 2f))
        assertFalse(EpisodeHead.shouldStart(36_000, 9_000, 2f))
    }
}
