package app.vikey.update

import org.junit.Assert.*
import org.junit.Test

class UpdateCheckerTest {
    @Test fun comparesSemanticVersionsAccurately() {
        assertTrue(UpdateChecker.isNewerVersion("v1.0.38", "1.0.37"))
        assertTrue(UpdateChecker.isNewerVersion("1.1.0", "1.0.99"))
        assertTrue(UpdateChecker.isNewerVersion("2.0.0", "1.9.9"))
        assertTrue(UpdateChecker.isNewerVersion("v1.0.38-custom", "1.0.37"))
        assertFalse(UpdateChecker.isNewerVersion("v1.0.37", "1.0.37"))
        assertFalse(UpdateChecker.isNewerVersion("1.0.36", "1.0.37"))
        assertFalse(UpdateChecker.isNewerVersion("0.9.99", "1.0.0"))
    }

    @Test fun parsesGitHubLatestReleaseWithApkAsset() {
        val sampleJson = """
            {
              "html_url": "https://github.com/hohuynhminhhieu/Vikey-Clone/releases/tag/v1.0.38",
              "tag_name": "v1.0.38",
              "name": "Vikey 1.0.38",
              "body": "Line 1\\n- Fix iOS layout\\n- Faster updates",
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "browser_download_url": "https://github.com/hohuynhminhhieu/Vikey-Clone/releases/download/v1.0.38/SHA256SUMS.txt"
                },
                {
                  "name": "Vikey-1.0.38-custom.apk",
                  "size": 80043135,
                  "browser_download_url": "https://github.com/hohuynhminhhieu/Vikey-Clone/releases/download/v1.0.38/Vikey-1.0.38-custom.apk"
                }
              ]
            }
        """.trimIndent()
        val info = UpdateChecker.parseLatestRelease(sampleJson)
        assertNotNull(info)
        assertEquals("1.0.38", info!!.version)
        assertEquals("v1.0.38", info.tagName)
        assertEquals("Vikey 1.0.38", info.name)
        assertTrue(info.notes.contains("Fix iOS layout"))
        assertEquals("Vikey-1.0.38-custom.apk", info.apkName)
        assertEquals(80043135L, info.apkSizeBytes)
        assertEquals(
            "https://github.com/hohuynhminhhieu/Vikey-Clone/releases/download/v1.0.38/Vikey-1.0.38-custom.apk",
            info.apkUrl,
        )
    }

    @Test fun handlesReleaseWithoutApkAsset() {
        val sampleJson = """
            {
              "html_url": "https://github.com/hohuynhminhhieu/Vikey-Clone/releases/tag/v1.0.39",
              "tag_name": "v1.0.39",
              "name": "v1.0.39",
              "body": "",
              "assets": []
            }
        """.trimIndent()
        val info = UpdateChecker.parseLatestRelease(sampleJson)
        assertNotNull(info)
        assertEquals("1.0.39", info!!.version)
        assertNull(info.apkUrl)
        assertEquals("https://github.com/hohuynhminhhieu/Vikey-Clone/releases/tag/v1.0.39", info.htmlUrl)
    }
}
