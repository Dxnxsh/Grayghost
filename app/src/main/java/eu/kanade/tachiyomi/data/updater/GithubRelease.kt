package eu.kanade.tachiyomi.data.updater

import android.os.Build
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Release object.
 * Contains information about the latest release from GitHub.
 *
 * @param version version of latest release.
 * @param info log of latest release.
 * @param assets assets of latest release.
 */
@Serializable
data class GithubRelease(
    @SerialName("tag_name") val version: String,
    @SerialName("body") val info: String,
    @SerialName("html_url") val releaseLink: String,
    @SerialName("prerelease") val preRelease: Boolean?,
    @SerialName("assets") private val assets: List<Assets>,
) {
    /**
     * Get download link of latest release from the assets.
     * @return download link of latest release.
     */
    val downloadLink: String
        get() = downloadLinkFor(Build.SUPPORTED_ABIS[0])

    /** Files are named by release.sh: grayghost-arm64-v8a-v1.0.0.apk, and grayghost-v1.0.0.apk for any device. */
    internal fun downloadLinkFor(abi: String): String =
        assets.find { it.downloadLink.contains("grayghost-$abi-v") }?.downloadLink
            ?: assets.find { it.downloadLink.contains("grayghost-v") }?.downloadLink
            ?: assets[0].downloadLink

    /**
     * Assets class containing download url.
     * @param downloadLink download url.
     */
    @Serializable
    data class Assets(
        @SerialName("browser_download_url") val downloadLink: String,
    )
}
