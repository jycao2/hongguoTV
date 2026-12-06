// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class CloudHistoryMergeTest {
    @Test
    fun parseReadHistorySkipsDeletedAndReadsMobileFields() {
        val rows =
            JSONArray()
                .put(
                    JSONObject()
                        .put("book_id_str", "70001")
                        .put("series_title", "手机最新浏览")
                        .put("series_cover_url", "https://example.com/a.jpg")
                        .put("vid", "90001")
                        .put("vid_index", 3)
                        .put("current_play_position", 0)
                        .put("duration", 60_000)
                        .put("episode_cnt", 80)
                        .put("read_timestamp_ms", 1_765_000_000_000L),
                )
                .put(
                    JSONObject()
                        .put("book_id_str", "70002")
                        .put("series_title", "已删除条目")
                        .put("is_delete", true)
                        .put("read_timestamp_ms", 1_765_000_100_000L),
                )
        val parsed = CloudAccountClient.parseReadHistory(rows)
        assertEquals(1, parsed.size)
        assertEquals("70001", parsed[0].series.id)
        assertEquals("手机最新浏览", parsed[0].series.title)
        assertEquals(2, parsed[0].episodeIndex)
        assertEquals(0L, parsed[0].position)
        assertEquals("全 80 集", parsed[0].series.badge)
        assertEquals(1_765_000_000_000L, parsed[0].updatedAt)
    }

    @Test
    fun mergeHistoryPrefersNewerTimestampAndPreservesMetadata() {
        val fromHistory =
            listOf(
                CloudProgress(Series("100", "旧剧", "https://c/1.jpg", "", "全 50 集"), "1001", 4, 10_000, 60_000, 2000L, 50),
                CloudProgress(Series("200", "手机新剧", "https://c/2.jpg", "", "全 30 集"), "2001", 0, 0, 60_000, 5000L, 30),
            )
        val fromProgress =
            listOf(
                CloudProgress(Series("100", ""), "1002", 6, 30_000, 60_000, 4000L, 50),
                CloudProgress(Series("300", ""), "3001", 1, 15_000, 60_000, 1000L, 40),
            )
        val merged = CloudAccountClient.mergeHistory(fromHistory, fromProgress)
        assertEquals(listOf("200", "100", "300"), merged.map { it.series.id })
        assertEquals("旧剧", merged[1].series.title)
        assertEquals("https://c/1.jpg", merged[1].series.cover)
        assertEquals(6, merged[1].episodeIndex)
        assertEquals(4000L, merged[1].updatedAt)
    }
}
