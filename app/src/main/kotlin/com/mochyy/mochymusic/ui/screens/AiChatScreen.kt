package com.mochyy.mochymusic.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.backend.CatalogBackend
import com.mochyy.mochymusic.constants.OpenRouterApiKey
import com.mochyy.mochymusic.constants.OpenRouterBaseUrlKey
import com.mochyy.mochymusic.constants.OpenRouterModelKey
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.module.catalog.SearchFilter
import com.mochyy.mochymusic.module.catalog.SongItem
import com.mochyy.mochymusic.module.catalog.WatchEndpoint
import com.mochyy.mochymusic.playback.queues.YouTubeQueue
import com.mochyy.mochymusic.utils.rememberPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private val history = mutableStateListOf<Pair<String, String>>()
private val client = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()

private const val PROMPT = "Ты музыкальный приятель внутри плеера. Отвечай коротко, по-русски, без воды. " +
    "Если просят включить музыку, добавь в конце отдельную строку: PLAY: исполнитель - песня"

private suspend fun ask(key: String, url: String, model: String): String = withContext(Dispatchers.IO) {
    val messages = JSONArray().put(JSONObject().put("role", "system").put("content", PROMPT))
    history.takeLast(20).forEach { (role, text) ->
        messages.put(JSONObject().put("role", role).put("content", text))
    }
    val body = JSONObject().put("model", model).put("messages", messages).toString()
    val request = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $key")
        .post(body.toRequestBody("application/json".toMediaType()))
        .build()
    client.newCall(request).execute().use { response ->
        if (!response.isSuccessful) error("Ошибка ${response.code}")
        JSONObject(response.body!!.string())
            .getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }
}

@Composable
fun AiChatScreen() {
    val player = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()
    var key by rememberPreference(OpenRouterApiKey, defaultValue = "")
    val baseUrl by rememberPreference(OpenRouterBaseUrlKey, defaultValue = "")
    val model by rememberPreference(OpenRouterModelKey, defaultValue = "")
    var input by remember { mutableStateOf("") }
    var keyInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    fun send() {
        val text = input.trim()
        if (text.isEmpty() || busy) return
        input = ""
        status = ""
        busy = true
        history.add("user" to text)
        scope.launch {
            runCatching {
                val url = baseUrl.ifBlank { "https://openrouter.ai/api/v1/chat/completions" }
                require(url.startsWith("https://")) { "Нужен https-адрес" }
                val reply = ask(key, url, model.ifBlank { "openrouter/free" })
                history.add("assistant" to reply)
                val query = reply.lines().lastOrNull { it.startsWith("PLAY:") }?.removePrefix("PLAY:")?.trim()
                if (!query.isNullOrEmpty()) {
                    val song = CatalogBackend.search(query, SearchFilter.FILTER_SONG)
                        .getOrThrow().items.filterIsInstance<SongItem>().firstOrNull()
                    if (song == null) status = "Не нашёл: $query"
                    else player?.playQueue(YouTubeQueue(WatchEndpoint(videoId = song.id), song.toMediaMetadata()))
                }
            }.onFailure { status = it.message ?: "Не получилось" }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize()
            .windowInsetsPadding(LocalPlayerAwareWindowInsets.current)
            .imePadding()
            .padding(12.dp)
    ) {
        if (key.isBlank()) {
            Text("Вставь ключ с openrouter.ai")
            OutlinedTextField(keyInput, { keyInput = it }, Modifier.fillMaxWidth(), singleLine = true)
            Button(onClick = { key = keyInput.trim() }) { Text("Сохранить") }
        } else {
            LazyColumn(Modifier.weight(1f), reverseLayout = true) {
                items(history.asReversed()) { (role, text) ->
                    Text(
                        (if (role == "user") "Ты: " else "ИИ: ") + text,
                        Modifier.padding(vertical = 6.dp)
                    )
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.error)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f))
                TextButton(onClick = { send() }) { Text("Отправить") }
            }
        }
    }
}
