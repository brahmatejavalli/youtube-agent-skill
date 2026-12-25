package com.brahmatejavalli.youtubeagent

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLEncoder
import java.util.concurrent.Executors

data class ApiError(val message: String, val status: Int = 0)

private data class HttpResult(val status: Int, val body: String, val location: String?)
private class ApiException(message: String, val status: Int) : Exception(message)

/** Direct YouTube Data API v3 and YouTube Analytics API v2 calls. */
class YouTubeApi {
    private val executor = Executors.newCachedThreadPool()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun <T> execute(
        block: () -> T,
        onSuccess: (T) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        executor.execute {
            try {
                val result = block()
                mainHandler.post { onSuccess(result) }
            } catch (error: ApiException) {
                val apiError = ApiError(error.message ?: "YouTube request failed.", error.status)
                mainHandler.post { onError(apiError) }
            } catch (error: Exception) {
                val apiError = ApiError(error.message ?: "Network request failed.")
                mainHandler.post { onError(apiError) }
            }
        }
    }

    private fun request(
        token: String,
        method: String,
        url: String,
        body: String? = null,
        contentType: String? = null,
        file: File? = null,
        fileContentType: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): HttpResult {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 30_000
            connection.readTimeout = if (file == null) 60_000 else 300_000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            extraHeaders.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (contentType != null) connection.setRequestProperty("Content-Type", contentType)

            if (file != null) {
                if (!file.isFile || file.length() == 0L) {
                    throw ApiException("The selected file is empty or does not exist.", 0)
                }
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", fileContentType ?: "application/octet-stream")
                connection.setFixedLengthStreamingMode(file.length())
                connection.outputStream.use { output ->
                    file.inputStream().use { input -> input.copyTo(output) }
                }
            } else if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val responseBody = if (status == 204) {
                ""
            } else {
                stream?.bufferedReader()?.use { it.readText() } ?: ""
            }
            return HttpResult(status, responseBody, connection.getHeaderField("Location"))
        } finally {
            connection.disconnect()
        }
    }

    private fun errorFor(result: HttpResult): ApiException {
        var message = "YouTube returned HTTP ${result.status}."
        try {
            val json = JSONObject(result.body)
            val error = json.optJSONObject("error")
            message = error?.optString("message") ?: message
        } catch (_: Exception) {
            if (result.body.isNotBlank()) message += " ${result.body.take(300)}"
        }
        return ApiException(message, result.status)
    }

    private fun jsonRequest(
        token: String,
        method: String,
        url: String,
        body: JSONObject? = null
    ): JSONObject {
        val result = request(
            token = token,
            method = method,
            url = url,
            body = body?.toString(),
            contentType = if (body == null) null else "application/json; charset=utf-8"
        )
        if (result.status !in 200..299) throw errorFor(result)
        return if (result.body.isBlank()) JSONObject() else JSONObject(result.body)
    }

    private fun videoBlocking(token: String, videoId: String): JSONObject {
        val response = jsonRequest(
            token,
            "GET",
            "https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics,contentDetails,status&id=$videoId"
        )
        return response.optJSONArray("items")?.optJSONObject(0)
            ?: throw ApiException("Video not found: $videoId", 404)
    }

    fun channel(
        token: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            jsonRequest(
                token,
                "GET",
                "https://www.googleapis.com/youtube/v3/channels?part=snippet,statistics,contentDetails&mine=true"
            )
        }, onSuccess, onError)
    }

    private fun channelBlocking(token: String): JSONObject {
        val response = jsonRequest(
            token,
            "GET",
            "https://www.googleapis.com/youtube/v3/channels?part=snippet,statistics,contentDetails&mine=true"
        )
        return response.optJSONArray("items")?.optJSONObject(0)
            ?: throw ApiException("No YouTube channel was found for this account.", 404)
    }

    private fun videosBlocking(token: String, playlistId: String? = null): JSONArray {
        val uploadsPlaylistId = playlistId ?: channelBlocking(token)
            .optJSONObject("contentDetails")
            ?.optJSONObject("relatedPlaylists")
            ?.optString("uploads")
            .orEmpty()
        if (uploadsPlaylistId.isBlank()) {
            throw ApiException("The channel has no uploads playlist.", 404)
        }

        val ids = linkedSetOf<String>()
        val seenPageTokens = mutableSetOf<String>()
        var pageToken: String? = null
        while (true) {
            val currentPageToken = pageToken
            if (currentPageToken != null && !seenPageTokens.add(currentPageToken)) break
            val url = StringBuilder(
                "https://www.googleapis.com/youtube/v3/playlistItems?part=snippet" +
                    "&playlistId=${URLEncoder.encode(uploadsPlaylistId, "UTF-8")}&maxResults=50"
            )
            if (currentPageToken != null) {
                url.append("&pageToken=${URLEncoder.encode(currentPageToken, "UTF-8")}")
            }
            val playlist = jsonRequest(token, "GET", url.toString())
            playlist.optJSONArray("items")?.let { items ->
                for (index in 0 until items.length()) {
                    val videoId = items.optJSONObject(index)
                        ?.optJSONObject("snippet")
                        ?.optJSONObject("resourceId")
                        ?.optString("videoId")
                    if (!videoId.isNullOrBlank()) ids.add(videoId)
                }
            }
            val nextPageToken = playlist.optString("nextPageToken")
            if (nextPageToken.isBlank()) break
            pageToken = nextPageToken
        }

        val videos = JSONArray()
        ids.toList().chunked(50).forEach { batch ->
            val response = jsonRequest(
                token,
                "GET",
                "https://www.googleapis.com/youtube/v3/videos?part=snippet,statistics,contentDetails,status" +
                    "&id=${batch.joinToString(",")}"
            )
            response.optJSONArray("items")?.let { items ->
                for (index in 0 until items.length()) {
                    items.optJSONObject(index)?.let { videos.put(it) }
                }
            }
        }
        return videos
    }

    fun videos(
        token: String,
        onSuccess: (JSONArray) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({ videosBlocking(token) }, onSuccess, onError)
    }

    /** Load live channel totals, every uploaded video, and channel-period analytics. */
    fun dashboard(
        token: String,
        startDate: String,
        endDate: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val channel = channelBlocking(token)
            val uploadsPlaylistId = channel.optJSONObject("contentDetails")
                ?.optJSONObject("relatedPlaylists")
                ?.optString("uploads")
                .orEmpty()
            val videos = videosBlocking(token, uploadsPlaylistId)
            val analytics = try {
                jsonRequest(
                    token,
                    "GET",
                    "https://youtubeanalytics.googleapis.com/youtube/v2/reports" +
                        "?ids=channel==MINE&startDate=$startDate&endDate=$endDate" +
                        "&metrics=views,likes,comments,subscribersGained,averageViewDuration" +
                        "&dimensions=day"
                )
            } catch (error: ApiException) {
                if (error.status == 401) throw error
                JSONObject().put("error", error.message ?: "Channel analytics unavailable.")
            }
            JSONObject()
                .put("channel", channel)
                .put("videos", videos)
                .put("analytics", analytics)
        }, onSuccess, onError)
    }

    fun video(
        token: String,
        videoId: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({ videoBlocking(token, videoId) }, onSuccess, onError)
    }

    fun updateVideo(
        token: String,
        videoId: String,
        title: String,
        description: String,
        tags: List<String>,
        categoryId: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val currentSnippet = videoBlocking(token, videoId).optJSONObject("snippet") ?: JSONObject()
            val snippet = JSONObject()
                .put("title", currentSnippet.optString("title", "Untitled"))
                .put("description", currentSnippet.optString("description", ""))
                .put("categoryId", currentSnippet.optString("categoryId", "22"))
                .put("tags", currentSnippet.optJSONArray("tags") ?: JSONArray())
            snippet.put("title", title.take(100))
            snippet.put("description", description.take(5000))
            snippet.put("categoryId", categoryId.ifBlank { "22" })
            val tagArray = JSONArray()
            tags.take(15).forEach { tagArray.put(it.trim()) }
            snippet.put("tags", tagArray)
            val body = JSONObject()
                .put("id", videoId)
                .put("snippet", snippet)
            jsonRequest(
                token,
                "PUT",
                "https://www.googleapis.com/youtube/v3/videos?part=snippet",
                body
            )
            videoBlocking(token, videoId)
        }, onSuccess, onError)
    }

    fun setThumbnail(
        token: String,
        videoId: String,
        file: File,
        mimeType: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val result = request(
                token = token,
                method = "POST",
                url = "https://www.googleapis.com/upload/youtube/v3/thumbnails/set?videoId=$videoId&uploadType=media",
                file = file,
                fileContentType = mimeType
            )
            if (result.status !in 200..299) throw errorFor(result)
            if (result.body.isBlank()) JSONObject() else JSONObject(result.body)
        }, onSuccess, onError)
    }

    fun uploadVideo(
        token: String,
        file: File,
        title: String,
        description: String,
        tags: List<String>,
        publishAt: String?,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val mimeType = URLConnection.guessContentTypeFromName(file.name) ?: "video/*"
            val tagArray = JSONArray()
            tags.take(15).forEach { tagArray.put(it.trim()) }
            val snippet = JSONObject()
                .put("title", title.take(100))
                .put("description", description.take(5000))
                .put("categoryId", "22")
                .put("tags", tagArray)
            // Always explicit: an omitted privacyStatus must never be allowed to publish.
            val status = JSONObject().put("privacyStatus", "private")
            if (publishAt != null) status.put("publishAt", publishAt)
            val metadata = JSONObject().put("snippet", snippet).put("status", status)

            val initial = request(
                token = token,
                method = "POST",
                url = "https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status",
                body = metadata.toString(),
                contentType = "application/json; charset=utf-8",
                extraHeaders = mapOf(
                    "X-Upload-Content-Type" to mimeType,
                    "X-Upload-Content-Length" to file.length().toString()
                )
            )
            if (initial.status !in 200..299) throw errorFor(initial)
            val location = initial.location
                ?: throw ApiException("YouTube did not return an upload session.", initial.status)
            val uploaded = request(
                token = token,
                method = "PUT",
                url = location,
                file = file,
                fileContentType = mimeType
            )
            if (uploaded.status !in 200..299) throw errorFor(uploaded)
            if (uploaded.body.isBlank()) JSONObject() else JSONObject(uploaded.body)
        }, onSuccess, onError)
    }

    fun comments(
        token: String,
        videoId: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            jsonRequest(
                token,
                "GET",
                "https://www.googleapis.com/youtube/v3/commentThreads?part=snippet,replies&videoId=$videoId&maxResults=50&textFormat=plainText"
            )
        }, onSuccess, onError)
    }

    fun reply(
        token: String,
        parentId: String,
        text: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val body = JSONObject().put(
                "snippet",
                JSONObject()
                    .put("parentId", parentId)
                    .put("textOriginal", text)
            )
            jsonRequest(
                token,
                "POST",
                "https://www.googleapis.com/youtube/v3/comments?part=snippet",
                body
            )
        }, onSuccess, onError)
    }

    fun setPrivacy(
        token: String,
        videoId: String,
        privacy: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            require(privacy in listOf("private", "unlisted", "public"))
            val current = videoBlocking(token, videoId)
            val status = current.optJSONObject("status") ?: JSONObject()
            status.put("privacyStatus", privacy)
            if (privacy != "private") status.remove("publishAt")
            val body = JSONObject().put("id", videoId).put("status", status)
            jsonRequest(
                token,
                "PUT",
                "https://www.googleapis.com/youtube/v3/videos?part=status",
                body
            )
            videoBlocking(token, videoId)
        }, onSuccess, onError)
    }

    fun scheduleVideo(
        token: String,
        videoId: String,
        publishAt: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val current = videoBlocking(token, videoId)
            val currentSnippet = current.optJSONObject("snippet") ?: JSONObject()
            val snippet = JSONObject()
                .put("title", currentSnippet.optString("title", "Untitled"))
                .put("description", currentSnippet.optString("description", ""))
                .put("categoryId", currentSnippet.optString("categoryId", "22"))
                .put("tags", currentSnippet.optJSONArray("tags") ?: JSONArray())
            val status = current.optJSONObject("status") ?: JSONObject()
            // YouTube only accepts publishAt on a private video that has never been public.
            status.put("privacyStatus", "private")
            status.put("publishAt", publishAt)
            val body = JSONObject()
                .put("id", videoId)
                .put("snippet", snippet)
                .put("status", status)
            jsonRequest(
                token,
                "PUT",
                "https://www.googleapis.com/youtube/v3/videos?part=snippet,status",
                body
            )
            videoBlocking(token, videoId)
        }, onSuccess, onError)
    }

    fun search(
        token: String,
        query: String,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val encoded = URLEncoder.encode(query, "UTF-8")
            jsonRequest(
                token,
                "GET",
                "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&maxResults=10&q=$encoded"
            )
        }, onSuccess, onError)
    }

    fun analytics(
        token: String,
        videoId: String,
        startDate: String,
        endDate: String,
        retention: Boolean,
        onSuccess: (JSONObject) -> Unit,
        onError: (ApiError) -> Unit
    ) {
        execute({
            val metrics = if (retention) {
                "audienceRetentionCurve"
            } else {
                "views,likes,comments,averageViewDuration,averageViewPercentage"
            }
            val dimensions = if (retention) "&dimensions=elapsedTime" else ""
            jsonRequest(
                token,
                "GET",
                "https://youtubeanalytics.googleapis.com/youtube/v2/reports?ids=channel==MINE;video==$videoId&startDate=$startDate&endDate=$endDate&metrics=$metrics$dimensions"
            )
        }, onSuccess, onError)
    }
}
