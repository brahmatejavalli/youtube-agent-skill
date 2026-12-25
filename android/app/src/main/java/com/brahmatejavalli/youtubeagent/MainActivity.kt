package com.brahmatejavalli.youtubeagent

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.webkit.MimeTypeMap
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLConnection
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.UUID

class MainActivity : AppCompatActivity() {
    private val api: YouTubeApi by lazy { YouTubeApi() }
    private val auth: GoogleAuth by lazy {
        GoogleAuth(
            activity = this,
            launchAccountPicker = { accountPicker.launch(it) },
            launchAuthorization = { pendingIntent ->
                authorizationLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            },
            onConnected = { email -> setText(R.id.status_text, "Connected: $email") },
            onError = { message -> handleAuthError(message) }
        )
    }

    private var busy = false
    private var videoItems = listOf<JSONObject>()
    private var commentItems = listOf<JSONObject>()
    private var selectedVideoFile: File? = null
    private var selectedThumbnailFile: File? = null

    private val accountPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        auth.onAccountResult(result.resultCode, result.data)
    }

    private val authorizationLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        auth.onAuthorizationResult(result.resultCode, result.data)
    }

    private val videoPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) copyPickedFile(uri, video = true)
    }

    private val imagePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) copyPickedFile(uri, video = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Defer Google authorization and API setup until the user requests them.
        val savedEmail = GoogleAuth.getSavedAccountEmail(this)
        setText(
            R.id.status_text,
            if (savedEmail.isNullOrBlank()) {
                "Welcome to WonderPilot. Connect Google when you're ready."
            } else {
                "Saved account: $savedEmail. Tap Connect Google to authorize."
            }
        )

        val today = LocalDate.now()
        editText(R.id.dashboard_start).setText(today.minusMonths(1).toString())
        editText(R.id.dashboard_end).setText(today.toString())
        editText(R.id.analytics_start).setText(today.minusMonths(1).toString())
        editText(R.id.analytics_end).setText(today.toString())

        findViewById<Spinner>(R.id.videos_spinner).onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val item = videoItems.getOrNull(position) ?: return
                    val videoId = videoId(item)
                    if (videoId.isNotBlank()) {
                        editText(R.id.video_id).setText(videoId)
                        editText(R.id.analytics_video_id).setText(videoId)
                    }
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }

        findViewById<Spinner>(R.id.comments_spinner).onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    val item = commentItems.getOrNull(position) ?: return
                    editText(R.id.comment_id).setText(item.optString("id"))
                }

                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }

        onClick(R.id.connect_button) {
            if (!busy) auth.connect { loadDashboard() }
        }
        onClick(R.id.disconnect_button) {
            confirm(
                "Disconnect Google?",
                "This revokes the app's Google access where possible and clears the local connection.",
                "Disconnect"
            ) {
                auth.disconnect {
                    setText(R.id.status_text, "Disconnected.")
                }
            }
        }
        onClick(R.id.dashboard_button) { loadDashboard() }
        onClick(R.id.channel_button) { loadChannel() }
        onClick(R.id.load_videos_button) { loadVideos() }
        onClick(R.id.search_button) { searchVideos() }
        onClick(R.id.load_video_button) { loadVideo() }
        onClick(R.id.save_metadata_button) { reviewMetadata() }
        onClick(R.id.choose_thumbnail_button) { imagePicker.launch(arrayOf("image/*")) }
        onClick(R.id.set_thumbnail_button) { reviewThumbnail() }
        onClick(R.id.schedule_existing_button) { reviewScheduleExisting() }
        onClick(R.id.publish_button) { reviewPublish() }
        onClick(R.id.choose_video_button) { videoPicker.launch(arrayOf("video/*")) }
        onClick(R.id.review_upload_button) { reviewUpload() }
        onClick(R.id.load_comments_button) { loadComments() }
        onClick(R.id.reply_button) { reviewReply() }
        onClick(R.id.analytics_button) { loadAnalytics(retention = false) }
        onClick(R.id.retention_button) { loadAnalytics(retention = true) }
    }

    private fun textView(id: Int) = findViewById<TextView>(id)
    private fun editText(id: Int) = findViewById<EditText>(id)
    private fun value(id: Int) = editText(id).text.toString().trim()
    private fun setText(id: Int, value: CharSequence) {
        textView(id).text = value
    }

    private fun onClick(id: Int, action: () -> Unit) {
        findViewById<Button>(id).setOnClickListener { action() }
    }

    private fun <T> perform(
        onSuccess: (T) -> Unit,
        call: (String, (T) -> Unit, (ApiError) -> Unit) -> Unit
    ) {
        if (busy) return
        busy = true
        updateBusy()
        auth.withToken { token ->
            call(
                token,
                { result ->
                    busy = false
                    updateBusy()
                    onSuccess(result)
                },
                { error -> handleApiError(error) }
            )
        }
    }

    private fun updateBusy() {
        findViewById<ProgressBar>(R.id.progress_bar).visibility =
            if (busy) View.VISIBLE else View.GONE
    }

    private fun handleApiError(error: ApiError) {
        busy = false
        updateBusy()
        if (error.status == 401) auth.invalidateToken()
        showError(error.message)
    }

    private fun handleAuthError(message: String) {
        busy = false
        updateBusy()
        showError(message)
    }

    private fun showError(message: String) {
        setText(R.id.status_text, message)
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun confirm(title: String, message: String, positive: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(positive) { _, _ -> action() }
            .show()
    }

    private fun loadChannel() {
        perform<JSONObject>({ json ->
            val channel = json.optJSONArray("items")?.optJSONObject(0)
            if (channel == null) {
                setText(R.id.channel_output, "No channel was found for this account.")
            } else {
                showChannel(channel)
                setText(R.id.status_text, "Live channel statistics updated.")
            }
        }) { token, success, error ->
            api.channel(token, success, error)
        }
    }

    private fun loadDashboard() {
        val start = value(R.id.dashboard_start)
        val end = value(R.id.dashboard_end)
        if (!validDateRange(start, end)) return
        setText(R.id.status_text, "Loading live channel and video statistics…")
        perform<JSONObject>({ json -> showDashboard(json) }) { token, success, error ->
            api.dashboard(token, start, end, success, error)
        }
    }

    private fun showDashboard(json: JSONObject) {
        val channel = json.optJSONObject("channel")
        if (channel == null) {
            showError("The dashboard did not return a channel.")
            return
        }
        showChannel(channel)
        val videos = json.optJSONArray("videos") ?: JSONArray()
        showVideoItems(videos)

        val analytics = json.optJSONObject("analytics")
        val analyticsError = analytics?.optString("error")?.takeIf { it.isNotBlank() }
        setText(
            R.id.channel_analytics_output,
            if (analyticsError != null) {
                "Channel analytics unavailable: $analyticsError"
            } else {
                formatAnalytics(analytics ?: JSONObject())
            }
        )

        val statistics = channel.optJSONObject("statistics") ?: JSONObject()
        setText(
            R.id.dashboard_output,
            "Live channel summary\n" +
                "Subscribers: ${statistics.optString("subscriberCount", "0")}\n" +
                "Total views: ${statistics.optString("viewCount", "0")}\n" +
                "Channel videos: ${statistics.optString("videoCount", "0")}\n" +
                "Videos loaded: ${videos.length()}\n" +
                "Analytics period: ${value(R.id.dashboard_start)} to ${value(R.id.dashboard_end)}"
        )
        setText(R.id.status_text, "Live dashboard updated.")
    }

    private fun showChannel(channel: JSONObject) {
        setText(R.id.channel_output, channelSummary(channel))
    }

    private fun channelSummary(channel: JSONObject): String {
        val snippet = channel.optJSONObject("snippet") ?: JSONObject()
        val statistics = channel.optJSONObject("statistics") ?: JSONObject()
        val uploads = channel.optJSONObject("contentDetails")
            ?.optJSONObject("relatedPlaylists")
            ?.optString("uploads") ?: ""
        return "${snippet.optString("title")}\n" +
            "Channel ID: ${channel.optString("id")}\n" +
            "Subscribers: ${statistics.optString("subscriberCount", "0")}\n" +
            "Videos: ${statistics.optString("videoCount", "0")}\n" +
            "Views: ${statistics.optString("viewCount", "0")}\n" +
            "Uploads playlist: $uploads"
    }

    private fun loadVideos() {
        perform<JSONArray>({ items -> showVideoItems(items) }) { token, success, error ->
            api.videos(token, success, error)
        }
    }

    private fun searchVideos() {
        val query = value(R.id.search_query)
        if (query.isBlank()) {
            showError("Enter a search query.")
            return
        }
        perform<JSONObject>({ json -> showVideoItems(json.optJSONArray("items") ?: JSONArray()) }) { token, success, error ->
            api.search(token, query, success, error)
        }
    }

    private fun showVideoItems(items: JSONArray) {
        videoItems = (0 until items.length()).mapNotNull { index -> items.optJSONObject(index) }
        val labels = videoItems.map { item ->
            val id = videoId(item)
            val title = item.optJSONObject("snippet")?.optString("title") ?: id
            val statistics = item.optJSONObject("statistics")
            val views = statistics?.optString("viewCount", "0") ?: "0"
            val likes = statistics?.optString("likeCount", "0") ?: "0"
            val comments = statistics?.optString("commentCount", "0") ?: "0"
            val privacy = item.optJSONObject("status")?.optString("privacyStatus") ?: ""
            "$title\n$id • $views views • $likes likes • $comments comments" +
                "${if (privacy.isNotBlank()) " • $privacy" else ""}"
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        findViewById<Spinner>(R.id.videos_spinner).adapter = adapter
        setText(
            R.id.videos_output,
            if (labels.isEmpty()) "No videos found." else labels.joinToString("\n\n")
        )
    }

    private fun videoId(item: JSONObject): String {
        val direct = item.opt("id") as? String
        if (!direct.isNullOrBlank()) return direct
        return item.optJSONObject("id")?.optString("videoId") ?: ""
    }

    private fun loadVideo() {
        val id = value(R.id.video_id)
        if (id.isBlank()) {
            showError("Enter or select a video ID.")
            return
        }
        perform<JSONObject>({ json -> showVideo(json) }) { token, success, error ->
            api.video(token, id, success, error)
        }
    }

    private fun showVideo(json: JSONObject) {
        val snippet = json.optJSONObject("snippet") ?: JSONObject()
        val statistics = json.optJSONObject("statistics") ?: JSONObject()
        val status = json.optJSONObject("status") ?: JSONObject()
        val id = json.optString("id")
        setText(
            R.id.video_output,
            "${snippet.optString("title")}\n" +
                "ID: $id\n" +
                "Views: ${statistics.optString("viewCount", "0")}  " +
                "Likes: ${statistics.optString("likeCount", "0")}  " +
                "Comments: ${statistics.optString("commentCount", "0")}\n" +
                "Privacy: ${status.optString("privacyStatus", "private")}\n" +
                "Publish at: ${status.optString("publishAt", "not scheduled")}\n" +
                "https://www.youtube.com/watch?v=$id"
        )
        editText(R.id.video_id).setText(id)
        editText(R.id.analytics_video_id).setText(id)
        editText(R.id.edit_title).setText(snippet.optString("title"))
        editText(R.id.edit_description).setText(snippet.optString("description"))
        editText(R.id.edit_category).setText(snippet.optString("categoryId", "22"))
        val tags = snippet.optJSONArray("tags")
        editText(R.id.edit_tags).setText(
            (0 until (tags?.length() ?: 0)).joinToString(",") { index ->
                tags?.optString(index) ?: ""
            }
        )
    }

    private fun reviewMetadata() {
        val id = value(R.id.video_id)
        val title = value(R.id.edit_title)
        if (id.isBlank() || title.isBlank()) {
            showError("A video ID and title are required.")
            return
        }
        val description = value(R.id.edit_description)
        val tags = parseTags(value(R.id.edit_tags))
        val category = value(R.id.edit_category).ifBlank { "22" }
        confirm(
            "Save metadata?",
            "Video: $id\nTitle: $title",
            "Save"
        ) {
            perform<JSONObject>({ json ->
                showVideo(json)
                setText(R.id.status_text, "Metadata updated.")
            }) { token, success, error ->
                api.updateVideo(token, id, title, description, tags, category, success, error)
            }
        }
    }

    private fun reviewThumbnail() {
        val id = value(R.id.video_id)
        val file = selectedThumbnailFile
        if (id.isBlank() || file == null) {
            showError("Select a video and a thumbnail image first.")
            return
        }
        confirm(
            "Set thumbnail?",
            "Video: $id\nImage: ${file.name}",
            "Set thumbnail"
        ) {
            perform<JSONObject>({ setText(R.id.status_text, "Thumbnail updated.") }) { token, success, error ->
                api.setThumbnail(token, id, file, mimeType(file), success, error)
            }
        }
    }

    private fun reviewScheduleExisting() {
        val id = value(R.id.video_id)
        if (id.isBlank()) {
            showError("Enter or select a video ID.")
            return
        }
        val schedule = parseSchedule(value(R.id.existing_schedule_at), required = true) ?: return
        confirm(
            "Schedule this video?",
            "Video: $id\nIt will stay private until $schedule. YouTube only allows scheduling for private videos that have never been public.",
            "Schedule"
        ) {
            perform<JSONObject>({ json ->
                showVideo(json)
                setText(R.id.status_text, "Video scheduled for $schedule.")
            }) { token, success, error ->
                api.scheduleVideo(token, id, schedule, success, error)
            }
        }
    }

    private fun reviewPublish() {
        val id = value(R.id.video_id)
        if (id.isBlank()) {
            showError("Enter or select a video ID.")
            return
        }
        confirm(
            "Publish publicly?",
            "This makes video $id visible to everyone on YouTube. Continue only if you explicitly want to publish it.",
            "Publish"
        ) {
            perform<JSONObject>({ json ->
                showVideo(json)
                setText(R.id.status_text, "Video is now public.")
            }) { token, success, error ->
                api.setPrivacy(token, id, "public", success, error)
            }
        }
    }

    private fun reviewUpload() {
        val file = selectedVideoFile
        val title = value(R.id.upload_title)
        if (file == null || title.isBlank()) {
            showError("Choose a video file and enter a title.")
            return
        }
        val scheduleText = value(R.id.upload_schedule_at)
        val schedule = if (scheduleText.isBlank()) {
            null
        } else {
            parseSchedule(scheduleText, required = true) ?: return
        }
        val description = value(R.id.upload_description)
        val tags = parseTags(value(R.id.upload_tags))
        val action = if (schedule == null) "Upload privately" else "Schedule upload"
        val privacy = if (schedule == null) "Private" else "Private until $schedule"
        confirm(
            action,
            "File: ${file.name}\nTitle: $title\nPrivacy: $privacy",
            if (schedule == null) "Upload" else "Schedule"
        ) {
            perform<JSONObject>({ result ->
                val id = result.optString("id")
                setText(R.id.status_text, "Upload complete. Video ID: $id")
                loadVideos()
            }) { token, success, error ->
                api.uploadVideo(token, file, title, description, tags, schedule, success, error)
            }
        }
    }

    private fun loadComments() {
        val id = value(R.id.video_id)
        if (id.isBlank()) {
            showError("Enter or select a video ID.")
            return
        }
        perform<JSONObject>({ json -> showComments(json) }) { token, success, error ->
            api.comments(token, id, success, error)
        }
    }

    private fun showComments(json: JSONObject) {
        val threads = json.optJSONArray("items") ?: JSONArray()
        commentItems = (0 until threads.length()).mapNotNull { index ->
            threads.optJSONObject(index)
                ?.optJSONObject("snippet")
                ?.optJSONObject("topLevelComment")
        }
        val labels = commentItems.map { comment ->
            val snippet = comment.optJSONObject("snippet") ?: JSONObject()
            "${snippet.optString("authorDisplayName", "Unknown")}: ${snippet.optString("textDisplay")}\n${comment.optString("id")}"
        }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        findViewById<Spinner>(R.id.comments_spinner).adapter = adapter
        setText(
            R.id.comments_output,
            if (labels.isEmpty()) "No comments found." else labels.joinToString("\n\n")
        )
    }

    private fun reviewReply() {
        val parentId = value(R.id.comment_id)
        val text = value(R.id.reply_text)
        if (parentId.isBlank() || text.isBlank()) {
            showError("Select a comment and enter a reply.")
            return
        }
        confirm("Post reply?", "Comment: $parentId\nReply: $text", "Reply") {
            perform<JSONObject>({ setText(R.id.status_text, "Reply posted.") }) { token, success, error ->
                api.reply(token, parentId, text, success, error)
            }
        }
    }

    private fun loadAnalytics(retention: Boolean) {
        val id = value(R.id.analytics_video_id)
        val start = value(R.id.analytics_start)
        val end = value(R.id.analytics_end)
        if (id.isBlank()) {
            showError("Enter a video ID for analytics.")
            return
        }
        if (!validDateRange(start, end)) return
        perform<JSONObject>({ json ->
            setText(R.id.analytics_output, formatAnalytics(json))
        }) { token, success, error ->
            api.analytics(token, id, start, end, retention, success, error)
        }
    }

    private fun validDateRange(start: String, end: String): Boolean {
        return try {
            val startDate = LocalDate.parse(start)
            val endDate = LocalDate.parse(end)
            if (startDate.isAfter(endDate)) {
                showError("The analytics start date must be on or before the end date.")
                false
            } else {
                true
            }
        } catch (_: DateTimeParseException) {
            showError("Use YYYY-MM-DD for analytics dates.")
            false
        }
    }

    private fun formatAnalytics(json: JSONObject): String {
        val rows = json.optJSONArray("rows")
        if (rows == null || rows.length() == 0) return "No analytics data for this period."
        val headers = json.optJSONArray("columnHeaders")
        val lines = mutableListOf<String>()
        for (rowIndex in 0 until rows.length()) {
            val row = rows.optJSONArray(rowIndex) ?: continue
            val values = mutableListOf<String>()
            for (columnIndex in 0 until row.length()) {
                val name = headers?.optJSONObject(columnIndex)?.optString("name")
                    ?: "Metric ${columnIndex + 1}"
                val value = row.opt(columnIndex)?.toString() ?: "0"
                values.add("$name: $value")
            }
            if (values.isNotEmpty()) lines.add(values.joinToString("\n"))
        }
        return if (lines.isEmpty()) "No analytics data for this period." else lines.joinToString("\n\n")
    }

    private fun parseTags(value: String): List<String> =
        value.split(",").map { it.trim() }.filter { it.isNotEmpty() }

    private fun parseSchedule(value: String, required: Boolean): String? {
        if (value.isBlank()) {
            if (required) showError("Enter a schedule time in ISO format, for example 2026-12-31T18:00:00Z.")
            return null
        }
        return try {
            OffsetDateTime.parse(value).toInstant().toString()
        } catch (_: DateTimeParseException) {
            showError("Use an ISO date-time with a zone, for example 2026-12-31T18:00:00Z.")
            null
        }
    }

    private fun mimeType(file: File): String =
        URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream"

    private fun copyPickedFile(uri: Uri, video: Boolean) {
        try {
            val mime = contentResolver.getType(uri)
                ?: if (video) "video/*" else "image/*"
            val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "tmp"
            val directory = File(cacheDir, if (video) "uploads" else "images")
            directory.mkdirs()
            val file = File(directory, "${UUID.randomUUID()}.$extension")
            val input = contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not open the selected file.")
            input.use { source ->
                file.outputStream().use { output -> source.copyTo(output) }
            }
            if (video) {
                selectedVideoFile = file
                setText(R.id.upload_file_text, file.name)
                if (value(R.id.upload_title).isBlank()) {
                    editText(R.id.upload_title).setText(file.nameWithoutExtension)
                }
            } else {
                selectedThumbnailFile = file
                setText(R.id.thumbnail_file_text, file.name)
            }
        } catch (error: Exception) {
            showError("Could not read the selected file: ${error.message}")
        }
    }
}
