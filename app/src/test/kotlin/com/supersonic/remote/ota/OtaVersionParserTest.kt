package com.supersonic.remote.ota

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtaVersionParserTest {
    private val sampleHash = "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0"

    @Test
    fun parseSemVer_validAndInvalid() {
        val v1 = OtaVersionParser.parseSemVer("v0.2.0")
        assertNotNull(v1)
        assertEquals(0, v1!!.major)
        assertEquals(2, v1.minor)
        assertEquals(0, v1.patch)

        val v2 = OtaVersionParser.parseSemVer("1.10.3")
        assertNotNull(v2)
        assertTrue(v2!! > v1)

        assertNull(OtaVersionParser.parseSemVer("rom-20261226"))
        assertNull(OtaVersionParser.parseSemVer("invalid"))
        assertNull(OtaVersionParser.parseSemVer("1.2"))
    }

    @Test
    fun parseRomVersion_validAndComparison() {
        val r1 = OtaVersionParser.parseRomVersion("rom-20261226")
        val r2 = OtaVersionParser.parseRomVersion("20261226-2")
        val r3 = OtaVersionParser.parseRomVersion("rom-20270101")
        assertNotNull(r1)
        assertNotNull(r2)
        assertNotNull(r3)
        assertTrue(r2!! > r1!!)
        assertTrue(r3!! > r2)
        assertNull(OtaVersionParser.parseRomVersion("v1.0.0"))
        assertNull(OtaVersionParser.parseRomVersion("rom-2026"))
    }

    @Test
    fun parseSha256_supportsDigestAndSha256sum() {
        assertEquals(sampleHash, OtaVersionParser.parseSha256("sha256:$sampleHash"))
        assertEquals(sampleHash, OtaVersionParser.parseSha256("$sampleHash  SupersonicRemote.apk\n"))
        assertEquals(sampleHash, OtaVersionParser.parseSha256(sampleHash.uppercase()))
        assertNull(OtaVersionParser.parseSha256("sha256:short"))
        assertNull(OtaVersionParser.parseSha256(null))
        assertNull(OtaVersionParser.parseSha256(""))
    }

    @Test
    fun selectLatestAppAndRom_independentTagNamespaces() {
        val releases = listOf(
            GithubReleaseDto(
                tag_name = "v0.3.0",
                name = "App 0.3.0",
                body = "New UI",
                assets = listOf(
                    GithubAssetDto(
                        name = "SupersonicRemote.apk",
                        size = 6_500_000L,
                        browser_download_url = "https://example.com/SupersonicRemote.apk",
                    ),
                    GithubAssetDto(
                        name = "SupersonicRemote.apk.sha256",
                        size = 90L,
                        browser_download_url = "https://example.com/SupersonicRemote.apk.sha256",
                    ),
                ),
            ),
            GithubReleaseDto(
                tag_name = "rom-20261228",
                name = "ROM 2026-12-28",
                body = "Updated su",
                assets = listOf(
                    GithubAssetDto(
                        name = "ev_supersonic_remote-4.4.4-ota.zip",
                        size = 107_000_000L,
                        browser_download_url = "https://example.com/rom.zip",
                        digest = "sha256:$sampleHash",
                    ),
                ),
            ),
            GithubReleaseDto(
                tag_name = "v0.4.0",
                draft = true,
                assets = listOf(
                    GithubAssetDto(name = "SupersonicRemote.apk", browser_download_url = "https://example.com/draft.apk"),
                ),
            ),
            GithubReleaseDto(
                tag_name = "rom-20270115",
                prerelease = true,
                assets = listOf(
                    GithubAssetDto(name = "beta.zip", browser_download_url = "https://example.com/beta.zip"),
                ),
            ),
        )

        val appCand = OtaVersionParser.selectLatestAppRelease(releases, OtaVersionParser.parseSemVer("0.2.0"))
        assertNotNull(appCand)
        assertEquals("v0.3.0", appCand!!.tagName)
        assertTrue(appCand.isNewer)
        assertEquals("https://example.com/SupersonicRemote.apk.sha256", appCand.sha256AssetUrl)

        val appUpToDate = OtaVersionParser.selectLatestAppRelease(releases, OtaVersionParser.parseSemVer("0.3.0"))
        assertFalse(appUpToDate!!.isNewer)

        val romCand = OtaVersionParser.selectLatestRomRelease(releases, OtaVersionParser.parseRomVersion("20261222"))
        assertNotNull(romCand)
        assertEquals("rom-20261228", romCand!!.tagName)
        assertTrue(romCand.isNewer)
        assertEquals(sampleHash, romCand.inlineSha256)

        val romUpToDate = OtaVersionParser.selectLatestRomRelease(releases, OtaVersionParser.parseRomVersion("20261228"))
        assertFalse(romUpToDate!!.isNewer)
    }

    @Test
    fun buildOpenRecoveryScript_usesSdcardDownloadAndRejectsTraversal() {
        val script = OtaVersionParser.buildOpenRecoveryScript("ev_supersonic_remote-4.4.4-ota.zip")
        assertEquals(
            "install /sdcard/Download/ev_supersonic_remote-4.4.4-ota.zip\nwipe dalvik\n",
            script,
        )
        assertEquals(
            "install /sdcard/Download/ota.zip\nwipe dalvik\n",
            OtaVersionParser.buildOpenRecoveryScript("../evil/ota.zip"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun buildOpenRecoveryScript_rejectsNonZip() {
        OtaVersionParser.buildOpenRecoveryScript("SupersonicRemote.apk")
    }
}
