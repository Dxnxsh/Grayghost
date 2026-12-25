package eu.kanade.tachiyomi.data.updater

import org.junit.Test
import kotlin.test.assertEquals

class GithubReleaseTest {
    private val base = "https://github.com/Dxnxsh/Grayghost/releases/download/v1.0.0"

    private val release =
        GithubRelease(
            version = "v1.0.0",
            info = "",
            releaseLink = "",
            preRelease = false,
            assets =
                listOf("SHA256.txt", "grayghost-arm64-v8a-v1.0.0.apk", "grayghost-armeabi-v7a-v1.0.0.apk", "grayghost-v1.0.0.apk")
                    .map { GithubRelease.Assets("$base/$it") },
        )

    @Test
    fun `each device gets its own file`() {
        assertEquals("$base/grayghost-arm64-v8a-v1.0.0.apk", release.downloadLinkFor("arm64-v8a"))
        assertEquals("$base/grayghost-armeabi-v7a-v1.0.0.apk", release.downloadLinkFor("armeabi-v7a"))
    }

    @Test
    fun `other devices get the file for all`() {
        assertEquals("$base/grayghost-v1.0.0.apk", release.downloadLinkFor("x86_64"))
    }
}
