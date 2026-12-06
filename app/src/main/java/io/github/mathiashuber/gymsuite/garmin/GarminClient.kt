package io.github.mathiashuber.gymsuite.garmin

import io.github.mathiashuber.gymsuite.data.StrengthSet
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Where the client keeps its tokens; implemented on SharedPreferences in the app. */
interface TokenStore {
    fun load(): GarminTokens?
    fun save(tokens: GarminTokens?)
}

class GarminApiException(val status: Int, message: String) : IOException(message)

/** Minimal connectapi client: just the endpoints the gym suite needs. */
class GarminClient(private val store: TokenStore) {

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val lock = Any()

    val isAuthenticated: Boolean get() = store.load() != null

    fun signIn(ticket: String, flow: LoginFlow) {
        store.save(GarminAuth.exchangeServiceTicket(http, ticket, flow.serviceUrl))
    }

    fun signOut() = store.save(null)

    private fun currentTokens(forceRefresh: Boolean): GarminTokens = synchronized(lock) {
        val tokens = store.load() ?: throw GarminAuthException("Not signed in")
        if (!forceRefresh && !GarminAuth.expiresSoon(tokens.di_token)) return tokens
        GarminAuth.refresh(http, tokens).also { store.save(it) }
    }

    private fun get(path: String, params: Map<String, String> = emptyMap()): String {
        val url = (GarminConstants.CONNECT_API + path).toHttpUrl().newBuilder()
            .apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }
            .build()
        var tokens = currentTokens(forceRefresh = false)
        repeat(2) { attempt ->
            val req = Request.Builder().url(url).apply {
                GarminConstants.NATIVE_HEADERS.forEach { (k, v) -> header(k, v) }
                header("Authorization", "Bearer ${tokens.di_token}")
                header("Accept", "application/json")
            }.build()
            val (code, body) = http.newCall(req).execute().use { r -> r.code to (r.body?.string() ?: "") }
            if (code == 401 && attempt == 0) {
                tokens = currentTokens(forceRefresh = true)
                return@repeat
            }
            if (code == 204) return "{}"
            if (code in 200..299) return body
            val detail = GarminParsing.jsonObjectOrNull(body)
                ?.let { (it["message"] ?: it["error"])?.toString()?.trim('"') }
                ?: body.take(120).takeIf { it.isNotBlank() && !it.trimStart().startsWith("<") }
            throw GarminApiException(code, "Garmin API error $code for $path" + (detail?.let { ": $it" } ?: ""))
        }
        throw GarminApiException(401, "Garmin rejected the session; please sign in again")
    }

    /**
     * A page of fitness-equipment activities (strength training and its
     * siblings like cardio or elliptical), newest first. The search endpoint
     * only filters by parent type: activityType=strength_training is a 400.
     * If Garmin rejects the filter as well, fall back to unfiltered pages.
     */
    fun activityPage(start: Int, limit: Int): List<ActivitySummary> {
        val params = mapOf("start" to "$start", "limit" to "$limit")
        val path = "/activitylist-service/activities/search/activities"
        val body = try {
            get(path, params + ("activityType" to "fitness_equipment"))
        } catch (e: GarminApiException) {
            if (e.status != 400) throw e
            get(path, params)
        }
        return GarminParsing.parseActivityList(body)
    }

    fun exerciseSetsRaw(activityId: Long): String = get("/activity-service/activity/$activityId/exerciseSets")

    /** Time series (timestamps, heart rate, ...) of an activity, downsampled by Garmin to at most [maxPoints]. */
    fun activityDetailsRaw(activityId: Long, maxPoints: Int = 2000): String =
        get("/activity-service/activity/$activityId/details", mapOf("maxChartSize" to "$maxPoints", "maxPolylineSize" to "0"))

    /** Activity summary: start time, duration, average/max heart rate, calories. */
    fun activitySummaryRaw(activityId: Long): String = get("/activity-service/activity/$activityId")

    fun exerciseSets(activityId: Long): List<StrengthSet> = GarminParsing.parseExerciseSets(exerciseSetsRaw(activityId))
}
