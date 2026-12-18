// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

/**
 * 播放取址的「形态」= 路径 × 签名规范，移植自上游 tsukiyo-zero/hongguoTV（0.1.44）。
 *
 * 平台在 2026-11 起反复切换放行组合（同一路径换签名、同一签名换路径都会整批 200+0），
 * 固定一条顺序会跟着站方改动静默失效；这里保留完整候选矩阵并记住最近一次成功的形态，
 * 站方再切换时无需发版即可自动走到可用组合。
 */
enum class PlaybackPath(val label: String, val segment: String) {
    /** 官方 7.4.5.32 单集取址：`reading.snssdk.com/novel/player/video_model/v1/`。 */
    POST_VIDEO_MODEL("video-model", "novel/player/video_model/v1/"),
    /** 官方 7.4.5.32 预加载形态：`reading.snssdk.com/novel/player/multi_video_model/preload/v1`。 */
    POST_PRELOAD("preload", "novel/player/multi_video_model/preload/v1"),
    /** GET video_tab：`api5-normal-sinfonlineb.fqnovel.com/reading/bookapi/video_tab/multi_video_model/v1`。 */
    GET_VIDEO_TAB("get", "reading/bookapi/video_tab/multi_video_model/v1"),
    /** 旧多集端点：`api5-normal-sinfonlinea.fqnovel.com/novel/player/multi_video_model/player/v1`。 */
    POST_PLAYER("player", "novel/player/multi_video_model/player/v1"),
    /** 旧多集端点：`.../novel/player/multi_video_model/v1`。 */
    POST_V1("v1", "novel/player/multi_video_model/v1"),
}

enum class PlaybackSignerKind(val label: String) { V5("v5"), ARGUS("argus") }

data class PlaybackShape(val path: PlaybackPath, val signer: PlaybackSignerKind) {
    val label: String = "${path.label}-${signer.label}"

    companion object {
        /** 默认顺序与上游一致：近期验证过的组合优先，其余作为兜底矩阵。 */
        val all: List<PlaybackShape> = listOf(
            PlaybackShape(PlaybackPath.POST_VIDEO_MODEL, PlaybackSignerKind.V5),
            PlaybackShape(PlaybackPath.POST_PRELOAD, PlaybackSignerKind.V5),
            PlaybackShape(PlaybackPath.GET_VIDEO_TAB, PlaybackSignerKind.V5),
            PlaybackShape(PlaybackPath.POST_VIDEO_MODEL, PlaybackSignerKind.ARGUS),
            PlaybackShape(PlaybackPath.POST_PLAYER, PlaybackSignerKind.V5),
            PlaybackShape(PlaybackPath.POST_V1, PlaybackSignerKind.ARGUS),
            PlaybackShape(PlaybackPath.GET_VIDEO_TAB, PlaybackSignerKind.ARGUS),
            PlaybackShape(PlaybackPath.POST_V1, PlaybackSignerKind.V5),
            PlaybackShape(PlaybackPath.POST_PLAYER, PlaybackSignerKind.ARGUS),
        )

        fun parse(value: String?): PlaybackShape? = all.firstOrNull { it.label == value }
    }
}

/**
 * 记住最近一次成功的形态：进程内生效，[onChange] 由 app 层接到偏好存储上。
 * 首选形态连续失败两次即清空，避免平台长期关掉某条组合时每次都白试。
 */
object PlaybackShapeMemory {
    @Volatile private var preferred: PlaybackShape? = null
    private val failures = mutableMapOf<PlaybackShape, Int>()

    @Volatile var onChange: ((PlaybackShape?) -> Unit)? = null

    fun current(): PlaybackShape? = preferred

    @Synchronized
    fun restore(shape: PlaybackShape?) {
        preferred = shape
        failures.clear()
    }

    @Synchronized
    fun order(): List<PlaybackShape> = buildList {
        preferred?.let { add(it) }
        PlaybackShape.all.filterTo(this) { it != preferred }
    }

    @Synchronized
    fun success(shape: PlaybackShape) {
        failures.clear()
        if (preferred == shape) return
        preferred = shape
        onChange?.invoke(shape)
    }

    @Synchronized
    fun failure(shape: PlaybackShape) {
        val count = (failures[shape] ?: 0) + 1
        failures[shape] = count
        if (count >= 2 && preferred == shape) {
            preferred = null
            failures.clear()
            onChange?.invoke(null)
        }
    }

    /** 单测用：恢复初始状态并断开持久化回调。 */
    @Synchronized
    internal fun resetForTest() {
        preferred = null
        failures.clear()
        onChange = null
    }
}
