package com.hongguotv.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

class AppUpdatesTest {
    private val bytes = "signed-apk-test-bytes".toByteArray()
    private fun json() = JSONObject().put("schema", 1).put("packageName", "com.hongguotv.nativeapp")
        .put("versionCode", 10001).put("versionName", "0.9.0+1").put("minSdk", 21).put("tag", "kotlin-v0.9.0-build.1")
        .put("apk", JSONObject().put("name", "hongguotv-kotlin-0.9.0-build.1-android5.apk").put("size", bytes.size)
            .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }))
    private fun update() = AppUpdate.parse(json().toString())
    private fun withFile(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("update-test").toFile()
        try { block(File(dir, "update.apk")) } finally { dir.deleteRecursively() }
    }
    @Test fun onlyHigherCompatibleVersionsAreUpdates() {
        val update = update()
        assertTrue(update.newerThan(9, 26)); assertFalse(update.newerThan(10001, 36)); assertFalse(update.newerThan(10002, 36)); assertFalse(update.newerThan(9, 20))
    }
    @Test fun preferredNameIsOptionalAndTriedFirst() {
        // 过渡期：清单 apk.name 仍带 -android8（老客户端），preferredName 指向无后缀那份（新客户端）
        val dual = json().put("minSdk", 21)
        dual.getJSONObject("apk").apply {
            put("name", "hongguotv-kotlin-0.37.3-android8.apk")
            put("preferredName", "hongguotv-kotlin-0.37.3.apk")
        }
        val parsed = AppUpdate.parse(dual.toString())
        assertEquals("hongguotv-kotlin-0.37.3.apk", parsed.preferredName)
        assertEquals(listOf(
            "https://github.com/jycao2/hongguoTV/releases/download/kotlin-v0.9.0-build.1/hongguotv-kotlin-0.37.3.apk",
            "https://github.com/jycao2/hongguoTV/releases/download/kotlin-v0.9.0-build.1/hongguotv-kotlin-0.37.3-android8.apk"
        ), parsed.downloadUrls)
        // 没有 preferredName：只按清单名下载
        assertNull(update().preferredName)
        assertEquals(listOf(update().downloadUrl), update().downloadUrls)
        // 格式不合法的 preferredName 直接忽略，不能让整份清单解析失败
        val bad = json()
        bad.getJSONObject("apk").put("preferredName", "../../evil.apk")
        val tolerated = AppUpdate.parse(bad.toString())
        assertNull(tolerated.preferredName)
        assertEquals(tolerated.fileName, tolerated.downloadUrls.single().substringAfterLast('/'))
    }

    @Test fun acceptBothAndroid5AndAndroid8ApkNames() {
        // 0.28.0 及更早的存量客户端只发布过 -android8.apk 清单，minSdk 下探后改用 -android5.apk；
        // 解析必须两种后缀都收，否则总有一批存量客户端「更新信息格式不正确」
        val old = json().put("minSdk", 26)
        old.getJSONObject("apk").put("name", "hongguotv-kotlin-0.9.0-build.1-android8.apk")
        assertEquals("hongguotv-kotlin-0.9.0-build.1-android8.apk", AppUpdate.parse(old.toString()).fileName)
        assertEquals("hongguotv-kotlin-0.9.0-build.1-android5.apk", update().fileName)
        // 0.33.0 起单包：声明 minSdk 21 + 沿用 -android8.apk 命名，这个组合必须能解析
        val single = json()
        single.getJSONObject("apk").put("name", "hongguotv-kotlin-0.9.0-build.1-android8.apk")
        val parsed = AppUpdate.parse(single.toString())
        assertEquals(21, parsed.minSdk)
        assertEquals("hongguotv-kotlin-0.9.0-build.1-android8.apk", parsed.fileName)
        assertTrue(parsed.newerThan(9, 21))   // Android 5.0 也能收到更新
        assertFalse(parsed.newerThan(9, 20))  // Android 4.4 仍然不推
        val o = json(); o.getJSONObject("apk").put("name", "hongguotv-kotlin-0.9.0-build.1-android7.apk")
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(o.toString()) }
    }
    @Test fun acceptPlainApkNameWithoutAndroidSuffix() {
        // 0.37.1 起文件名后缀可选：将来去掉 -android8 时新版客户端仍能解析。
        // 本次发布仍带后缀，老客户端照常升级；真正切换要等新版普及。
        val plain = json(); plain.getJSONObject("apk").put("name", "hongguotv-kotlin-0.9.0-build.1.apk")
        assertEquals("hongguotv-kotlin-0.9.0-build.1.apk", AppUpdate.parse(plain.toString()).fileName)
        assertEquals("https://github.com/jycao2/hongguoTV/releases/download/kotlin-v0.9.0-build.1/hongguotv-kotlin-0.9.0-build.1.apk", AppUpdate.parse(plain.toString()).downloadUrl)
        // 错误后缀仍必须拒绝：不能让「无后缀」分支把 -android7 当成版本号的一部分吞掉
        val bad = json(); bad.getJSONObject("apk").put("name", "hongguotv-kotlin-0.9.0-build.1-android7.apk")
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(bad.toString()) }
    }
    @Test fun downloadUrlUsesOnlyFixedRepositoryAndValidatedNames() {
        assertEquals("https://github.com/jycao2/hongguoTV/releases/download/kotlin-v0.9.0-build.1/hongguotv-kotlin-0.9.0-build.1-android5.apk", update().downloadUrl)
        for (value in listOf("../../bad.apk", "evil.apk", "https://example.com/evil.apk", "hongguotv-kotlin-1/2-android5.apk")) {
            val o = json(); o.getJSONObject("apk").put("name", value)
            assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(o.toString()) }
        }
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(json().put("tag", "../../other").toString()) }
    }
    @Test fun rejectOtherPackageAndInvalidSchema() {
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(json().put("packageName", "other.app").toString()) }
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(json().put("schema", 2).toString()) }
    }
    @Test fun enforceVersionSizeAndChecksumBounds() {
        for (code in listOf(0L, -1L, Int.MAX_VALUE.toLong()+1)) assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(json().put("versionCode", code).toString()) }
        for (size in listOf(0L, -1L, AppUpdate.MAX_APK_BYTES+1)) {
            val o = json(); o.getJSONObject("apk").put("size", size)
            assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(o.toString()) }
        }
        val o = json(); o.getJSONObject("apk").put("sha256", "invalid")
        assertThrows(IllegalArgumentException::class.java) { AppUpdate.parse(o.toString()) }
    }
    @Test fun verifiedDownloadAtomicallyReplacesOldFile() = withFile { file ->
        file.writeText("previous"); val progress = mutableListOf<Int>()
        UpdateFiles.receive(ByteArrayInputStream(bytes), file, update(), progress::add)
        assertTrue(UpdateFiles.verify(file, update())); assertEquals(100, progress.last()); assertFalse(File(file.path+".part").exists())
    }
    @Test fun truncatedDownloadPreservesPreviousFile() = withFile { file ->
        file.writeText("previous")
        assertThrows(IOException::class.java) { UpdateFiles.receive(ByteArrayInputStream(bytes.copyOf(4)), file, update()) }
        assertEquals("previous", file.readText()); assertFalse(File(file.path+".part").exists())
    }
    @Test fun oversizedDownloadIsRejectedAndRemoved() = withFile { file ->
        assertThrows(IOException::class.java) { UpdateFiles.receive(ByteArrayInputStream(bytes+byteArrayOf(1)), file, update()) }
        assertFalse(file.exists()); assertFalse(File(file.path+".part").exists())
    }
    @Test fun checksumMismatchCannotBecomeInstallableFile() = withFile { file ->
        val corrupt = bytes.copyOf(); corrupt[0] = 0
        assertThrows(IOException::class.java) { UpdateFiles.receive(ByteArrayInputStream(corrupt), file, update()) }
        assertFalse(file.exists()); assertFalse(File(file.path+".part").exists())
    }
    @Test fun interruptedDownloadCleansUpPartialFile() = withFile { file ->
        Thread.currentThread().interrupt()
        try { assertThrows(IOException::class.java) { UpdateFiles.receive(ByteArrayInputStream(bytes), file, update()) } }
        finally { Thread.interrupted() }
        assertFalse(file.exists()); assertFalse(File(file.path+".part").exists())
    }
    @Test fun cacheMustStillMatchExpectedContent() = withFile { file ->
        file.writeBytes(bytes); assertTrue(UpdateFiles.verify(file, update()))
        file.writeBytes(ByteArray(bytes.size)); assertFalse(UpdateFiles.verify(file, update()))
    }
}
