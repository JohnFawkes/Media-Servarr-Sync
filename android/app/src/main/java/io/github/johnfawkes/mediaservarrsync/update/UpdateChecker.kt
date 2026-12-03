package io.github.johnfawkes.mediaservarrsync.update

import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.GET
import retrofit2.http.Headers
import retrofit2.http.Path
import retrofit2.http.Query
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Updates come from this repository's GitHub releases: each release carries
 * the signed APK, and every change to the app on `dev` replaces the
 * [DEV_TAG] pre-release. The repository is public, so no token is needed.
 */
object UpdateSource {
    const val REPO = "JohnFawkes/Media-Servarr-Sync"
    const val DEV_TAG = "android-dev"
    val API: HttpUrl = "https://api.github.com/".toHttpUrl()
}

/** Which releases a build updates from, decided by its build type. */
enum class UpdateChannel {
    /** Release builds: the newest GitHub release that has an APK attached. */
    Release,

    /** `dev` builds (Servarr Sync Dev): the rolling [UpdateSource.DEV_TAG] pre-release. */
    Dev;

    companion object {
        /** Debug builds have their own package and signing key, so nothing published can update them. */
        fun forBuildType(buildType: String): UpdateChannel? = when (buildType) {
            "release" -> Release
            "dev" -> Dev
            else -> null
        }
    }
}

/** The running app, as the update check compares it. */
data class InstalledApp(val versionName: String, val versionCode: Long, val channel: UpdateChannel?)

@Serializable
data class GitHubAsset(
    val name: String,
    @SerialName("browser_download_url") val downloadUrl: String,
    val size: Long = 0,
    @SerialName("content_type") val contentType: String = "",
)

@Serializable
data class GitHubRelease(
    @SerialName("tag_name") val tag: String,
    val name: String? = null,
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val pageUrl: String = "",
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GitHubAsset> = emptyList(),
)

interface GitHubApi {
    @Headers("Accept: application/vnd.github+json", "X-GitHub-Api-Version: 2022-11-28")
    @GET("repos/{repo}/releases")
    suspend fun releases(@Path("repo", encoded = true) repo: String, @Query("per_page") perPage: Int = 30): List<GitHubRelease>

    @Headers("Accept: application/vnd.github+json", "X-GitHub-Api-Version: 2022-11-28")
    @GET("repos/{repo}/releases/tags/{tag}")
    suspend fun release(@Path("repo", encoded = true) repo: String, @Path("tag") tag: String): GitHubRelease
}

/** A newer build that can be downloaded. */
data class AppUpdate(
    /** What to call it: "0.32.0", or "dev build 15" on the dev channel. */
    val version: String,
    val apkUrl: String,
    val apkName: String,
    val size: Long,
    /** The release's GitHub page, for its notes. */
    val pageUrl: String,
)

sealed interface UpdateCheck {
    data class Available(val update: AppUpdate) : UpdateCheck

    /** [latest] is the newest published build, which is this one or older. */
    data class UpToDate(val latest: String) : UpdateCheck

    /** Nothing on this channel has an APK attached yet. */
    data object NoDownload : UpdateCheck
}

object Updates {
    private val SEMVER = Regex("""^v?(\d+)\.(\d+)\.(\d+)""")
    private val DEV_BUILD = Regex("""\(build (\d+)\)""")
    private val DEV_COMMIT = Regex("""\(([0-9a-f]{7,40})\)""")

    /** "v0.31.1", "0.31.1" or "0.0.0-dev" → [0, 31, 1]; anything else → null. */
    fun semver(version: String): List<Int>? =
        SEMVER.find(version.trim())?.groupValues?.drop(1)?.map { it.toInt() }

    fun newer(a: List<Int>, b: List<Int>): Boolean =
        a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x > y } ?: false

    fun apk(release: GitHubRelease): GitHubAsset? =
        release.assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }

    /** The dev build's number, from the "(build N)" the workflow writes in the release notes. */
    fun devBuild(release: GitHubRelease): Long? =
        DEV_BUILD.find(release.body.orEmpty())?.groupValues?.get(1)?.toLongOrNull()

    /** Release channel: compare with the newest published release that has an APK. */
    fun checkRelease(installed: InstalledApp, releases: List<GitHubRelease>): UpdateCheck {
        val newest = releases
            .filter { !it.draft && !it.prerelease }
            .mapNotNull { r -> val v = semver(r.tag); val a = apk(r); if (v != null && a != null) Triple(r, v, a) else null }
            .reduceOrNull { best, next -> if (newer(next.second, best.second)) next else best }
            ?: return UpdateCheck.NoDownload
        val (release, version, asset) = newest
        val label = version.joinToString(".")
        val current = semver(installed.versionName) ?: listOf(0, 0, 0)
        if (!newer(version, current)) return UpdateCheck.UpToDate(label)
        return UpdateCheck.Available(AppUpdate(label, asset.downloadUrl, asset.name, asset.size, release.pageUrl))
    }

    /** The commit in the release title, "Android dev build (76ece79)". */
    fun devCommit(release: GitHubRelease): String? =
        DEV_COMMIT.find(release.name.orEmpty())?.groupValues?.get(1)

    /**
     * Dev channel: the android-dev pre-release's build number against this
     * build's version code (both are the workflow's run number). Without a
     * number, the commit in the title against the one in "dev.12+76ece79".
     */
    fun checkDev(installed: InstalledApp, release: GitHubRelease?): UpdateCheck {
        val asset = release?.let(::apk) ?: return UpdateCheck.NoDownload
        val build = devBuild(release)
        val commit = devCommit(release)
        val label = if (build != null) "dev build $build" else commit?.let { "dev build $it" } ?: "dev build"
        val current = when {
            build != null -> build <= installed.versionCode
            commit != null -> installed.versionName.endsWith("+$commit")
            else -> false
        }
        if (current) return UpdateCheck.UpToDate(label)
        return UpdateCheck.Available(AppUpdate(label, asset.downloadUrl, asset.name, asset.size, release.pageUrl))
    }
}

/** Asks GitHub whether a newer build than [installed] has been published. */
class UpdateChecker(
    private val installed: InstalledApp,
    private val api: GitHubApi = create(UpdateSource.API, httpClient()),
) {
    suspend fun check(): ApiResult<UpdateCheck> {
        val channel = installed.channel ?: return ApiResult.Err("Debug builds don't update themselves. Install a release or dev build to get updates here.")
        return try {
            ApiResult.Ok(
                when (channel) {
                    UpdateChannel.Release -> Updates.checkRelease(installed, api.releases(UpdateSource.REPO))
                    UpdateChannel.Dev -> Updates.checkDev(installed, devRelease())
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpException) {
            ApiResult.Err(httpMessage(e.code()), e.code())
        } catch (e: IOException) {
            ApiResult.Err("Can't reach GitHub to check for updates. Check your connection.")
        } catch (e: SerializationException) {
            ApiResult.Err("GitHub sent a reply this app doesn't understand.")
        }
    }

    private suspend fun devRelease(): GitHubRelease? = try {
        api.release(UpdateSource.REPO, UpdateSource.DEV_TAG)
    } catch (e: HttpException) {
        // The workflow deletes the pre-release before creating its replacement.
        if (e.code() == 404) null else throw e
    }

    private fun httpMessage(code: Int) = when (code) {
        403, 429 -> "GitHub is limiting update checks from this network. Try again in an hour."
        in 500..599 -> "GitHub had a problem (HTTP $code). Try again later."
        else -> "Couldn't check for updates (HTTP $code)."
    }

    companion object {
        /** Separate from the server's client: nothing about the server goes to GitHub. */
        fun httpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        fun create(baseUrl: HttpUrl, client: OkHttpClient): GitHubApi = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(ApiJson.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(GitHubApi::class.java)
    }
}
