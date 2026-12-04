// SPDX-License-Identifier: GPL-3.0-only
// Ported from tsukiyo-zero/hongguoTV PhoneLogin.kt with fixes from OOIUa/hongguo-android
// AppPhoneLogin (both GPL-3.0-only): security.snssdk.com host, the official App's fixed
// device identity, device_id/iid kept out of the query, no cookie replay, sms_login first.
package com.hongguotv.core

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * 手机号 + 验证码登录：走官方 App 的 passport 短信通道（网页发码通道已被滑块挡死，不绕）。
 *
 * * [send]：用官方 App 的固定设备身份发码；同一号码在平台冷却期内不允许重发。
 * * [verify]：同一验证码按顺序尝试 passport 的几个登录端点，第一个明确结果即停；
 *   平台在 `Set-Cookie` 下发 `sessionid` 即成功。换到的会话绑定这台设备，
 *   之后账号接口的 Cookie 与签名都用它。
 *
 * 一个实例对应一次登录会话；重新发码会重置整个会话。
 */
class PhoneLogin(
    private val http: OkHttpClient,
    /**
     * 境外号用的登录平面设备身份，为空则首次境外请求前现场注册一个。
     * 大陆号不使用它（大陆走固定公开样本，换注册设备会被判 2046）。
     */
    private val intlDevice: PassportSession? = null,
    /** 注册出新设备时回调，调用方持久化后下次登录不必重注册。 */
    private val onIntlDevice: ((PassportSession) -> Unit)? = null,
) {
    private var mobile = ""
    private var ticket = ""
    private var sent = false
    private var nextSmsAt = 0L
    private val cookies = linkedMapOf<String, String>()
    private val submittedCodes = mutableSetOf<String>()

    /** 本次会话用的境外设备身份；懒注册，只影响境外分支。 */
    private var device: PassportSession? = intlDevice?.takeIf { it.registered }

    /** 平台拒绝时的可读原因，界面直接显示 [message]。[needsWebsite] 表示只有官方页面能完成的验证（如滑块）。 */
    class Failure(
        message: String,
        val errorCode: Int? = null,
        val canRetryCode: Boolean = false,
        val needsWebsite: Boolean = false,
    ) : Exception(message)

    /** [maskedMobile] 是回显用的打码号码（如 `138****5678`）。 */
    data class Sent(val maskedMobile: String, val retrySeconds: Int)

    fun send(raw: String): Sent {
        check(System.currentTimeMillis() >= nextSmsAt) { "请等待短信冷却后再试" }
        mobile = parse(raw)
        sent = false
        ticket = ""
        cookies.clear()
        submittedCodes.clear()
        val reply =
            call(
                "/passport/mobile/send_code/v1/",
                mapOf("mobile" to mobile, "type" to LOGIN_CODE_TYPE),
                form = false,
            )
        val data = reply.optJSONObject("data") ?: JSONObject()
        if (needsWebsite(data)) throw Failure("平台要求滑块等额外验证，电视上完成不了；请改用扫码登录", needsWebsite = true)
        if (reply.optString("message") != "success") throw failure(data)
        ticket = data.optString("mobile_ticket")
        val retry = data.optInt("retry_time", 60).coerceIn(1, 3600)
        nextSmsAt = System.currentTimeMillis() + retry * 1000L
        sent = true
        val digits = mobile.substringAfter(' ')
        val masked = if (digits.length >= 7) digits.take(3) + "****" + digits.takeLast(4) else "你的手机"
        return Sent(masked, retry)
    }

    fun verify(code: String): AccountCredentials {
        check(sent) { "请先获取验证码" }
        require(code.matches(Regex("[0-9]{4,8}"))) { "请输入 4—8 位验证码" }
        // 同一验证码最多提交一次：响应丢失也不重放，平台把重复提交当攻击。
        if (!submittedCodes.add(code)) throw Failure("这个验证码已提交过，请输入新的验证码", canRetryCode = true)
        sent = false
        var sawExpired = false
        for ((path, form) in VERIFY_ATTEMPTS) {
            val reply =
                call(
                    path,
                    mapOf("mobile" to mobile, "code" to code, "type" to LOGIN_CODE_TYPE, "mobile_ticket" to ticket),
                    form,
                )
            if (cookies.containsKey("sessionid") || cookies.containsKey("sessionid_ss")) return credentials()
            val data = reply.optJSONObject("data") ?: continue
            // 每次尝试后平台可能下发新 ticket，后面的端点用最新的。
            data.optString("mobile_ticket").takeIf { it.isNotBlank() }?.let { ticket = it }
            when (data.optInt("error_code", 0)) {
                // 0 / 1：这个端点不吃未登录会话，换下一个端点再试。
                0 -> continue
                1 -> { sawExpired = true; continue }
                else -> {
                    val f = failure(data)
                    sent = f.canRetryCode
                    throw f
                }
            }
        }
        throw Failure(
            if (sawExpired) "登录会话已失效，请重新获取验证码" else "登录没有成功，平台没有下发登录态",
            if (sawExpired) 1 else null,
        )
    }

    private fun credentials() = AccountCredentials(
        cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" },
        DEVICE_ID,
        INSTALL_ID,
        mapOf("device_id" to DEVICE_ID, "iid" to INSTALL_ID),
    )

    /**
     * 带官方 App 设备身份签名发一次 passport 请求；`Set-Cookie` 只收不发
     * （把发码阶段的 cookie 回放到登录端点会被判异常会话）。
     *
     * 分流：大陆号（`mobile` 为纯数字）走原 branch-0 签名，字节不变；
     * 境外号（`+区号 号码`）走 [callInternational] 的 mode4 签名，两条路径互不污染。
     */
    private fun call(path: String, params: Map<String, String>, form: Boolean): JSONObject {
        if (mobile.startsWith("+")) return callInternational(path, params)
        val device =
            LinkedHashMap(VendorConstants.device).apply {
                put("device_id", DEVICE_ID)
                put("iid", INSTALL_ID)
                for (key in listOf("version_code", "manifest_version_code", "update_version_code", "pv_player")) put(key, "73932")
                put("version_name", "7.3.9.32")
            }
        val passport = mapOf("aid" to "8662", "app_name" to "novelread", "device_platform" to "android") + params.filterValues { it.isNotBlank() }
        val payload = if (form) Signer.encode(passport).toByteArray() else null
        // 官方 App 把设备身份放在签名里而不是 query；query 里带 device_id/iid 会被判异常设备。
        val query = device.filterKeys { it != "device_id" && it != "iid" }
        val signed = Signer(device = device).sign(PASSPORT + path, if (form) query else query + passport, payload)
        val request = Request.Builder().url(signed.url)
        signed.headers.forEach { (k, v) -> request.header(k, v) }
        if (payload != null) request.post(payload.toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        return executePassport(request)
    }

    /**
     * 境外号 passport 请求：mode4 签名（无 Medusa、标准 RC4 Gorgon）+ 号码线格式。
     *
     * 请求形态逐项对齐 aston314/hongguo-tv（他家台湾号能发通），2026-12-01 前我们的境外分支
     * 只有签名头，缺 UA / Accept / Sdk-Version / Passport-Sdk-Version / X-SS-DP / X-Tt-Store-Region
     * / Lc / X-Vc-Bdturing-Sdk-Version，form 也缺 account_sdk_source / passport_support_flow，
     * query 用的是固定公开样本且不带设备身份 —— 平台对这套形态一律回错误码 7（笼统风控拒绝，
     * 不是号码频控，假号也回 7）。
     *
     * 大陆分支（[call]）一个字节都不走这里，改这里不影响大陆号登录。
     */
    private fun callInternational(path: String, params: Map<String, String>): JSONObject {
        val device = ensureIntlDevice()
        // 号码、验证码、type、票据按官方 v1.2.4 口径逐字节 XOR 5 后 hex；mix_mode=1 告知平台。
        val wireParams =
            LinkedHashMap<String, String>().apply {
                put("account_sdk_source", "app")
                put("passport_support_flow", "captcha,verify")
                put("mix_mode", "1")
                // 发码额外要求这两项（aston314 sendCode）
                if (path.contains("send_code")) {
                    put("auto_read", "0")
                    put("unbind_exist", "34")
                }
                params.forEach { (key, value) ->
                    if (value.isBlank()) return@forEach
                    // 参照实现只在发码时带 type；验码端点不带（多一个字段就偏离形态）
                    if (key == "type" && !path.contains("send_code")) return@forEach
                    put(
                        key,
                        when (key) {
                            "mobile" -> IntlPhone.xorWire(IntlPhone.wire(value))
                            "code", "type", "mobile_ticket" -> IntlPhone.xorWire(value)
                            else -> value
                        },
                    )
                }
            }
        // body 只放表单字段（aid / app_name / device_platform 在 query 里，参照实现同样不重复），
        // 键按字典序编码——Go 的 url.Values.Encode 就是排序输出。
        val body = Signer.encode(wireParams.toSortedMap()).toByteArray()
        // 设备身份放 query（aston314 passportQuery），签名用的也是这份 query。
        val (query, headers) = IntlPhone.signInternational(PassportClient.deviceQuery(device), body, System.currentTimeMillis())
        val request = Request.Builder().url("$PASSPORT$path?$query")
        // 全量 passport 头（aston314 requestWithSignatureHeaders，/passport/ 前缀分支）
        request.header("User-Agent", PassportClient.UA)
        request.header("Accept", "application/json")
        request.header("X-XS-From-Web", "0")
        request.header("Sdk-Version", "2")
        request.header("Passport-Sdk-Version", "5051452")
        request.header("X-SS-DP", "8662")
        // 设备注册下发的 Cookie（install_id / store-region / ttreq / odin_tt）要回放，
        // 参照实现每次请求都带上会话 Cookie；不带等于「注册完又当作新设备」。
        val jar = LinkedHashMap<String, String>().apply { putAll(device.cookies); putAll(cookies) }
        request.header("X-Tt-Store-Region", jar["store-region"] ?: "cn")
        request.header("X-Tt-Store-Region-Src", "did")
        request.header("X-Vc-Bdturing-Sdk-Version", "4.0.3.cn")
        request.header("Lc", "101")
        headers.forEach { (k, v) -> request.header(k, v) }
        if (jar.isNotEmpty()) request.header("Cookie", jar.entries.joinToString("; ") { "${it.key}=${it.value}" })
        request.post(body.toRequestBody("application/x-www-form-urlencoded; charset=UTF-8".toMediaType()))
        return executePassport(request)
    }

    /** 境外分支的设备身份：有传入的已注册会话就用它，否则现场注册一次并回调持久化。 */
    private fun ensureIntlDevice(): PassportSession {
        device?.takeIf { it.registered }?.let { return it }
        val registered =
            try {
                PassportClient(http, PassportSession()).registerDevice()
            } catch (e: Exception) {
                // 注册失败是本地网络/服务问题，不能让它以英文异常冒到界面上
                throw Failure("境外号登录初始化失败（${e.message ?: "设备注册未完成"}），请稍后重试或改用扫码登录")
            }
        device = registered
        onIntlDevice?.invoke(registered)
        return registered
    }

    /** 最近一次 passport 响应原文（诊断用，探针打印风控判定依据）。 */
    var lastReply: String? = null
        private set

    /** 统一的响应处理：只收 Set-Cookie，不外发；解析失败回 http 状态码。 */
    private fun executePassport(builder: Request.Builder): JSONObject =
        http.newCall(builder.build()).execute().use { response ->
            response.headers("Set-Cookie").forEach { line ->
                val pair = line.substringBefore(';')
                val name = pair.substringBefore('=').trim()
                val value = pair.substringAfter('=', "").trim()
                if (name.isNotEmpty() && value.isNotEmpty()) cookies[name] = value
            }
            val text = cloudResponse(response)
            lastReply = text
            runCatching { JSONObject(text) }
                .getOrElse { JSONObject().put("http", response.code) }
        }

    private fun needsWebsite(data: JSONObject) =
        data.has("verify_center_decision_conf") || data.optString("captcha").isNotBlank() || data.optInt("error_code", 0) == 1105

    private fun failure(data: JSONObject): Failure {
        val code = data.optInt("error_code", -1)
        val website = needsWebsite(data)
        val message = when {
            website -> "平台要求滑块等额外验证，电视上完成不了；请改用扫码登录"
            code == 1102 || code == 1202 -> "验证码有误，请检查后重新输入"
            code == 1103 || code == 1104 -> "验证码已失效，请重新获取后再试"
            code == 1106 || code == 1107 -> "请求过于频繁，请稍后再试"
            code == 1203 -> "错误次数过多或验证码已过期，请重新获取验证码"
            else -> data.optString("description").ifBlank { "手机号登录失败，请稍后重试" }
        }
        return Failure("$message（错误码 $code）", code, !website && (code == 1102 || code == 1202), website)
    }

    companion object {
        /** 官方 App 的 passport 域名；`is.snssdk.com` 对短信登录回 2046。 */
        private const val PASSPORT = "https://security.snssdk.com"

        /**
         * 官方 App 短信登录用的固定设备身份（公开抓包样本）。
         * 平台要求发码与验码的设备就是这个；新注册的设备会被判 2046。
         */
        private const val DEVICE_ID = "1905892595378490"
        private const val INSTALL_ID = "1905892595382586"

        /** 实测 24 = 登录验证码；1 / 3 是绑定 / 换绑手机号。 */
        private const val LOGIN_CODE_TYPE = "24"

        /** 端点顺序即尝试顺序：`sms_login` 系列吃未登录会话；`validate_code` 是登录后校验，放最后兜底。 */
        private val VERIFY_ATTEMPTS = listOf(
            "/passport/mobile/sms_login/" to true,
            "/passport/mobile/sms_login_only/" to true,
            "/passport/mobile/sms_login_continue/" to true,
            "/passport/mobile/validate_code/v1/" to false,
            "/passport/mobile/validate_code/v1/" to true,
        )

        /**
         * 区号 + 号码 → 平台认的手机号；不合格抛 [IllegalArgumentException]，[Throwable.message] 可直接显示。
         *
         * * 大陆（86）：1 开头 11 位，原样发；
         * * 境外：`+区号 号码`（区号后一个空格，去掉本地开头的 0），长度按 E.164。
         */
        fun format(countryCode: String, number: String): String {
            val cc = countryCode.filter(Char::isDigit)
            val rawDigits = number.filter(Char::isDigit)
            // 大陆号以 1 开头，不会带前导 0；等价于原 writeDigits，行为逐字不变。
            if (cc == "86") {
                require(rawDigits.matches(Regex("1\\d{10}"))) { "大陆手机号是 1 开头的 11 位数字" }
                return rawDigits
            }
            // 日韩号码的 0 是国内长途前缀，官方 v1.2.4 线格式保留（090… / 010…）；
            // 其它地区（港台新马等）习惯写法的前导 0 不属于 E.164，去掉。
            val digits = if (cc == "81" || cc == "82") rawDigits else rawDigits.removePrefix("0")
            require(cc.matches(Regex("[1-9]\\d{0,2}"))) { "区号是 1–3 位数字" }
            require(digits.length >= 4 && cc.length + digits.length <= 15) { "号码长度不对：区号加号码最多 15 位" }
            return "+$cc $digits"
        }

        /** 一整串的写法：`13800138000`（大陆），或 `+区号 号码` / `+区号-号码`（如 `+886 0912345678`）。 */
        fun parse(raw: String): String {
            val text = raw.trim()
            if (!text.startsWith("+")) return format("86", text)
            val cc = text.drop(1).takeWhile(Char::isDigit)
            val rest = text.drop(1 + cc.length)
            require(rest.firstOrNull() == '-' || rest.firstOrNull() == ' ') { "境外号码写成 +区号 号码，如 +886 0912345678" }
            return format(cc, rest)
        }
    }
}
