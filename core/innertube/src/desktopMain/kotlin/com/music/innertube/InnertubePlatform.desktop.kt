package com.music.innertube

import com.music.innertube.models.response.PlayerResponse
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.parseQueryString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Protocol
import java.util.concurrent.TimeUnit

// OkHttp, as on Android: Ktor CIO rejects header lines over 8 KiB, which music.youtube.com sends
// (sw.js_data failed with TooLongLineException, so guests never got visitorData or PO tokens).
internal actual fun createInnertubeHttpClientEngine(settings: InnertubeNetworkSettings): HttpClientEngine =
    OkHttp.create {
        config {
            connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            connectTimeout(30, TimeUnit.SECONDS)
            readTimeout(60, TimeUnit.SECONDS)
            writeTimeout(60, TimeUnit.SECONDS)
            protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            retryOnConnectionFailure(false)
        }
    }

/**
 * Solves YouTube's stream URL challenges by running the current player JavaScript in a real engine.
 * NewPipe's pattern-based extraction can no longer read the signature function of recent players;
 * the desktop app installs one of these as the fallback through [DesktopStreamChallenges].
 */
interface StreamChallengeSolver {
    /** The player's signature timestamp, sent with player requests of clients that need it. */
    suspend fun signatureTimestamp(): Int?

    /** Solved values for a cipher signature and/or an `n` parameter; null when a value cannot be solved. */
    suspend fun solve(signature: String?, n: String?): SolvedChallenges?
}

data class SolvedChallenges(val signature: String?, val n: String?)

object DesktopStreamChallenges {
    @Volatile
    var solver: StreamChallengeSolver? = null
}

internal actual object PlatformStreamResolver {
    actual suspend fun signatureTimestamp(videoId: String): Result<Int> {
        val newPipe = withContext(Dispatchers.IO) { NewPipeExtractor.getSignatureTimestamp(videoId) }
        if (newPipe.isSuccess) return newPipe
        val fallback = try {
            DesktopStreamChallenges.solver?.signatureTimestamp()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            innertubeStreamTrace?.invoke("solver signatureTimestamp failed: $error")
            null
        }
        return fallback?.let { Result.success(it) } ?: newPipe
    }

    actual suspend fun streamUrl(format: PlayerResponse.StreamingData.Format, videoId: String): String? {
        // Once NewPipe has failed while the solver succeeds, go straight to the solver for a while instead
        // of letting NewPipe fail again on every format; retry it periodically in case it recovers.
        val skipNewPipe = DesktopStreamChallenges.solver != null &&
            System.currentTimeMillis() - newPipeFailedAtMillis < NEW_PIPE_RETRY_MS
        if (!skipNewPipe) {
            withContext(Dispatchers.IO) { NewPipeExtractor.getStreamUrl(format, videoId) }?.let { return it }
        }
        val solved = solveWithFallback(format)
        if (!skipNewPipe && solved != null) newPipeFailedAtMillis = System.currentTimeMillis()
        return solved
    }

    @Volatile
    private var newPipeFailedAtMillis = 0L
    private const val NEW_PIPE_RETRY_MS = 30 * 60_000L

    actual suspend fun newPipePlayer(videoId: String): List<Pair<Int, String>> = withContext(Dispatchers.IO) {
        NewPipeExtractor.newPipePlayer(videoId)
    }

    /** Rebuilds the stream URL with the signature (`sp`, default "signature") and `n` solved by the JS engine. */
    private suspend fun solveWithFallback(format: PlayerResponse.StreamingData.Format): String? {
        val solver = DesktopStreamChallenges.solver ?: return null
        val cipher = (format.signatureCipher ?: format.cipher)?.let(::parseQueryString)
        val baseUrl = cipher?.get("url") ?: format.url ?: return null
        val signature = cipher?.get("s")
        val signatureParameter = cipher?.get("sp") ?: "signature"
        val n = Url(baseUrl).parameters["n"]
        if (signature == null && n == null) return baseUrl
        val solved = try {
            solver.solve(signature, n)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            innertubeStreamTrace?.invoke("solver failed (itag ${format.itag}): $error")
            null
        } ?: return null
        if (signature != null && solved.signature == null) return null
        return URLBuilder(baseUrl).apply {
            if (signature != null) parameters[signatureParameter] = requireNotNull(solved.signature)
            if (n != null && solved.n != null) parameters["n"] = requireNotNull(solved.n)
        }.buildString().also { innertubeStreamTrace?.invoke("solver resolved itag ${format.itag}") }
    }
}
