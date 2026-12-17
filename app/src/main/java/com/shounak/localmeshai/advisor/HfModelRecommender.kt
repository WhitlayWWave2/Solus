package com.shounak.localmeshai.advisor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** One GGUF repo from the Hub search, reduced to what the advisor needs. */
data class HfCandidate(
    val repoId: String,
    /** Total parameter count from the Hub's `gguf.total`; null when the Hub did not report it. */
    val parameters: Long?,
    val downloads: Long,
    val likes: Long,
    val pipelineTag: String?,
    /** Styles detected from the repo id only (see [ModelStyle.detectFromText]). */
    val styles: Set<ModelStyle>
)

/** A candidate that fits this phone, with its estimated Q4 requirement. */
data class HfRecommendation(
    val candidate: HfCandidate,
    val level: FitLevel,
    val requiredGiB: Double
)

/** Search string and optional pipeline filter for one category / style choice. */
internal data class HfQuery(val search: String, val pipelineTag: String? = null)

/**
 * Hugging Face Hub recommendations for the model advisor. Network calls happen only when [recommend]
 * is invoked (the card does so only when a token is saved). The token is sent as a bearer header and
 * is never logged or included in error messages.
 */
object HfModelRecommender {
    private const val API_URL = "https://huggingface.co/api/models"
    private const val IMAGE_TEXT_PIPELINE = "image-text-to-text"
    private const val RESULT_LIMIT = 40
    private const val DISPLAY_LIMIT = 5
    private const val BYTES_PER_GIB = 1024.0 * 1024.0 * 1024.0

    /** Q4_K_M averages about 4.85 bits per weight. */
    internal const val Q4_BITS_PER_PARAM = 4.85

    private val EXPAND_FIELDS = listOf("gguf", "downloads", "likes", "pipeline_tag", "tags")

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** Lowercase style token used as a search term, e.g. "abliterated", "reasoning". */
    internal fun styleSearchTerm(style: ModelStyle?): String? = style?.name?.lowercase(Locale.ROOT)

    /**
     * Search plan for a category. Null for [UseCase.Voice], which has no Hub query.
     * Chat falls back to "instruct"; Code starts from "coder"; Multimodal searches "omni".
     */
    internal fun buildQuery(useCase: UseCase, style: ModelStyle?): HfQuery? {
        val term = styleSearchTerm(style)
        return when (useCase) {
            UseCase.Voice -> null
            UseCase.Chat -> HfQuery(search = term ?: "instruct")
            UseCase.Code -> HfQuery(
                search = listOfNotNull("coder", term.takeIf { style != ModelStyle.Coder }).joinToString(" ")
            )
            UseCase.Vision -> HfQuery(search = term.orEmpty(), pipelineTag = IMAGE_TEXT_PIPELINE)
            UseCase.Multimodal -> HfQuery(search = listOfNotNull("omni", term).joinToString(" "))
        }
    }

    /** `GET /api/models` URL with the bracket params repeated through the URL builder. */
    internal fun buildRequestUrl(query: HfQuery, limit: Int = RESULT_LIMIT): HttpUrl {
        val builder = API_URL.toHttpUrl().newBuilder()
            .addQueryParameter("filter", "gguf")
            .addQueryParameter("sort", "downloads")
            .addQueryParameter("direction", "-1")
            .addQueryParameter("limit", limit.toString())
        if (query.search.isNotBlank()) builder.addQueryParameter("search", query.search)
        query.pipelineTag?.let { builder.addQueryParameter("pipeline_tag", it) }
        EXPAND_FIELDS.forEach { builder.addQueryParameter("expand[]", it) }
        return builder.build()
    }

    /** Parses the Hub's JSON array. Items without an id are skipped; missing numbers default to 0. */
    internal fun parseCandidates(json: String): List<HfCandidate> {
        val array = JSONArray(json)
        val out = ArrayList<HfCandidate>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val repoId = item.optString("id").trim()
            if (repoId.isEmpty()) continue
            val parameters = item.optJSONObject("gguf")
                ?.takeIf { !it.isNull("total") }
                ?.optLong("total", 0L)
                ?.takeIf { it > 0L }
            val pipelineTag = if (item.isNull("pipeline_tag")) {
                null
            } else {
                item.optString("pipeline_tag").trim().ifEmpty { null }
            }
            out += HfCandidate(
                repoId = repoId,
                parameters = parameters,
                downloads = item.optLong("downloads", 0L),
                likes = item.optLong("likes", 0L),
                pipelineTag = pipelineTag,
                styles = ModelStyle.detectFromText(repoId.replace('/', ' '))
            )
        }
        return out
    }

    /** Q4_K_M weights (parameters × 4.85 bits / 8 bytes) plus the shared runtime overhead, in GiB. */
    internal fun estimateQ4RequiredGiB(parameters: Long): Double {
        val weightBytes = parameters.toDouble() * Q4_BITS_PER_PARAM / 8.0
        return weightBytes / BYTES_PER_GIB + ModelFitScorer.FIXED_OVERHEAD_GIB
    }

    /**
     * Candidates that fit [device] (Ideal, Works or Tight), best fit level first, then most downloads.
     * Skips unknown sizes and anything that does not fit. [styleFilter], when set, must be detected on the repo.
     */
    internal fun rank(
        candidates: List<HfCandidate>,
        device: DeviceProfile,
        styleFilter: ModelStyle?,
        limit: Int = DISPLAY_LIMIT
    ): List<HfRecommendation> =
        candidates.asSequence()
            .filter { styleFilter == null || styleFilter in it.styles }
            .mapNotNull { candidate ->
                val parameters = candidate.parameters ?: return@mapNotNull null
                val required = estimateQ4RequiredGiB(parameters)
                val level = ModelFitScorer.fitLevelFor(required, device)
                if (level == FitLevel.DoesNotFit || level == FitLevel.Unknown) {
                    null
                } else {
                    HfRecommendation(candidate, level, required)
                }
            }
            .sortedWith(compareBy<HfRecommendation>({ it.level.ordinal }, { -it.candidate.downloads }))
            .take(limit)
            .toList()

    /**
     * Fetches and ranks the Hub results for one category and style. Returns an empty list for Voice.
     * Failures come back as [Result.failure] with a short reason; cancellation is rethrown.
     */
    suspend fun recommend(
        token: String,
        useCase: UseCase,
        style: ModelStyle?,
        device: DeviceProfile
    ): Result<List<HfRecommendation>> {
        val query = buildQuery(useCase, style) ?: return Result.success(emptyList())
        return try {
            val body = fetchBody(buildRequestUrl(query), token)
            val picks = withContext(Dispatchers.IO) {
                rank(parseCandidates(body), device, style)
            }
            Result.success(picks)
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Result.failure(IOException("unexpected response from the Hub", e))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Cancellable GET. Cancelling the coroutine cancels the OkHttp call. */
    private suspend fun fetchBody(url: HttpUrl, token: String): String =
        suspendCancellableCoroutine { continuation ->
            val httpCall = httpClient.newCall(
                Request.Builder()
                    .url(url)
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                    .get()
                    .build()
            )
            continuation.invokeOnCancellation { httpCall.cancel() }
            httpCall.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(IOException(e.message ?: "network error", e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = runCatching {
                        response.use { r ->
                            if (!r.isSuccessful) throw IOException(httpErrorReason(r.code))
                            r.body.string()
                        }
                    }
                    if (continuation.isActive) continuation.resumeWith(outcome)
                }
            })
        }

    private fun httpErrorReason(code: Int): String = when (code) {
        401, 403 -> "HTTP $code (token rejected or no access)"
        429 -> "HTTP 429 (rate limited, try again later)"
        else -> "HTTP $code"
    }
}
