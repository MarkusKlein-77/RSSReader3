package com.example.hello.shared

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.kamel.image.KamelImage
import io.kamel.image.asyncPainterResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class ArticleListEntry(
    val article: ArticleHeader,
    val markedForDeletion: Boolean = false,
)

@Composable
fun App(configurationStore: ConfigurationStore) {
    val api = remember { MinifluxApi() }
    DisposableEffect(api) { onDispose { api.close() } }
    val appUpdater = rememberAppUpdater()
    DisposableEffect(appUpdater) {
        onDispose { appUpdater?.close() }
    }
    val scope = rememberCoroutineScope()
    val openArticle = rememberArticleOpener()
    val initialConfiguration = remember(configurationStore) { configurationStore.load() }
    var configuration by remember(configurationStore) { mutableStateOf(initialConfiguration) }
    var showConfiguration by remember(configurationStore) {
        mutableStateOf(initialConfiguration == null)
    }
    var serverUrl by remember { mutableStateOf(initialConfiguration?.serverUrl.orEmpty()) }
    var accessToken by remember { mutableStateOf(initialConfiguration?.accessToken.orEmpty()) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var articleEntries by remember { mutableStateOf<List<ArticleListEntry>>(emptyList()) }
    val unreadArticles: List<ArticleHeader> = articleEntries.map { it.article }
    var showAllArticles by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }
    var isRefreshing by remember { mutableStateOf(false) }
    var isConnecting by remember { mutableStateOf(false) }
    var markAllReadInProgress by remember { mutableStateOf(false) }
    var pendingReadIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var availableUpdate by remember { mutableStateOf<AppUpdate?>(null) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var updateError by remember { mutableStateOf<String?>(null) }
    var isCheckingForUpdate by remember { mutableStateOf(false) }
    var isInstallingUpdate by remember { mutableStateOf(false) }
    var backgroundArticleRetry by remember { mutableStateOf<Job?>(null) }
    val lazyGridState: LazyGridState = rememberLazyGridState()
    val previousVisibleIndex = remember { mutableStateOf<Int?>(null) }

    fun checkForUpdates(showCurrentBuild: Boolean) {
        val updater = appUpdater ?: return
        if (isCheckingForUpdate) return
        scope.launch {
            isCheckingForUpdate = true
            updateStatus = "Checking for updates..."
            updateError = null
            try {
                availableUpdate = updater.checkForUpdate()
                updateStatus = if (availableUpdate == null && showCurrentBuild) {
                    "RSS Reader is up to date."
                } else {
                    null
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                updateStatus = null
                updateError = exception.message ?: "Could not check for updates. Try again later."
            } finally {
                isCheckingForUpdate = false
            }
        }
    }

    LaunchedEffect(appUpdater) {
        if (appUpdater != null) checkForUpdates(showCurrentBuild = false)
    }

    suspend fun loadArticles(
        configurationToLoad: MinifluxConfiguration,
        includeRead: Boolean,
        refreshServer: Boolean,
    ) {
        backgroundArticleRetry?.cancel()
        backgroundArticleRetry = null
        isRefreshing = true
        refreshError = null
        readError = null
        pendingReadIds = emptySet()
        previousVisibleIndex.value = null
        try {
            if (refreshServer) {
                val hasFeedsDueForRefresh = api.hasFeedsDueForRefresh(configurationToLoad)
                if (hasFeedsDueForRefresh) {
                    api.refreshFeeds(configurationToLoad)
                    delay(5_000)
                }
                articleEntries = api.loadArticles(configurationToLoad, includeRead)
                    .map { ArticleListEntry(it) }
                if (hasFeedsDueForRefresh) {
                    delay(30_000)
                    try {
                        articleEntries = api.loadArticles(configurationToLoad, includeRead)
                            .map { ArticleListEntry(it) }
                    } catch (exception: CancellationException) {
                        throw exception
                    } catch (_: Exception) {
                        backgroundArticleRetry = scope.launch {
                            delay(BACKGROUND_ARTICLE_RETRY_DELAY_MILLIS)
                            if (configuration != configurationToLoad || showAllArticles != includeRead) {
                                return@launch
                            }
                            try {
                                articleEntries = api.loadArticles(configurationToLoad, includeRead)
                                    .map { ArticleListEntry(it) }
                            } catch (retryException: CancellationException) {
                                throw retryException
                            } catch (_: Exception) {
                                // Keep background retry failures quiet; manual refresh remains available.
                            }
                        }
                    }
                }
            } else {
                articleEntries = api.loadArticles(configurationToLoad, includeRead)
                    .map { ArticleListEntry(it) }
            }
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            refreshError = formatMinifluxError(exception, "Could not refresh articles. Check your connection.")
        } finally {
            isRefreshing = false
        }
    }

    suspend fun markArticleAsRead(articleId: Long) {
        val selectedConfiguration = configuration ?: return
        if (articleId in pendingReadIds || showAllArticles || isRefreshing) return

        pendingReadIds = pendingReadIds + articleId
        readError = null
        try {
            api.markArticleRead(selectedConfiguration, articleId)
            articleEntries = articleEntries.map { entry ->
                if (entry.article.id == articleId) entry.copy(markedForDeletion = true) else entry
            }
        } catch (exception: CancellationException) {
            pendingReadIds = pendingReadIds - articleId
            throw exception
        } catch (exception: Exception) {
            pendingReadIds = pendingReadIds - articleId
            readError = "Could not mark the article as read. " +
                formatMinifluxError(exception, "Check your connection and try again.")
        }
    }

    suspend fun markAllArticlesAsRead() {
        val selectedConfiguration = configuration ?: return
        if (markAllReadInProgress || isRefreshing || showAllArticles || unreadArticles.isEmpty()) return

        val idsToMark = unreadArticles.map { it.id }
        markAllReadInProgress = true
        pendingReadIds = pendingReadIds + idsToMark.toSet()
        readError = null
        try {
            api.markAllArticlesRead(selectedConfiguration, idsToMark)
            articleEntries = emptyList()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            readError = "Could not mark articles as read. " +
                formatMinifluxError(exception, "Check your connection and try again.")
        } finally {
            pendingReadIds = pendingReadIds - idsToMark.toSet()
            markAllReadInProgress = false
        }
    }

    LaunchedEffect(configuration) {
        configuration?.let { loadArticles(it, showAllArticles, refreshServer = true) }
    }

    LaunchedEffect(
        articleEntries,
        showAllArticles,
        configuration,
        isRefreshing,
        lazyGridState.firstVisibleItemIndex,
        lazyGridState.firstVisibleItemScrollOffset,
    ) {
        if (
            isRefreshing ||
            showAllArticles ||
            configuration == null ||
            unreadArticles.isEmpty()
        ) {
            return@LaunchedEffect
        }

        val currentVisibleIndex = lazyGridState.firstVisibleItemIndex
        val previousIndex = previousVisibleIndex.value
        if (previousIndex != null && currentVisibleIndex < previousIndex) {
            val idsToRemove = articleEntries
                .mapIndexedNotNull { index, entry ->
                    if (entry.markedForDeletion && index <= currentVisibleIndex + 1 && entry.article.id !in pendingReadIds) {
                        entry.article.id
                    } else {
                        null
                    }
                }
                .toSet()

            if (idsToRemove.isNotEmpty()) {
                articleEntries = articleEntries.filterNot { it.article.id in idsToRemove }
            }
        }
        previousVisibleIndex.value = currentVisibleIndex

        val readCutoffIndex = currentVisibleIndex - 3
        if (readCutoffIndex <= 0) return@LaunchedEffect

        val idsToMark = articleEntries
            .mapIndexedNotNull { index, entry ->
                if (index < readCutoffIndex && entry.article.id !in pendingReadIds && !entry.markedForDeletion) {
                    entry.article.id
                } else {
                    null
                }
            }
            .toSet()

        for (articleId in idsToMark) {
            markArticleAsRead(articleId)
        }
    }

    MaterialTheme {
        Column(
            modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text("RSS Reader", style = MaterialTheme.typography.titleLarge)
                Row {
                    TextButton(
                        onClick = {
                            val includeRead = !showAllArticles
                            showAllArticles = includeRead
                            configuration?.let { selected ->
                                scope.launch {
                                    loadArticles(selected, includeRead, refreshServer = includeRead)
                                }
                            }
                        },
                        enabled = configuration != null && !isRefreshing && !markAllReadInProgress,
                        contentPadding = PaddingValues(horizontal = 4.dp),
                    ) {
                        Text(if (showAllArticles) "Unread articles" else "All articles")
                    }
                    if (!showAllArticles) {
                        IconButton(
                            onClick = {
                                scope.launch { markAllArticlesAsRead() }
                            },
                            enabled = configuration != null && !isRefreshing && !markAllReadInProgress && unreadArticles.isNotEmpty(),
                        ) {
                            Icon(Icons.Outlined.DoneAll, contentDescription = "Mark all unread articles as read")
                        }
                    }
                    IconButton(
                        onClick = {
                            configuration?.let { selected ->
                                scope.launch {
                                    loadArticles(selected, showAllArticles, refreshServer = true)
                                }
                            }
                        },
                        enabled = configuration != null && !isRefreshing && !markAllReadInProgress,
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh articles")
                    }
                    IconButton(
                        onClick = {
                            serverUrl = configuration?.serverUrl.orEmpty()
                            accessToken = configuration?.accessToken.orEmpty()
                            validationError = null
                            showConfiguration = true
                        },
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Configure Miniflux")
                    }
                }
            }

            updateError?.let { message ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(message, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { updateError = null }) { Text("Dismiss") }
                }
            }

            if (configuration == null) {
                Text("Configure a Miniflux server to get started.")
            } else {
                when {
                    isRefreshing -> Text("Refreshing articles...")
                    refreshError != null -> Text(refreshError!!, color = MaterialTheme.colorScheme.error)
                    readError != null -> Text(readError!!, color = MaterialTheme.colorScheme.error)
                    unreadArticles.isEmpty() -> Text(
                        if (showAllArticles) "No articles." else "No unread articles.",
                    )
                }
                BoxWithConstraints(modifier = Modifier.weight(1f)) {
                    val tileSpacing = 12.dp
                    val minimumTileWidth = 180.dp
                    val columnCount = ((maxWidth + tileSpacing) / (minimumTileWidth + tileSpacing))
                        .toInt()
                        .coerceIn(1, 8)

                    LazyVerticalGrid(
                        state = lazyGridState,
                        columns = GridCells.Fixed(columnCount),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(tileSpacing),
                        verticalArrangement = Arrangement.spacedBy(tileSpacing),
                    ) {
                        items(articleEntries, key = { entry -> entry.article.id }) { entry ->
                            ArticleTile(
                                article = entry.article,
                                onClick = { entry.article.url.takeIf(String::isNotBlank)?.let(openArticle) },
                                markedForDeletion = entry.markedForDeletion,
                            )
                        }
                    }
                }
            }
        }

        if (showConfiguration) {
            AlertDialog(
                onDismissRequest = { if (configuration != null) showConfiguration = false },
                title = { Text("Miniflux configuration") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = serverUrl,
                            onValueChange = {
                                serverUrl = it
                                validationError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Server URL") },
                            placeholder = { Text("https://miniflux.example.com") },
                            singleLine = true,
                            enabled = !isConnecting,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        )
                        OutlinedTextField(
                            value = accessToken,
                            onValueChange = {
                                accessToken = it
                                validationError = null
                            },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Access token") },
                            singleLine = true,
                            enabled = !isConnecting,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        )
                        configurationStore.storageNotice?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                        if (appUpdater != null) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    "Release version: ${appUpdater.currentVersionName}",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        enabled = !isCheckingForUpdate && !isInstallingUpdate,
                                        onClick = { checkForUpdates(showCurrentBuild = true) },
                                    ) {
                                        Text(if (isCheckingForUpdate) "Checking..." else "Check for updates")
                                    }
                                    updateStatus?.let {
                                        Text(it, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        validationError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !isConnecting,
                        onClick = {
                            val normalizedUrl = normalizeServerUrl(serverUrl)
                            when {
                                normalizedUrl == null -> validationError =
                                    "Enter a valid HTTP or HTTPS server URL."
                                accessToken.isBlank() -> validationError =
                                    "Enter the Miniflux access token."
                                else -> {
                                    val updatedConfiguration = MinifluxConfiguration(
                                        serverUrl = normalizedUrl,
                                        accessToken = accessToken.trim(),
                                    )
                                    scope.launch {
                                        isConnecting = true
                                        validationError = null
                                        try {
                                            api.validate(updatedConfiguration)
                                            configurationStore.save(updatedConfiguration)
                                            configuration = updatedConfiguration
                                            showConfiguration = false
                                        } catch (exception: CancellationException) {
                                            throw exception
                                        } catch (exception: Exception) {
                                            validationError = formatMinifluxError(
                                                exception,
                                                "Could not connect to Miniflux. Check the URL and access token.",
                                            )
                                        } finally {
                                            isConnecting = false
                                        }
                                    }
                                }
                            }
                        },
                    ) {
                        Text(if (isConnecting) "Connecting..." else "Connect")
                    }
                },
                dismissButton = {
                    Row {
                        if (configuration != null) {
                            TextButton(
                                enabled = !isConnecting,
                                onClick = {
                                    try {
                                        configurationStore.clear()
                                        configuration = null
                                        articleEntries = emptyList()
                                        refreshError = null
                                        serverUrl = ""
                                        accessToken = ""
                                        validationError = null
                                    } catch (_: Exception) {
                                        validationError = "Could not clear the saved configuration."
                                    }
                                },
                            ) {
                                Text("Forget")
                            }
                            TextButton(
                                enabled = !isConnecting,
                                onClick = { showConfiguration = false },
                            ) {
                                Text("Cancel")
                            }
                        }
                    }
                },
            )
        }

        val update = availableUpdate
        if (update != null && !showConfiguration) {
            AlertDialog(
                onDismissRequest = {
                    availableUpdate = null
                    updateError = null
                },
                title = { Text("Update available") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Version ${update.versionName} (build ${update.buildNumber}) is ready to install.")
                        Text(update.summary)
                        Text(
                            "Commit ${update.commitSha.take(7)} · ${update.builtAt}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        updateError?.let {
                            Text(it, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !isInstallingUpdate,
                        onClick = {
                            val updater = appUpdater ?: return@TextButton
                            scope.launch {
                                isInstallingUpdate = true
                                updateError = null
                                try {
                                    updater.install(update)
                                    availableUpdate = null
                                    updateStatus = "The system update installer was opened."
                                } catch (exception: CancellationException) {
                                    throw exception
                                } catch (exception: Exception) {
                                    updateError = exception.message
                                        ?: "Could not start the update. Try again later."
                                } finally {
                                    isInstallingUpdate = false
                                }
                            }
                        },
                    ) {
                        Text(if (isInstallingUpdate) "Preparing..." else "Update")
                    }
                },
                dismissButton = {
                    Row {
                        TextButton(
                            enabled = !isInstallingUpdate,
                            onClick = { openArticle(update.releasePageUrl) },
                        ) {
                            Text("Build details")
                        }
                        TextButton(
                            enabled = !isInstallingUpdate,
                            onClick = {
                                availableUpdate = null
                                updateError = null
                            },
                        ) {
                            Text("Later")
                        }
                    }
                },
            )
        }
    }
}

private const val BACKGROUND_ARTICLE_RETRY_DELAY_MILLIS = 3 * 60 * 1000L

@Composable
private fun ArticleTile(
    article: ArticleHeader,
    onClick: () -> Unit,
    markedForDeletion: Boolean = false,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(180f / 260f)
            .alpha(if (markedForDeletion) 0.55f else 1f)
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                article.imageUrl?.takeIf(String::isNotBlank)?.let { imageUrl ->
                    KamelImage(
                        resource = asyncPainterResource(data = imageUrl),
                        contentDescription = article.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f)),
                            ),
                        ),
                )
                Text(
                    text = article.title,
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier.size(22.dp).clip(RoundedCornerShape(4.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Language,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    article.sourceIconUrl?.takeIf(String::isNotBlank)?.let { iconUrl ->
                        KamelImage(
                            resource = asyncPainterResource(data = iconUrl),
                            contentDescription = "${article.sourceTitle} icon",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = article.sourceTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Text(
                        text = formatPublishedAt(article.publishedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}