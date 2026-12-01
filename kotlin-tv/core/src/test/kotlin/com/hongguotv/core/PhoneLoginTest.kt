// SPDX-License-Identifier: GPL-3.0-only
package com.hongguotv.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLoginTest {
    @Test
    fun parsesMainlandNumber() {
        assertEquals("13800138000", PhoneLogin.parse("13800138000"))
        assertEquals("13800138000", PhoneLogin.parse(" 138-0013-8000 "))
    }

    @Test
    fun parsesInternationalNumber() {
        assertEquals("+886 912345678", PhoneLogin.parse("+886 0912345678"))
        assertEquals("+886 912345678", PhoneLogin.parse("+886-912345678"))
        assertEquals("+1 2345678", PhoneLogin.parse("+1 2345678"))
    }

    @Test
    fun formatsValidateShapes() {
        assertEquals("13800138000", PhoneLogin.format("86", "13800138000"))
        assertEquals("+886 912345678", PhoneLogin.format("886", "0912345678"))
    }

    @Test
    fun rejectsBadNumbers() {
        for (bad in listOf("23800138000", "1380013800", "+886", "abc", "+886 123")) {
            try {
                PhoneLogin.parse(bad)
                throw AssertionError("「$bad」不应通过校验")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message.orEmpty().isNotBlank())
            }
        }
    }

    @Test
    fun verifyRequiresSendFirst() {
        val login = PhoneLogin(okhttp3.OkHttpClient())
        try {
            login.verify("123456")
            throw AssertionError("未发码就验码应当被拒绝")
        } catch (expected: IllegalStateException) {
            assertEquals("请先获取验证码", expected.message)
        }
    }

    /** 境外分支的设备 query 必须与参照实现同构：20 项字段 + 4 项设备身份。 */
    @Test
    fun intlDeviceQueryCarriesDeviceIdentity() {
        val device =
            PassportSession(
                deviceId = "1905892595378490",
                installId = "1905892595382586",
                cdid = "cdid-1",
                openudid = "open-1",
            )
        val query = PassportClient.deviceQuery(device)
        assertEquals("1905892595378490", query["device_id"])
        assertEquals("1905892595382586", query["iid"])
        assertEquals("cdid-1", query["cdid"])
        assertEquals("open-1", query["openudid"])
        // 境外路径用 aston314 的 7.3.5.32 口径，不再是播放平面的 7.3.9.32
        assertEquals("7.3.5.32", query["version_name"])
        assertEquals("73532", query["version_code"])
        assertEquals(22, query.size)
    }

    @Test
    fun intlDeviceQueryWithoutDeviceKeepsBaseOnly() {
        val query = PassportClient.deviceQuery(null)
        assertEquals(18, query.size)
        assertTrue(!query.containsKey("device_id"))
        assertTrue(!query.containsKey("iid"))
    }
}
