package com.allfiles.app.update

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class VersionsTest {

    @Test fun newerByCode() {
        assertTrue(Versions.isNewer(2, 1))
        assertFalse(Versions.isNewer(1, 1))
        assertFalse(Versions.isNewer(1, 2))
    }

    @Test fun compareNamesNumberByNumber() {
        assertTrue(Versions.compareNames("1.2.10", "1.2.9") > 0)
        assertTrue(Versions.compareNames("v1.0", "1.0.1") < 0)
        assertEquals(0, Versions.compareNames("2.0", "2.0.0"))
    }

    @Test fun apkNameMustBePlain() {
        assertTrue(Versions.safeApkName("AllFiles-1.2.0.apk"))
        assertFalse(Versions.safeApkName("../evil.apk"))
        assertFalse(Versions.safeApkName("https://example.com/a.apk"))
        assertFalse(Versions.safeApkName("AllFiles.zip"))
    }

    @Test fun sha256Hex() {
        val d = MessageDigest.getInstance("SHA-256").digest("abc".toByteArray())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Versions.sha256Hex(d))
    }

    @Test fun parsesVersionJson() {
        val info = Json { ignoreUnknownKeys = true }.decodeFromString(
            UpdateInfo.serializer(),
            """{"versionCode":3,"versionName":"0.3.0","apkName":"AllFiles-0.3.0.apk","sha256":"${"a".repeat(64)}","extra":true}""",
        )
        assertEquals(3, info.versionCode)
        assertEquals(28, info.minSdk)
    }
}
