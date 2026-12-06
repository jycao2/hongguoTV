// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.nativeapp

// 账号状态与云端记录：登录凭证安全存储、云端历史只读拉取、本机记录手动同步到云端。

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.widget.Toast
import com.hongguotv.core.*
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Credentials stay in an Android Keystore encrypted partition, outside library exports. */
private class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("cloud_account_secure", Context.MODE_PRIVATE)
    /**
     * 登录平面设备身份（境外号发码用，2026-12-01）。独立文件：退出登录不清，
     * 否则每次登录都要重新注册设备，反而更容易被平台判异常。不进备份（设备绑定信息）。
     */
    private val devicePrefs = context.getSharedPreferences("passport_device", Context.MODE_PRIVATE)
    private val alias = "hongguotv.cloud.account.v1"

    /** 已注册的境外登录设备；没有或解析失败返回 null，由 PhoneLogin 现场注册。 */
    fun readPassportDevice(): PassportSession? =
        devicePrefs.getString("session", null)
            ?.let { runCatching { PassportClient.fromJson(it) }.getOrNull() }
            ?.takeIf { it.registered }

    fun savePassportDevice(session: PassportSession) {
        devicePrefs.edit().putString("session", PassportClient.encodeJson(session)).apply()
    }

    private fun key(): SecretKey {
        // Android 5.x 的 Keystore 不提供 AES 密钥，退回应用私有的随机密钥，加解密格式与新版一致
        if (Build.VERSION.SDK_INT < 23) return legacyKey()
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            alias,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }
            .generateKey()
    }

    private fun legacyKey(): SecretKey {
        prefs.getString("legacy_key", null)?.let { return SecretKeySpec(Base64.decode(it, Base64.NO_WRAP), "AES") }
        val raw = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        check(prefs.edit().putString("legacy_key", Base64.encodeToString(raw, Base64.NO_WRAP)).commit()) { "初始化本地密钥失败" }
        return SecretKeySpec(raw, "AES")
    }

    fun read(): AccountCredentials? {
        val raw = prefs.getString("session", null) ?: return null
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        require(bytes.size > 12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return AccountCredentials.fromJson(
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        )
    }

    fun save(credentials: AccountCredentials) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val raw = cipher.iv + cipher.doFinal(credentials.toJson().toByteArray())
        check(
            prefs.edit().putString("session", Base64.encodeToString(raw, Base64.NO_WRAP)).commit()
        ) { "保存登录态失败" }
    }

    fun clear() {
        check(prefs.edit().clear().commit()) { "清除登录态失败" }
    }
}

/**
 * 账号管理器：登录、云端历史拉取、本机记录手动同步。
 * 本机与云端观看记录相互独立：云端记录只读展示、不合并不回写本机；
 * 本机记录由用户在最近观看页手动「同步到云端」。
 */
class AccountManager(private val context: Context, private val library: Library) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "hongguotv-account") }
    private val http =
        okhttp3.OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    private val client = CloudAccountClient(http)
    private val store = AccountStore(context)
    /** 换季嫌疑剧的详情补查：只对集数回退的收藏逐部拉详情确认 newerSeasons，1.5 秒一部的节奏。 */
    private val seasonRepository = ContentRepository(http)
    private val seasonScope = RequestScope()
    private val checkWorker = Executors.newSingleThreadExecutor { task -> Thread(task, "hongguotv-cloud-check") }
    private val seasonChecks = ArrayDeque<Pair<String, Int>>()
    @Volatile private var seasonChecking = false
    @Volatile private var generation = 0
    @Volatile private var closed = false
    private var credentials: AccountCredentials? = null
    private var profile: CloudProfile? = null
    private var cloudHistory = emptyList<CloudProgress>()
    private var historyLoaded = false
    private var cloudFavorites = emptyList<CloudFavorite>()
    private var favoritesLoaded = false
    private var status = "未登录"
    private var busy = false
    var onAccountChanged: (() -> Unit)? = null

    val signedIn get() = credentials != null && profile != null

    /** 只读凭据：推荐流等外部模块要带登录 Cookie 提升个性化，不提供写入口。 */
    val account: AccountCredentials? get() = credentials

    /** 云端历史是否已成功拉取过；手机遥控等外部只读方用它判断要不要顺手触发一次 refreshHistory。 */
    val cloudHistoryLoaded get() = historyLoaded
    val accountLabel: String get() {
        val p = profile
        return when {
            credentials == null -> "红果账号 · 未登录"
            p == null -> "红果账号 · 验证中"
            else -> "${p.nickname} · 云端 ${cloudRows().size} 部"
        }
    }
    val syncStatus get() = status
    val isBusy get() = busy

    init {
        restore()
    }

    private fun restore() {
        worker.execute {
            val saved = runCatching { store.read() }
            main.post {
                if (closed) return@post
                credentials = saved.getOrNull()
                status = when {
                    credentials != null -> "登录态已恢复，正在验证…"
                    saved.isFailure -> "登录态无法读取，请重新登录"
                    else -> "未登录"
                }
                changed()
                if (credentials != null) validateAndRefresh()
                if (credentials != null) rebindDeviceIfNeeded()
            }
        }
    }

    /**
     * 老账号一次性补绑：deviceBound=false 的存量登录，其设备是裸注册的匿名设备
     * （登录 Cookie 与设备身份脱钩，个性化接口按匿名处理）。带登录 Cookie 重注册
     * 一次让设备挂到账号下；失败静默，下次启动再试。
     */
    private fun rebindDeviceIfNeeded() {
        val cred = credentials ?: return
        if (cred.deviceBound || cred.cookie.isBlank()) return
        worker.execute {
            val device = runCatching { client.registerDevice(cred.cookie) }.getOrNull() ?: return@execute
            if (closed) return@execute
            main.post {
                val cur = credentials ?: return@post
                if (cur.cookie != cred.cookie) return@post // 期间已重新登录/登出
                if (cur.deviceBound) return@post // 期间已通过登录路径绑过
                val next = cur.copy(deviceId = device.deviceId, installId = device.installId,
                    deviceCookie = device.cookies, deviceBound = true)
                credentials = next
                runCatching { store.save(next) }
                changed()
            }
        }
    }

    private fun validateAndRefresh() {
        val account = credentials ?: return
        if (busy || closed) return
        busy = true
        status = "正在验证登录态…"
        changed()
        worker.execute {
            val result = runCatching { client.profile(account) }
            main.post {
                if (closed) return@post
                busy = false
                result
                    .onSuccess { user ->
                        profile = user
                        status = "已登录，正在读取云端历史…"
                        changed()
                        refreshHistory()
                        refreshFavorites()
                    }
                    .onFailure { error ->
                        Log.w("HongguoTV", "Account validation failed", error)
                        // token 过期，清除登录态
                        credentials = null
                        profile = null
                        store.clear()
                        status = "登录态已过期，请重新登录"
                        changed()
                    }
            }
        }
    }

    /** 拉取云端历史，仅作只读展示：不合并不回写本机记录。 */
    fun refreshHistory(onDone: (() -> Unit)? = null) {
        val account = credentials ?: run { onDone?.invoke(); return }
        if (closed) { onDone?.invoke(); return }
        val token = generation
        status = "正在读取云端观看历史…"
        changed()
        worker.execute {
            if (closed || token != generation) { main.post { onDone?.invoke() }; return@execute }
            val result = runCatching { client.history(account) }
            main.post {
                if (closed || token != generation) { onDone?.invoke(); return@post }
                result
                    .onSuccess { rows ->
                        cloudHistory = rows.distinctBy { it.series.id }
                            .sortedByDescending { it.updatedAt }
                        historyLoaded = true
                        status = L10n.trFmt("已读取 {0} 部云端观看记录", cloudRows().size)
                        val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US)
                        val top3 = cloudRows().take(3).joinToString(" | ") { r ->
                            "${r.series.title}@ep${r.episodeIndex + 1}(${if (r.updatedAt > 0) fmt.format(java.util.Date(r.updatedAt)) else "0"})"
                        }
                        Log.i("HongguoTV", "Cloud history refreshed: ${client.lastHistorySummary} visible=${cloudRows().size} top3=[$top3]")
                        changed()
                    }
                    .onFailure { error ->
                        Log.w("HongguoTV", "Cloud history refresh failed", error)
                        status = L10n.trFmt("云端历史读取失败：{0}", safeError(error))
                        changed()
                    }
                onDone?.invoke()
            }
        }
    }

    /** 云端观看记录（只读）：按更新时间倒序。手机端浏览或刚看完一集时 current_play_time 可能为 0，不能仅按 position>0 过滤丢弃。 */
    fun cloudRows(): List<CloudProgress> = cloudHistory.filter { it.position > 0 || it.episodeIndex > 0 || it.updatedAt > 0 }

    /** 云端收藏（只读展示）：按收藏时间倒序。 */
    fun cloudFavoriteRows(): List<CloudFavorite> = cloudFavorites

    /** 云端收藏是否已成功拉取过；收藏页构建时用它判断要不要顺手触发一次 refreshFavorites。 */
    val cloudFavoritesLoaded get() = favoritesLoaded

    /** 拉取云端收藏，仅作只读展示：不合并不回写本机收藏。 */
    fun refreshFavorites(onDone: (() -> Unit)? = null) {
        val account = credentials ?: run { onDone?.invoke(); return }
        if (closed) { onDone?.invoke(); return }
        val token = generation
        status = "正在读取云端收藏…"
        changed()
        worker.execute {
            if (closed || token != generation) { main.post { onDone?.invoke() }; return@execute }
            val result = runCatching { client.favorites(account) }
            main.post {
                if (closed || token != generation) { onDone?.invoke(); return@post }
                result
                    .onSuccess { rows ->
                        cloudFavorites = rows
                        favoritesLoaded = true
                        val suspects = reconcileCloudFavorites(rows)
                        val updates = library.updatedCloudFavorites() + library.cloudNewCount()
                        status = L10n.trFmt("已读取 {0} 部云端收藏", cloudFavorites.size) + if (updates > 0) L10n.trFmt("，{0} 部有更新", updates) else ""
                        changed()
                        scheduleSeasonChecks(suspects)
                    }
                    .onFailure { error ->
                        Log.w("HongguoTV", "Cloud favorites refresh failed", error)
                        status = L10n.trFmt("云端收藏读取失败：{0}", safeError(error))
                        changed()
                    }
                onDone?.invoke()
            }
        }
    }

    /**
     * 云端收藏上新对账：书架响应自带每剧当前集数，与本地基线 diff 即可，0 额外请求。
     * 集数变大 → 「已更新 N 集」；书架新条目 → 「新收藏」；集数回退（疑似换季重置）
     * 不直接计加更，返回给调用方补查详情确认新季。基线只存本机，不进备份。
     */
    private fun reconcileCloudFavorites(rows: List<CloudFavorite>): List<Pair<String, Int>> {
        if (!library.isLoaded) return emptyList()
        val now = System.currentTimeMillis()
        val suspects = mutableListOf<Pair<String, Int>>()
        // 首次建立基线时全部静默：之后书架新出现的条目才值得标「新收藏」
        val baselineExisted = library.cloudBaselineCount() > 0
        for (row in rows) {
            val count = CloudAccountClient.episodeTotal(row.series.badge)
            if (count <= 0) continue
            val known = library.cloudUpdate(row.series.id)
            if (known != null && count < known.total) { suspects += row.series.id to count; continue }
            library.observeCloudFavorite(row.series.id, count, now, markNew = baselineExisted && known == null)
        }
        library.pruneCloudFavorites(rows.mapTo(HashSet()) { it.series.id })
        return suspects
    }

    /** 换季嫌疑逐部补查详情：查到 newerSeasons 才挂「第 X 季已上线」，查不到就静默换基线。 */
    private fun scheduleSeasonChecks(suspects: List<Pair<String, Int>>) {
        if (suspects.isEmpty() || closed) return
        seasonChecks.addAll(suspects)
        if (!seasonChecking) processSeasonChecks()
    }

    private fun processSeasonChecks() {
        val next = seasonChecks.removeFirstOrNull()
        if (next == null || closed) { seasonChecking = false; return }
        seasonChecking = true
        val token = generation
        checkWorker.execute {
            val result = runCatching { seasonScope.run { seasonRepository.detail(next.first) } }
            main.post {
                if (closed || token != generation) { seasonChecking = false; return@post }
                result.onSuccess { detail ->
                    val season = detail.newerSeasons.lastOrNull()
                    library.observeCloudFavorite(next.first, next.second, System.currentTimeMillis(), newSeason = season)
                    changed()
                }
                main.postDelayed({ processSeasonChecks() }, 1_500L)
            }
        }
    }

    /**
     * 手动把本机收藏同步到云端：把云端没有的本机收藏逐部加入视频书架。
     * 上游协议要求写完书架后回读确认，回读结果直接作为新的云端缓存；
     * 全程不写本机收藏，回调 onDone(上传, 跳过, 失败)。
     */
    fun syncFavoritesToCloud(quiet: Boolean = false, onDone: (pushed: Int, skipped: Int, failed: Int) -> Unit) {
        val account = credentials ?: run { if (!quiet) toast("未登录"); return }
        if (closed || busy) { if (!quiet) toast("账号操作进行中，请稍候"); return }
        if (!signedIn) { if (!quiet) toast("请先登录红果账号"); return }
        if (!library.isLoaded) { if (!quiet) toast("收藏还在加载，请稍候再试"); return }
        busy = true
        if (!quiet) status = "正在把本机收藏同步到云端…"
        // 手动同步期间不触发 onAccountChanged，避免 showCatalog 重建页面打断按钮
        val token = generation
        worker.execute {
            val localRows = library.favorites()
            val cloudIds = cloudFavorites.mapTo(HashSet()) { it.series.id }
            var pushed = 0
            var skipped = 0
            var failed = 0
            for (series in localRows) {
                if (closed || token != generation) return@execute
                // 书架只收官方剧集编号；三方源或其他形态的收藏跳过不计
                if (!series.id.matches(Regex("[0-9]{1,30}"))) { skipped++; continue }
                if (series.id in cloudIds) { skipped++; continue }
                val ok = runCatching { client.setFavorite(account, series.id, true) }.isSuccess
                if (ok) pushed++ else failed++
            }
            val reread = if (pushed > 0 && !closed && token == generation) runCatching { client.favorites(account) } else null
            main.post {
                if (closed || token != generation) return@post
                busy = false
                reread?.onSuccess { rows ->
                    cloudFavorites = rows
                    favoritesLoaded = true
                    reconcileCloudFavorites(rows)
                }
                if (!quiet) {
                    status = if (failed > 0) L10n.trFmt("收藏同步完成：上传 {0} 部，失败 {1} 部", pushed, failed)
                    else L10n.trFmt("收藏同步完成：上传 {0} 部，跳过 {1} 部", pushed, skipped)
                }
                onDone(pushed, skipped, failed)
            }
        }
    }

    /**
     * 手动同步本机记录到云端：逐部上传本机进度。
     * 云端已有同剧且云端更新时间不旧于本机的跳过（云端为准，不覆盖）；
     * 全程不写本机记录，完成后刷新云端缓存并在主线程回调 onDone(上传, 跳过, 失败)。
     */
    fun syncLocalToCloud(quiet: Boolean = false, onDone: (pushed: Int, skipped: Int, failed: Int) -> Unit) {
        val account = credentials ?: run { if (!quiet) toast("未登录"); Log.i("HongguoTV","syncLocalToCloud: no account"); return }
        if (closed || busy) {
            if (!quiet) toast("账号操作进行中，请稍候")
            Log.i("HongguoTV","syncLocalToCloud: busy/closed")
            return
        }
        if (!signedIn) {
            if (!quiet) toast("请先登录红果账号")
            Log.i("HongguoTV","syncLocalToCloud: not signedIn")
            return
        }
        if (!library.isLoaded) {
            if (!quiet) toast("观看记录还在加载，请稍候再试")
            Log.i("HongguoTV","syncLocalToCloud: library not loaded")
            return
        }
        busy = true
        if (!quiet) status = "正在把本机记录同步到云端…"
        Log.i("HongguoTV", "syncLocalToCloud started")
        // 手动同步期间不触发 onAccountChanged，避免 showCatalog 重建页面打断按钮
        val token = generation
        worker.execute {
            val localRows = library.state().history().filter { it.position > 0 }
            val cloudBySeries = cloudHistory.associateBy { it.series.id }
            Log.i("HongguoTV", "syncLocalToCloud: local=${localRows.size} cloudKnown=${cloudBySeries.size}")
            var pushed = 0
            var skipped = 0
            var failed = 0
            val uploaded = mutableListOf<CloudProgress>()
            for (local in localRows) {
                if (closed || token != generation) return@execute
                val cloud = cloudBySeries[local.series.id]
                if (cloud != null && cloud.updatedAt >= local.updatedAt) {
                    skipped++
                    continue
                }
                val episodes = local.series.badge.toIntOrNull() ?: 0
                val row = CloudProgress(
                    local.series,
                    local.episodeId,
                    local.episodeIndex,
                    local.position,
                    local.duration,
                    local.updatedAt,
                    episodes,
                )
                val ok = runCatching { client.upload(account, row, episodes) }.isSuccess
                if (ok) {
                    pushed++
                    uploaded += row
                } else failed++
            }
            main.post {
                if (closed || token != generation) return@post
                busy = false
                if (uploaded.isNotEmpty()) {
                    // 云端缓存就地更新：同剧替换、新剧补上，避免同步后立刻再拉一遍
                    val merged = cloudHistory.associateBy { it.series.id }.toMutableMap()
                    uploaded.forEach { merged[it.series.id] = it }
                    cloudHistory = merged.values.sortedByDescending { it.updatedAt }
                }
                if (!quiet) {
                    status = if (failed > 0) L10n.trFmt("同步完成：上传 {0} 部，失败 {1} 部", pushed, failed)
                    else L10n.trFmt("同步完成：上传 {0} 部，跳过 {1} 部", pushed, skipped)
                }
                // 手动同步完成只回传计数给调用方弹 Toast/Dialog，不触发 onAccountChanged 重建页面
                Log.i("HongguoTV", "syncLocalToCloud invoking onDone($pushed,$skipped,$failed) quiet=$quiet")
                onDone(pushed, skipped, failed)
            }
        }
    }

    /** 自动同步的节流指纹：本机记录/收藏没变化就不再上传（2026-12-04）。 */
    private var autoSyncSig = ""

    /**
     * 自动同步一次：由 MainActivity 的前台定时器在「开了自动同步 + 已登录 + 列表页空闲」时调用。
     * 先传观看记录、完成后补收藏；全程静默（不弹 toast、不改设置行状态）。
     * 返回 true 表示这次真的发起了同步，调用方据此更新间隔起点。
     */
    fun autoSync(): Boolean {
        // 云端记录还没拉过就先不动：否则会把本机全部记录当作「云端没有」重复上传一遍
        if (closed || busy || !signedIn || !library.isLoaded || !historyLoaded) return false
        val sig = autoSyncSignature()
        if (sig == autoSyncSig) return false
        autoSyncSig = sig
        Log.i("HongguoTV", "autoSync start sig=$sig")
        syncLocalToCloud(quiet = true) { _, _, failed ->
            syncFavoritesToCloud(quiet = true) { _, _, favoriteFailed ->
                // 失败不记账，下一轮重试；成功则保持指纹，等本机再变化才传
                if (failed > 0 || favoriteFailed > 0) autoSyncSig = ""
            }
        }
        return true
    }

    /** 变化指纹：最新进度时间 + 记录条数 + 收藏内容哈希。计算都在内存里，不打接口。 */
    private fun autoSyncSignature(): String {
        val rows = runCatching { library.state().history() }.getOrDefault(emptyList())
        val newest = rows.maxOfOrNull { it.updatedAt } ?: 0L
        val favoriteHash = runCatching { library.favorites().hashCode() }.getOrDefault(0)
        return "$newest/${rows.size}/$favoriteHash"
    }

    fun showLoginDialog(activity: android.app.Activity) {
        if (closed || busy) {
            toast("账号操作进行中，请稍候")
            return
        }
        val choices =
            if (signedIn) listOf("刷新云端记录", "同步本机到云端", "退出红果账号")
            else listOf("扫码登录", "手机号验证码登录")
        TvDialog.choose(
            activity,
            profile?.let { "红果账号 · ${it.nickname}" } ?: "红果账号",
            choices,
            onChoice = { index ->
                if (!signedIn) {
                    if (index == 0) qrLogin(activity) else phoneLogin(activity)
                } else when (index) {
                    0 -> refreshHistory { toast(status) }
                    1 -> syncLocalToCloud { pushed, skipped, failed ->
                        toast(
                            when {
                                failed > 0 -> L10n.trFmt("同步完成：上传 {0} 部，失败 {1} 部", pushed, failed)
                                pushed > 0 -> L10n.trFmt("已上传 {0} 部到云端", pushed) + if (skipped > 0) L10n.trFmt("，{0} 部云端已是最新", skipped) else ""
                                else -> "云端已是最新，无需上传"
                            }
                        )
                    }
                    2 -> logout()
                }
            },
        ).show()
    }

    /** 设置页三栏直连：扫码登录（不再弹选择框） */
    fun showQrLogin(activity: android.app.Activity) {
        if (closed || busy) { toast("账号操作进行中，请稍候"); return }
        qrLogin(activity)
    }

    /** 设置页三栏直连：手机号验证码登录（不再弹选择框） */
    fun showPhoneLogin(activity: android.app.Activity) {
        if (closed || busy) { toast("账号操作进行中，请稍候"); return }
        phoneLogin(activity)
    }

    /** 设置页三栏直连：退出登录 */
    fun signOut() = logout()

    /** 双按钮结果弹窗：主按钮执行 action，次按钮返回账号页（可选）。 */
    private fun actionDialog(
        activity: android.app.Activity,
        title: String,
        message: String,
        actionLabel: String,
        onAction: () -> Unit,
        backToAccount: Boolean = true,
    ) {
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(TvDialog.title(activity, title))
            addView(TvDialog.body(activity, message))
        }
        val buttons = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        val dialog = TvDialog.dialog(activity, TvDialog.card(activity, content))
        if (backToAccount) {
            val back = TvDialog.capsuleButton(activity, "返回") {}
            buttons.addView(back, android.widget.LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
            back.setOnClickListener { dialog.dismiss(); showLoginDialog(activity) }
        }
        val action = TvDialog.capsuleButton(activity, actionLabel) {}
        buttons.addView(action)
        content.addView(buttons)
        TvDialog.styleWindow(activity, dialog) { action.requestFocus() }
        action.setOnClickListener { dialog.dismiss(); onAction() }
        dialog.show()
    }

    private fun qrLogin(activity: android.app.Activity) {
        val login = WebLogin(http)
        task(
            { login.qr() },
            { qr ->
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(qr.image, 0, qr.image.size)
                if (bitmap == null) {
                    toast("登录二维码无法显示，请重试")
                    return@task
                }
                val size = (240 * activity.resources.displayMetrics.density).toInt()
                val image = android.widget.ImageView(activity).apply {
                    setImageBitmap(bitmap)
                    adjustViewBounds = true
                    setBackgroundColor(android.graphics.Color.WHITE)
                    layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply {
                        gravity = android.view.Gravity.CENTER_HORIZONTAL
                    }
                }
                val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
                val panel = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    addView(TvDialog.title(activity, "红果官方扫码登录"))
                    addView(image)
                    addView(
                        android.widget.TextView(activity).apply {
                            text = "用手机红果 App：我的 → 右上角菜单 → 扫一扫\n扫码后请在手机确认登录"
                            textSize = 13f
                            setTextColor(TvStyle.muted)
                            gravity = android.view.Gravity.CENTER
                            setLineSpacing(0f, 1.25f)
                            setPadding(0, dp(14), 0, 0)
                        }
                    )
                }
                val buttons = android.widget.LinearLayout(activity).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.END
                    setPadding(0, dp(14), 0, 0)
                }
                val cardView = TvDialog.card(activity, panel)
                val dialog = android.app.Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
                val cancel = TvDialog.capsuleButton(activity, "取消") { dialog.dismiss() }
                buttons.addView(cancel)
                panel.addView(buttons)
                dialog.setContentView(cardView)
                val w = dp(400)
                cardView.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED))
                val maxH = (activity.resources.displayMetrics.heightPixels * 0.85f).toInt()
                val h = minOf(cardView.measuredHeight, maxH)
                cardView.layoutParams = android.widget.FrameLayout.LayoutParams(w, h)
                dialog.window?.let { win ->
                    win.setLayout(w, h)
                    win.setGravity(android.view.Gravity.CENTER)
                    win.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                    win.setDimAmount(0.6f)
                }
                TvDialog.register(dialog)
                dialog.show()
                cancel.requestFocus()
                val token = generation
                val deadline = android.os.SystemClock.elapsedRealtime() + qr.expiresIn.coerceIn(1, 300) * 1000L
                var cancelled = false
                busy = true
                status = "等待手机确认扫码登录"
                changed()
                dialog.setOnDismissListener {
                    cancelled = true
                    login.cancel()
                    if (token == generation) {
                        busy = false
                        status = "已取消扫码登录"
                        changed()
                    }
                }
                fun closeQr() {
                    cancelled = true
                    dialog.setOnDismissListener(null)
                    login.cancel()
                    if (token == generation) busy = false
                    dialog.dismiss()
                }
                fun poll() {
                    if (cancelled || closed || token != generation) return
                    if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                        closeQr()
                        status = "二维码已过期，请重新扫码"
                        changed()
                        actionDialog(activity, "二维码已过期", "请刷新二维码，再用手机红果 App 扫码确认。", "刷新二维码", { qrLogin(activity) }, backToAccount = false)
                        return
                    }
                    worker.execute {
                        val result = runCatching {
                            if (login.poll()) validateAccount(login.credentials()) else null
                        }
                        main.post {
                            if (cancelled || closed || token != generation) return@post
                            result
                                .onSuccess { account ->
                                    if (account != null) {
                                        closeQr()
                                        status = "扫码已确认，正在保存登录状态"
                                        changed()
                                        task(
                                            { store.save(account.first); account },
                                            { acceptAccount(it.first, it.second) },
                                            { failure ->
                                                actionDialog(activity, "登录状态保存失败", safeError(failure), "重新扫码", { qrLogin(activity) })
                                            },
                                        )
                                    } else main.postDelayed({ poll() }, 2000)
                                }
                                .onFailure {
                                    closeQr()
                                    status = safeError(it)
                                    changed()
                                    actionDialog(activity, "扫码登录未完成", status, "重新扫码", { qrLogin(activity) })
                                }
                        }
                    }
                }
                main.postDelayed({ poll() }, 1500)
            },
        )
    }

    // ------------------------------------------------------------- 手机号登录

    /**
     * 手机号 + 验证码登录：发码 → 填码 → 换会话 → 拉资料。
     * 走官方 App 的 passport 短信通道（网页发码被滑块挡死）；滑块要求出现时引导回扫码。
     */
    private fun phoneLogin(activity: android.app.Activity) {
        phoneNumberField(activity) { raw ->
            // 境外号会用到登录平面设备身份（大陆号不用），注册一次后长期复用。
            val login = PhoneLogin(http, store.readPassportDevice()) { store.savePassportDevice(it) }
            task(
                { login.send(raw) },
                { sent -> phoneCode(activity, login, sent.maskedMobile) },
                { failure -> phoneFailed(activity, failure) },
            )
        }
    }

    /**
     * 手机号输入（区号 + 号码分栏）。左侧点「区号」弹地区选择窗（官方 14 个地区，默认中国大陆），
     * 右侧填号码。提交时拼成 `+区号 号码` 交给 [PhoneLogin.send]；大陆号拼出来是纯 11 位，走原签名路径。
     */
    private fun phoneNumberField(activity: android.app.Activity, submit: (String) -> Unit) {
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
        val countries = IntlPhone.COUNTRIES
        var index = 0
        val codeButton = TvDialog.capsuleButton(activity, "") {}
        fun renderCode() {
            val c = countries[index]
            codeButton.text = L10n.trFmt("{0} {1}", c.code, L10n.tr(c.name))
        }
        renderCode()
        val numberField =
            android.widget.EditText(activity).apply {
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                hint = L10n.tr("手机号")
                textSize = 16f
                setTextColor(TvStyle.text)
                setHintTextColor(TvStyle.muted)
                // 号码框会吞掉 LEFT；光标已在最左侧时把焦点交回区号按钮，遥控器不用先清空号码。
                setOnKeyListener { v, keyCode, event ->
                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT &&
                        event.action == android.view.KeyEvent.ACTION_DOWN &&
                        v is android.widget.EditText &&
                        v.selectionStart == 0 && v.selectionEnd == 0
                    ) {
                        codeButton.requestFocus()
                        true
                    } else {
                        false
                    }
                }
            }
        // 点左侧区号按钮 → 弹地区选择窗；选中后更新按钮文案并回到号码框。
        codeButton.setOnClickListener {
            val labels =
                countries.mapIndexed { i, c ->
                    val name = L10n.tr(c.name)
                    L10n.trFmt("{0} {1}", c.code, name) + if (i == index) "   ·   " + L10n.tr("当前") else ""
                }
            TvDialog.choose(
                activity,
                L10n.tr("选择区号"),
                labels,
                onChoice = { which -> index = which; renderCode(); numberField.requestFocus() },
                focusIndex = index,
                anchorView = codeButton,
            ).show()
        }
        val row = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(codeButton, android.widget.LinearLayout.LayoutParams(-2, -2))
            addView(numberField, android.widget.LinearLayout.LayoutParams(-1, -2).apply { leftMargin = dp(10) })
        }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(TvDialog.title(activity, L10n.tr("手机号登录")))
            addView(TvDialog.body(activity, L10n.tr("选区号并填号码，再点「发送验证码」")))
            addView(row, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        val buttons = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        val dialog = TvDialog.dialog(activity, TvDialog.card(activity, content))
        val cancel = TvDialog.capsuleButton(activity, L10n.tr("返回")) { dialog.dismiss(); showLoginDialog(activity) }
        buttons.addView(cancel, android.widget.LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
        val go = TvDialog.capsuleButton(activity, L10n.tr("发送验证码")) {}
        buttons.addView(go)
        content.addView(buttons)
        TvDialog.styleWindow(activity, dialog) { numberField.requestFocus() }
        go.setOnClickListener {
            val digits = numberField.text.toString().trim()
            if (digits.isEmpty()) return@setOnClickListener
            val c = countries[index]
            val raw = if (c.code == "+86") digits else "${c.code} $digits"
            dialog.dismiss()
            submit(raw)
        }
        dialog.show()
    }

    private fun phoneCode(activity: android.app.Activity, login: PhoneLogin, masked: String, error: String? = null) {
        phoneField(activity, "输入验证码", "验证码已发送至 $masked", error, numeric = true) { code ->
            task(
                {
                    val verified = login.verify(code)
                    // 与扫码登录同口径：在登录会话下注册设备并与账号绑定
                    val device = client.registerDevice(verified.cookie)
                        ?: throw java.io.IOException("账号设备初始化失败")
                    val next = verified.copy(deviceId = device.deviceId, installId = device.installId,
                        deviceCookie = device.cookies, deviceBound = true)
                    val account = client.profile(next)
                    store.save(next)
                    next to account
                },
                { (next, account) -> acceptAccount(next, account) },
                { failure ->
                    if (failure is PhoneLogin.Failure && failure.canRetryCode) {
                        phoneCode(activity, login, masked, safeError(failure))
                    } else {
                        phoneFailed(activity, failure)
                    }
                },
            )
        }
    }

    private fun phoneFailed(activity: android.app.Activity, failure: Throwable) {
        // 错误码 7/1106/1107 都是官方 passport 的发送频控：同号码有间隔（约 1 分钟），
        // 连续出现多半是当日次数到顶。给专属解释而不是裸错误码，按钮直达扫码登录
        // （0.37.0 台湾号用户反馈：反复收到「访问太频繁」后只能「重新填写」回到号码页，
        // 再点发送又触发限频，形成死循环）。
        val code = (failure as? PhoneLogin.Failure)?.errorCode
        val throttled = code == 7 || code == 1106 || code == 1107
        val scan = failure is PhoneLogin.Failure && failure.needsWebsite || throttled
        val message = if (throttled) {
            "官方对同一手机号的验证码发送有间隔限制，请等约 1 分钟再试；若连续出现此提示，" +
                "该号码今日的发送次数可能已达上限，建议改用扫码登录。"
        } else safeError(failure)
        val retry = if (scan) "改用扫码" else "重新填写"
        actionDialog(activity, "手机号登录未完成", message, retry, onAction = {
            if (scan) qrLogin(activity) else phoneLogin(activity)
        })
    }

    /** 单行输入弹窗：确认后回调 [submit]，空值不回调。[error] 非空时以醒目方式附在说明后。 */
    private fun phoneField(
        activity: android.app.Activity,
        title: String,
        message: String,
        error: String?,
        numeric: Boolean,
        submit: (String) -> Unit,
    ) {
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
        val field = android.widget.EditText(activity).apply {
            isSingleLine = true
            inputType =
                if (numeric) android.text.InputType.TYPE_CLASS_NUMBER
                else android.text.InputType.TYPE_CLASS_PHONE
            hint = L10n.tr(if (numeric) "6 位数字" else "13800138000 或 +区号 号码")
            textSize = 16f
            setTextColor(TvStyle.text)
            setHintTextColor(TvStyle.muted)
        }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(TvDialog.title(activity, title))
            addView(TvDialog.body(activity, if (error == null) message else "$message\n\n$error"))
            addView(field, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        val buttons = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        val dialog = TvDialog.dialog(activity, TvDialog.card(activity, content))
        val cancel = TvDialog.capsuleButton(activity, "返回") { dialog.dismiss(); showLoginDialog(activity) }
        buttons.addView(cancel, android.widget.LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(12) })
        val go = TvDialog.capsuleButton(activity, if (numeric) "登录" else "发送验证码") {}
        buttons.addView(go)
        content.addView(buttons)
        TvDialog.styleWindow(activity, dialog) { field.requestFocus() }
        go.setOnClickListener {
            val value = field.text.toString().trim()
            if (value.isEmpty()) return@setOnClickListener
            dialog.dismiss()
            submit(value)
        }
        dialog.show()
    }

    private fun validateAccount(web: AccountCredentials): Pair<AccountCredentials, CloudProfile> {
        // 设备必须在登录会话下注册（带 Cookie 打 DeviceRegister）：设备才与账号绑定，
        // plan/v1 相关推荐等个性化接口才认这个身份（裸注册设备 + Cookie 会被当匿名，2026-11-21 实测）。
        val device = client.registerDevice(web.cookie) ?: throw java.io.IOException("账号设备初始化失败")
        val next = web.copy(deviceId = device.deviceId, installId = device.installId,
            deviceCookie = device.cookies, deviceBound = true)
        val account = client.profile(next)
        return next to account
    }

    private fun acceptAccount(next: AccountCredentials, account: CloudProfile) {
        credentials = next
        profile = account
        cloudHistory = emptyList()
        historyLoaded = false
        cloudFavorites = emptyList()
        favoritesLoaded = false
        generation++
        status = "已登录，正在读取云端历史…"
        changed()
        toast(L10n.trFmt("已登录 {0}", account.nickname))
        refreshHistory()
        refreshFavorites()
    }

    private fun logout() {
        generation++
        busy = false
        credentials = null
        profile = null
        cloudHistory = emptyList()
        historyLoaded = false
        cloudFavorites = emptyList()
        favoritesLoaded = false
        http.dispatcher.cancelAll()
        status = "已退出账号"
        changed()
        worker.execute {
            val result = runCatching { store.clear() }
            main.post { toast(if (result.isSuccess) status else "清除登录态失败，请重试退出") }
        }
    }

    private fun <T> task(
        action: () -> T,
        success: (T) -> Unit,
        failure: (Throwable) -> Unit = { toast(safeError(it)) },
    ) {
        if (busy || closed) return
        busy = true
        val token = generation
        status = "正在连接红果账号…"
        changed()
        worker.execute {
            if (closed || token != generation) return@execute
            val result = runCatching(action)
            main.post {
                if (closed || token != generation) return@post
                busy = false
                result.onSuccess(success).onFailure {
                    status = safeError(it)
                    changed()
                    failure(it)
                }
            }
        }
    }

    private fun toast(value: String) {
        if (!closed) Toast.makeText(context, L10n.tr(value), Toast.LENGTH_LONG).show()
    }

    private fun safeError(error: Throwable) = when (error) {
        is java.net.SocketTimeoutException -> "账号接口连接超时，请稍后重试"
        is java.net.UnknownHostException -> "无法连接账号接口，请检查网络"
        else -> error.message.orEmpty().replace(Regex("https?://\\S+"), "[地址]").take(150).ifBlank { "账号操作失败" }
    }

    private fun changed() {
        onAccountChanged?.invoke()
    }

    /** 检测账号登录态：同步调 profile 接口验证 token 是否有效；未登录直接返回提示。 */
    fun checkAccountHealth(): String {
        val cred = credentials ?: return "未登录，跳过"
        val user = client.profile(cred)
        return L10n.trFmt("登录态有效 · {0}", user.nickname)
    }

    /** 检测云端历史接口：同步调 history 接口；未登录直接返回提示。 */
    fun checkCloudHistory(): String {
        val cred = credentials ?: return "未登录，跳过"
        val rows = client.history(cred)
        return L10n.trFmt("返回 {0} 条云端观看记录", rows.size)
    }

    // ——— 行为上报（官方推荐画像）：与手机版同口径的最小风险方案 ———
    // 位置 + 时长 + 是否完播就是「猜你喜欢」要的信号，不额外新增接口、不报曝光/点击/负反馈。

    private val reportPrefs = context.getSharedPreferences("recommend-report-v1", Context.MODE_PRIVATE)
    private val reportLock = Any()
    private val reportLast = HashMap<String, Long>()

    /** 参与官方推荐画像（上报观看进度/完播）。关掉后云端历史与收藏读取不受影响。 */
    var reportEnabled: Boolean
        get() = reportPrefs.getBoolean("enabled", true)
        set(value) { reportPrefs.edit().putBoolean("enabled", value).apply() }

    /**
     * 上报一条观看进度：同一部剧 60 秒最多一条，命中 101144 风控熔断 24 小时。
     * 失败一律静默（本地记录仍在），不影响播放。
     */
    fun reportProgress(series: Series, episodeId: String, episodeIndex: Int, position: Long, duration: Long, episodeCount: Int) {
        if (!reportEnabled) return
        val account = credentials ?: return
        val now = System.currentTimeMillis()
        if (reportPrefs.getLong("blocked_until", 0L) > now) return
        synchronized(reportLock) {
            if (now - (reportLast[series.id] ?: 0L) < REPORT_MIN_GAP_MS) return
            reportLast[series.id] = now
        }
        val row = CloudProgress(series, episodeId, episodeIndex, position.coerceAtLeast(0), duration.coerceAtLeast(0), now, episodeCount)
        worker.execute {
            runCatching { client.upload(account, row, episodeCount.coerceAtLeast(episodeIndex + 1)) }
                .onFailure { failure ->
                    if (failure.message.orEmpty().contains("101144")) {
                        reportPrefs.edit().putLong("blocked_until", System.currentTimeMillis() + REPORT_BLOCK_MS).apply()
                        Log.w("HongguoTV", "推荐上报命中风控，熔断 24h（本机不再上报）", failure)
                    } else {
                        Log.w("HongguoTV", "推荐上报失败", failure)
                    }
                }
        }
    }

    private companion object {
        const val REPORT_MIN_GAP_MS = 60_000L
        const val REPORT_BLOCK_MS = 24 * 60 * 60 * 1000L
    }

    fun destroy() {
        onAccountChanged = null
        closed = true
        generation++
        seasonChecks.clear()
        http.dispatcher.cancelAll()
        worker.execute {
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
        worker.shutdown()
    }
}
