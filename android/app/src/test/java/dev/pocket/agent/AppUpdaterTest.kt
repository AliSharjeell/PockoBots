package dev.pocket.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun semverComparisonDetectsNewerReleases() {
        assertTrue(AppUpdater.isNewerVersion("0.2", "v0.3"))
        assertTrue(AppUpdater.isNewerVersion("0.2", "v0.2.1"))
        assertTrue(AppUpdater.isNewerVersion("0.2.0", "0.10.0"))
        assertFalse(AppUpdater.isNewerVersion("0.2", "v0.2"))
        assertFalse(AppUpdater.isNewerVersion("0.3", "v0.2.9"))
        assertFalse(AppUpdater.isNewerVersion("0.2.0", "v0.2"))
    }

    @Test
    fun selectsStandardAndMobileUseAssetsWithChecksums() {
        val stdHash = "a".repeat(64)
        val mobHash = "b".repeat(64)
        val notes = "Checksums:\n$stdHash  pockobots-v0.3-debug.apk\n$mobHash  pockobots-mobileuse-v0.3-debug.apk"
        val (standard, mobileUse) = AppUpdater.selectAssets(
            listOf(
                AppUpdater.RawAsset(
                    "pockobots-v0.3-debug.apk",
                    "https://github.com/AliSharjeell/PockoBots/releases/download/v0.3/pockobots-v0.3-debug.apk",
                    524288000L
                ),
                AppUpdater.RawAsset(
                    "pockobots-mobileuse-v0.3-debug.apk",
                    "https://github.com/AliSharjeell/PockoBots/releases/download/v0.3/pockobots-mobileuse-v0.3-debug.apk",
                    530000000L
                ),
                AppUpdater.RawAsset(
                    "evil.apk",
                    "https://evil.example.com/evil.apk",
                    1234L
                )
            ),
            notes
        )
        assertNotNull(standard)
        assertNotNull(mobileUse)
        assertEquals("pockobots-v0.3-debug.apk", standard!!.name)
        assertEquals(stdHash, standard.expectedSha256)
        assertEquals("pockobots-mobileuse-v0.3-debug.apk", mobileUse!!.name)
        assertEquals(mobHash, mobileUse.expectedSha256)
        val release = AppUpdater.ReleaseInfo("v0.3", "PockoBots v0.3", notes, AppUpdater.RELEASES_PAGE_URL, standard, mobileUse)
        assertEquals(mobileUse, release.assetFor(true))
        assertEquals(standard, release.assetFor(false))
    }

    @Test
    fun onlyAllowsOfficialGitHubHttpsDownloadUrls() {
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://github.com/AliSharjeell/PockoBots/releases/download/v0.3/pockobots-v0.3-debug.apk"))
        assertTrue(AppUpdater.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset-123/file.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("http://github.com/AliSharjeell/PockoBots/releases/download/v0.3/a.apk"))
        assertFalse(AppUpdater.isAllowedDownloadUrl("https://evil.example.com/pockobots.apk"))
    }
}
