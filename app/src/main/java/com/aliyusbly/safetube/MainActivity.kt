package com.aliyusbly.safetube

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import coil.compose.AsyncImage
import com.aliyusbly.safetube.data.CachedFeed
import com.aliyusbly.safetube.data.HistoryItem
import com.aliyusbly.safetube.data.LocalStore
import com.aliyusbly.safetube.data.RateLimitedException
import com.aliyusbly.safetube.data.SafeTubeRepository
import com.aliyusbly.safetube.data.SafeVideo
import com.aliyusbly.safetube.data.TRUSTED_CATEGORIES
import com.aliyusbly.safetube.data.TrustedChannel
import com.aliyusbly.safetube.data.defaultTrustedChannels
import com.aliyusbly.safetube.data.normalizeHandle
import com.aliyusbly.safetube.data.safeCategories
import com.aliyusbly.safetube.player.YouTubePlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import retrofit2.HttpException

// A saved feed younger than this is shown without calling YouTube again (saves quota, avoids 429)
private const val FEED_TTL_MS = 3 * 60 * 60 * 1000L
// Minimum gap between two refreshes of the same feed
private const val MIN_REFRESH_MS = 60 * 1000L
private const val SHORTS_KEY = "shorts"
private const val SHORTS_QUERY = "#shorts english facts animals science"

private data class Feed(
    val videos: List<SafeVideo> = emptyList(),
    val nextToken: String? = null,
    val savedAt: Long = 0L
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SafeTubeApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun SafeTubeApp() {
    val context = LocalContext.current
    val view = LocalView.current
    val focusManager = LocalFocusManager.current
    val store = remember { LocalStore(context.filesDir) }
    var apiKey by remember { mutableStateOf(store.loadApiKey()) }
    val repository = remember { SafeTubeRepository(apiKeyProvider = { apiKey }) }
    val scope = rememberCoroutineScope()

    val feeds = remember { mutableStateMapOf<String, Feed>() }
    val lastAttempt = remember { mutableMapOf<String, Long>() }
    var busyKeys by remember { mutableStateOf(setOf<String>()) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by remember { mutableStateOf(0) }
    var selectedCategory by remember { mutableStateOf(safeCategories.first().title) }
    var selectedVideo by remember { mutableStateOf<SafeVideo?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf<List<HistoryItem>>(emptyList()) }
    var searchText by remember { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<SafeVideo>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var trusted by remember { mutableStateOf(defaultTrustedChannels) }
    var showChannels by remember { mutableStateOf(false) }
    val allTabs = remember { safeCategories.map { it.title } + TRUSTED_CATEGORIES }

    fun queryFor(key: String): String =
        if (key == SHORTS_KEY) SHORTS_QUERY else safeCategories.first { it.title == key }.query

    // Loads the first page (reset = true) or the next page (reset = false) of a feed
    suspend fun loadPage(key: String, reset: Boolean) {
        if (key in busyKeys) return
        if (reset) {
            val now = System.currentTimeMillis()
            if (now - (lastAttempt[key] ?: 0L) < MIN_REFRESH_MS) return
            lastAttempt[key] = now
        }
        busyKeys = busyKeys + key
        error = null
        try {
            val shorts = key == SHORTS_KEY
            val isTrusted = key in TRUSTED_CATEGORIES
            var token: String? = if (reset) null else feeds[key]?.nextToken
            var collected = emptyList<SafeVideo>()
            var attempts = 0
            // The filter can reject a whole page: Home may look at 2 pages, Shorts only 1 (saves requests)
            val maxPages = if (shorts || isTrusted) 1 else 2
            while (collected.isEmpty() && attempts < maxPages) {
                val page = if (isTrusted) repository.fetchTrustedPage(key, trusted, token)
                else repository.fetchPage(queryFor(key), key, token, shorts)
                collected = page.videos
                token = page.nextToken
                attempts++
                if (token == null) break
            }
            if (isTrusted) withContext(Dispatchers.IO) { store.saveResolved(repository.resolvedSnapshot()) }
            val existing = feeds[key]?.videos.orEmpty()
            if (reset && collected.isEmpty() && existing.isNotEmpty()) return // keep what we have
            val merged = ((if (reset) emptyList() else existing) + collected).distinctBy { it.id }
            val feed = Feed(merged, token, System.currentTimeMillis())
            feeds[key] = feed
            withContext(Dispatchers.IO) {
                store.saveFeed(key, CachedFeed(feed.videos, feed.nextToken, feed.savedAt))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e, "Unable to load videos")
        } finally {
            busyKeys = busyKeys - key
        }
    }

    // Show the saved feed instantly, then refresh quietly if it is old
    suspend fun ensureFeed(key: String) {
        if (feeds[key] == null) {
            val cached = withContext(Dispatchers.IO) { store.loadFeed(key) }
            if (cached != null) feeds[key] = Feed(cached.videos, cached.nextToken, cached.savedAt)
        }
        val feed = feeds[key]
        val stale = feed == null || feed.videos.isEmpty() ||
            System.currentTimeMillis() - feed.savedAt > FEED_TTL_MS
        if (stale) loadPage(key, reset = true)
    }

    fun openVideo(v: SafeVideo) {
        selectedVideo = v
        scope.launch { history = withContext(Dispatchers.IO) { store.addHistory(v) } }
    }

    fun updateTrusted(newList: List<TrustedChannel>, category: String) {
        trusted = newList
        feeds.remove(category)
        lastAttempt.remove(category)
        scope.launch {
            withContext(Dispatchers.IO) {
                store.saveTrusted(newList)
                // wipe the saved copy of this tab so the change shows up
                store.saveFeed(category, CachedFeed(emptyList(), null, 0L))
            }
            if (tab == 0 && selectedCategory == category) ensureFeed(category)
        }
    }

    val runSearch: () -> Unit = {
        val q = searchText.trim()
        if (q.isNotEmpty() && !searching) {
            focusManager.clearFocus()
            scope.launch {
                searching = true
                error = null
                try {
                    searchResults = repository.search(q)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = friendlyError(e, "Search failed")
                }
                searching = false
            }
        }
    }

    LaunchedEffect(Unit) {
        history = withContext(Dispatchers.IO) { store.loadHistory() }
        trusted = withContext(Dispatchers.IO) { store.loadTrusted() } ?: defaultTrustedChannels
        repository.primeResolved(withContext(Dispatchers.IO) { store.loadResolved() })
    }

    // The moment you open the app (or switch tab/category): show saved videos, refresh if old
    LaunchedEffect(tab, selectedCategory) {
        if (tab == 0) ensureFeed(selectedCategory)
        if (tab == 1) ensureFeed(SHORTS_KEY)
    }

    LaunchedEffect(selectedVideo) { if (selectedVideo == null) fullscreen = false }

    // App's own fullscreen: landscape + hide system bars
    DisposableEffect(fullscreen) {
        val activity = context as? Activity
        val window = activity?.window
        if (activity != null && window != null) {
            val controller = WindowCompat.getInsetsController(window, view)
            if (fullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null) WindowCompat.getInsetsController(window, view)
                .show(WindowInsetsCompat.Type.systemBars())
        }
    }

    BackHandler(enabled = selectedVideo != null) {
        if (fullscreen) fullscreen = false else selectedVideo = null
    }

    val loadingNow = searching ||
        (tab == 0 && selectedCategory in busyKeys) ||
        (tab == 1 && SHORTS_KEY in busyKeys)

    MaterialTheme(colorScheme = darkColorScheme()) {
        if (showChannels) {
            ManageChannelsDialog(
                channels = trusted,
                onAdd = { c ->
                    if (trusted.none { it.category == c.category && it.handle.equals(c.handle, true) }) {
                        updateTrusted(trusted + c, c.category)
                    }
                },
                onRemove = { c -> updateTrusted(trusted - c, c.category) },
                onDismiss = { showChannels = false }
            )
        }
        Scaffold(
            topBar = {
                if (!fullscreen) TopAppBar(
                    title = { Text("SafeTube") },
                    actions = {
                        if (selectedVideo == null && tab == 0) {
                            TextButton(onClick = { showChannels = true }) { Text("Channels") }
                            TextButton(
                                enabled = !loadingNow,
                                onClick = {
                                    val last = lastAttempt[selectedCategory] ?: 0L
                                    if (System.currentTimeMillis() - last < MIN_REFRESH_MS) {
                                        error = "Just refreshed. Try again in a minute."
                                    } else {
                                        scope.launch { loadPage(selectedCategory, reset = true) }
                                    }
                                }
                            ) { Text("Refresh") }
                        }
                    }
                )
            },
            bottomBar = {
                if (!fullscreen && selectedVideo == null) NavigationBar {
                    val labels = listOf("Home", "Shorts", "History", "Settings")
                    val icons = listOf("🏠", "🎬", "🕘", "⚙️")
                    labels.forEachIndexed { i, label ->
                        NavigationBarItem(
                            selected = tab == i,
                            onClick = { tab = i; error = null },
                            icon = { Text(icons[i]) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        ) { padding ->
            val content = Modifier.padding(padding).fillMaxSize()
            val video = selectedVideo
            if (video != null) {
                PlayerScreen(
                    video = video,
                    fullscreen = fullscreen,
                    onBack = { selectedVideo = null },
                    onFullscreen = { fullscreen = true },
                    modifier = content
                )
            } else when (tab) {
                0 -> Column(content) {
                    Text(
                        "Hausa filtered out, except channels you trust (tap Channels)",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = { searchText = it },
                        singleLine = true,
                        placeholder = { Text("Search safe videos") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                        trailingIcon = {
                            TextButton(onClick = runSearch, enabled = searchText.isNotBlank()) {
                                Text("Search")
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                    )
                    if (searchResults != null) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Results for \"${searchText.trim()}\"",
                                style = MaterialTheme.typography.titleSmall
                            )
                            TextButton(onClick = { searchResults = null; searchText = "" }) { Text("Clear") }
                        }
                    }
                    ScrollableTabRow(
                        selectedTabIndex = allTabs.indexOf(selectedCategory).coerceAtLeast(0)
                    ) {
                        allTabs.forEach { title ->
                            Tab(
                                selected = selectedCategory == title,
                                onClick = { selectedCategory = title; searchResults = null; error = null },
                                text = { Text(title) }
                            )
                        }
                    }
                    if (loadingNow) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                    }

                    val feed = feeds[selectedCategory]
                    val current = searchResults ?: feed?.videos.orEmpty()
                    if (current.isEmpty() && !loadingNow) {
                        Column(Modifier.padding(20.dp)) {
                            Text(
                                if (searchResults != null) "No results passed the safety filter."
                                else "No filtered videos yet.",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                if (selectedCategory in TRUSTED_CATEGORIES &&
                                    trusted.none { it.category == selectedCategory }
                                ) "No channels in this tab yet. Tap Channels (top right) and add one by its @handle."
                                else "Only embeddable videos that pass the filter (or come from your trusted channels) are shown. Tap Refresh or try again in a minute.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    val listState = rememberLazyListState()
                    LaunchedEffect(selectedCategory) { listState.scrollToItem(0) }
                    // Near the bottom -> quietly load the next page (like YouTube's endless feed)
                    LaunchedEffect(listState, selectedCategory, searchResults == null) {
                        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                            .collect { last ->
                                val f = feeds[selectedCategory]
                                if (searchResults == null && f != null && f.nextToken != null &&
                                    f.videos.isNotEmpty() && last >= f.videos.size - 3
                                ) loadPage(selectedCategory, reset = false)
                            }
                    }
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(current, key = { it.id }) { v -> VideoCard(v) { openVideo(v) } }
                    }
                }

                1 -> ShortsScreen(
                    videos = feeds[SHORTS_KEY]?.videos.orEmpty(),
                    loading = SHORTS_KEY in busyKeys,
                    hasMore = feeds[SHORTS_KEY]?.nextToken != null,
                    error = error,
                    onNeedMore = {
                        if (SHORTS_KEY !in busyKeys) scope.launch { loadPage(SHORTS_KEY, reset = false) }
                    },
                    onPlayed = { v ->
                        scope.launch { history = withContext(Dispatchers.IO) { store.addHistory(v) } }
                    },
                    modifier = content
                )

                2 -> HistoryScreen(
                    history = history,
                    onOpen = { openVideo(it) },
                    onClear = {
                        history = emptyList()
                        scope.launch { withContext(Dispatchers.IO) { store.clearHistory() } }
                    },
                    modifier = content
                )

                else -> SettingsScreen(
                    savedApiKey = apiKey,
                    onSaveApiKey = { newKey ->
                        apiKey = newKey.trim()
                        scope.launch(Dispatchers.IO) { store.saveApiKey(newKey) }
                        feeds.clear()
                        lastAttempt.clear()
                        error = "API key saved. Return to Home or Shorts to load videos."
                    },
                    onClearApiKey = {
                        apiKey = ""
                        scope.launch(Dispatchers.IO) { store.clearApiKey() }
                        feeds.clear()
                        error = "API key removed. Add a key to use YouTube features."
                    },
                    modifier = content
                )
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    savedApiKey: String,
    onSaveApiKey: (String) -> Unit,
    onClearApiKey: () -> Unit,
    modifier: Modifier = Modifier
) {
    var apiKeyInput by remember(savedApiKey) { mutableStateOf(savedApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall)
        Text("YouTube Data API", style = MaterialTheme.typography.titleMedium)
        Text(
            "Add your own YouTube Data API v3 key. SafeTube uses this key for search, video details, and trusted-channel feeds.",
            style = MaterialTheme.typography.bodyMedium
        )
        OutlinedTextField(
            value = apiKeyInput,
            onValueChange = { apiKeyInput = it; message = null },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("YouTube API key") },
            placeholder = { Text("Paste your API key") },
            visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None
                else androidx.compose.ui.text.input.PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { showKey = !showKey }) { Text(if (showKey) "Hide" else "Show") }
            }
        )
        Button(
            onClick = {
                if (apiKeyInput.isBlank()) message = "Enter an API key first."
                else { onSaveApiKey(apiKeyInput); message = "API key saved on this device." }
            },
            enabled = apiKeyInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Save API key") }
        if (savedApiKey.isNotBlank()) {
            OutlinedButton(onClick = { onClearApiKey(); apiKeyInput = "" }, modifier = Modifier.fillMaxWidth()) {
                Text("Remove saved API key")
            }
            Text("An API key is saved on this device.", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("No API key saved yet.", style = MaterialTheme.typography.bodySmall)
        }
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        HorizontalDivider()
        Text("How to get a key", style = MaterialTheme.typography.titleMedium)
        Text("1. Open Google Cloud Console and create or select a project.\n2. Enable YouTube Data API v3.\n3. Create an API key under APIs & Services → Credentials.\n4. Paste the key above and tap Save API key.")
        Text(
            "Privacy and security: the key is stored in this app's private internal storage on this device. It is not uploaded by SafeTube or included in this public source code. Android private storage is not encrypted by this app, so protect your device and restrict the key in Google Cloud Console (Android app restriction and API restriction). Do not reuse a production server key.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.secondary
        )
    }
}

@Composable
private fun ManageChannelsDialog(
    channels: List<TrustedChannel>,
    onAdd: (TrustedChannel) -> Unit,
    onRemove: (TrustedChannel) -> Unit,
    onDismiss: () -> Unit
) {
    var handle by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(TRUSTED_CATEGORIES.first()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        title = { Text("Trusted channels") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                Text(
                    "Videos from these channels skip the Hausa filter. Only add channels you have checked yourself.",
                    style = MaterialTheme.typography.bodySmall
                )
                Spacer(Modifier.height(8.dp))
                if (channels.isEmpty()) Text("No channels yet.")
                channels.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(c.handle)
                            Text(
                                c.category,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        TextButton(onClick = { onRemove(c) }) { Text("Remove") }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text("Add a channel", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = handle,
                    onValueChange = { handle = it },
                    singleLine = true,
                    placeholder = { Text("@channelhandle or channel link") },
                    modifier = Modifier.fillMaxWidth()
                )
                TRUSTED_CATEGORIES.forEach { cat ->
                    Row(
                        Modifier.fillMaxWidth().clickable { category = cat },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = category == cat, onClick = { category = cat })
                        Text(cat)
                    }
                }
                Button(
                    enabled = handle.isNotBlank(),
                    onClick = {
                        onAdd(TrustedChannel(normalizeHandle(handle), category))
                        handle = ""
                    }
                ) { Text("Add channel") }
            }
        }
    )
}

@Composable
private fun VideoCard(video: SafeVideo, onClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            AsyncImage(
                model = video.thumbnailUrl,
                contentDescription = video.title,
                modifier = Modifier.width(132.dp).height(82.dp)
            )
            Column(Modifier.weight(1f)) {
                Text(video.title, style = MaterialTheme.typography.titleSmall, maxLines = 3)
                Spacer(Modifier.height(5.dp))
                Text(
                    video.channel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }
}

@Composable
private fun PlayerScreen(
    video: SafeVideo,
    fullscreen: Boolean,
    onBack: () -> Unit,
    onFullscreen: () -> Unit,
    modifier: Modifier
) {
    Column(modifier) {
        if (!fullscreen) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onBack) { Text("← Back") }
                TextButton(onClick = onFullscreen) { Text("Fullscreen ⛶") }
            }
            Text(video.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(12.dp))
        }
        YouTubePlayer(
            videoId = video.id,
            modifier = if (fullscreen) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().aspectRatio(16f / 9f)
        )
        if (!fullscreen) {
            Text("Channel: ${video.channel}", modifier = Modifier.padding(12.dp))
            Text(
                "YouTube player controls and links are provided by YouTube and cannot be removed.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShortsScreen(
    videos: List<SafeVideo>,
    loading: Boolean,
    hasMore: Boolean,
    error: String?,
    onNeedMore: () -> Unit,
    onPlayed: (SafeVideo) -> Unit,
    modifier: Modifier
) {
    if (videos.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (loading) CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(
                    error ?: if (loading) "Loading Shorts…" else "No Shorts passed the filter yet.",
                    color = if (error != null) MaterialTheme.colorScheme.error else Color.Unspecified
                )
            }
        }
    } else {
        val pagerState = rememberPagerState(pageCount = { videos.size })
        val scope = rememberCoroutineScope()

        LaunchedEffect(pagerState.currentPage, videos.size) {
            if (hasMore && pagerState.currentPage >= videos.size - 3) onNeedMore()
        }
        LaunchedEffect(pagerState.currentPage) {
            videos.getOrNull(pagerState.currentPage)?.let(onPlayed)
        }

        Box(modifier.background(Color.Black)) {
            VerticalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                val v = videos[page]
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    // Only the visible Short has a live player; neighbours are cheap thumbnails
                    if (page == pagerState.currentPage) {
                        YouTubePlayer(videoId = v.id, autoplay = true, modifier = Modifier.fillMaxSize())
                    } else {
                        AsyncImage(
                            model = v.thumbnailUrl,
                            contentDescription = v.title,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Column(Modifier.align(Alignment.BottomStart).padding(start = 16.dp, bottom = 72.dp, end = 80.dp)) {
                        Text(v.title, color = Color.White, maxLines = 2, style = MaterialTheme.typography.titleSmall)
                        Text(v.channel, color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            // Next / previous buttons (always work, even where the video area eats swipes)
            Column(Modifier.align(Alignment.CenterEnd).padding(8.dp)) {
                FilledTonalButton(
                    enabled = pagerState.currentPage > 0,
                    onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage - 1) } }
                ) { Text("▲") }
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(
                    enabled = pagerState.currentPage < videos.size - 1,
                    onClick = { scope.launch { pagerState.animateScrollToPage(pagerState.currentPage + 1) } }
                ) { Text("▼") }
            }
        }
    }
}

@Composable
private fun HistoryScreen(
    history: List<HistoryItem>,
    onOpen: (SafeVideo) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier
) {
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Watch history", style = MaterialTheme.typography.titleMedium)
            if (history.isNotEmpty()) TextButton(onClick = onClear) { Text("Clear history") }
        }
        if (history.isEmpty()) {
            Text("Videos you watch will appear here.", modifier = Modifier.padding(16.dp))
        }
        LazyColumn(
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(history, key = { it.video.id }) { item -> VideoCard(item.video) { onOpen(item.video) } }
        }
    }
}

private fun friendlyError(e: Exception, fallback: String): String = when {
    e is RateLimitedException ->
        "YouTube is rate-limiting this app. Requests are paused for about ${e.seconds} seconds."
    e is HttpException -> when (e.code()) {
        429 -> "YouTube says too many requests (429). Wait a minute or two, then try again."
        403 -> "YouTube refused the request (403). The daily quota may be used up, or the API key is restricted."
        400 -> "YouTube rejected the request (400). Check the API key."
        else -> "YouTube error (HTTP ${e.code()})."
    }
    else -> e.message ?: fallback
}
