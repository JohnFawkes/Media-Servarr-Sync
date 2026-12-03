package io.github.johnfawkes.mediaservarrsync.data

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Result of an API call: the value, or a message fit to show the user. */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>
    data class Err(val message: String, val code: Int = 0) : ApiResult<Nothing> {
        /** The server no longer accepts this device's token. */
        val signedOut: Boolean get() = code == 401

        /** Nothing came back: no connection, a timeout, or Android cut a background app off. */
        val noResponse: Boolean get() = code == NO_RESPONSE

        companion object {
            const val NO_RESPONSE = -1
        }
    }
}

val ApiJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    coerceInputValues = true
}

object ServerUrls {
    /** Normalise what the user typed into a base URL ending in "/".
     *  A bare host gets http:// — self-hosted servers are usually on the LAN. */
    fun normalize(input: String): HttpUrl? {
        var s = input.trim()
        if (s.isEmpty()) return null
        if (!s.contains("://")) s = "http://$s"
        if (!s.endsWith("/")) s = "$s/"
        val url = s.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" && url.scheme != "https") return null
        return url.newBuilder().query(null).fragment(null).build()
    }

    fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
        a.scheme == b.scheme && a.host == b.host && a.port == b.port
}

/**
 * Adds the device's bearer token to requests for the configured server, and
 * only those: an image or redirect to anywhere else never sees the token.
 */
class AuthInterceptor(private val session: () -> Session?) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
        val request = chain.request()
        val s = session() ?: return chain.proceed(request)
        val base = s.serverUrl.toHttpUrlOrNull() ?: return chain.proceed(request)
        if (!ServerUrls.sameOrigin(request.url, base) || request.header("Authorization") != null) {
            return chain.proceed(request)
        }
        return chain.proceed(request.newBuilder().header("Authorization", "Bearer ${s.token}").build())
    }
}

object ApiClient {
    fun httpClient(session: () -> Session?): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(AuthInterceptor(session))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun api(baseUrl: HttpUrl, client: OkHttpClient): ServarrApi = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(ApiJson.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ServarrApi::class.java)

    /** Run a call, turning HTTP and network failures into a readable [ApiResult.Err]. */
    suspend fun <T> call(block: suspend () -> T): ApiResult<T> = try {
        ApiResult.Ok(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpException) {
        val body = e.response()?.errorBody()?.string().orEmpty()
        val serverMessage = runCatching { ApiJson.decodeFromString<ErrorBody>(body).error }.getOrNull()
        ApiResult.Err(serverMessage ?: httpMessage(e.code()), e.code())
    } catch (e: IOException) {
        ApiResult.Err("Can't reach the server. Check the address and your connection.", ApiResult.Err.NO_RESPONSE)
    } catch (e: kotlinx.serialization.SerializationException) {
        ApiResult.Err("The server sent a response this app doesn't understand. Is it up to date?")
    } catch (e: IllegalArgumentException) {
        ApiResult.Err(e.message ?: "Invalid request")
    }

    private fun httpMessage(code: Int) = when (code) {
        401 -> "Signed out. Sign in again."
        403 -> "Not allowed."
        404 -> "Not found. Is this a Media Servarr Sync server, and up to date?"
        429 -> "Too many attempts. Try again in a few minutes."
        in 500..599 -> "The server had a problem (HTTP $code)."
        else -> "Request failed (HTTP $code)."
    }
}
