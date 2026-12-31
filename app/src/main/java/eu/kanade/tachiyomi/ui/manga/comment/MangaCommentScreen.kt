package eu.kanade.tachiyomi.ui.manga.comment

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.presentation.browse.components.AlignedSourceLoginDialog
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.tachiyomi.source.builtin.base.AlignedComment
import eu.kanade.tachiyomi.source.builtin.base.BaseAlignedMangaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.core.navigation.LocalNavigator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.screens.EmptyScreen

/**
 * 漫画评论页面，支持 PicACG、JMComic、E-Hentai 等图源的评论列表、分页加载与交互。
 */
data class MangaCommentScreen(
    val mangaId: Long,
    val initialComicTitle: String? = null,
) {

    @Composable
    fun Content() {
        val navigator = LocalNavigator.current
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }
        val commentState = remember { CommentScreenState(scope) }

        val comments = commentState.comments
        val replyCache = commentState.replyCache
        val replyPagination = commentState.replyPagination
        val isLoading by commentState::isLoading
        val isRefreshing by commentState::isRefreshing
        val currentPage by commentState::currentPage
        val totalComments by commentState::totalComments
        val hasNextPage by commentState::hasNextPage
        val refreshVersion by commentState::refreshVersion
        val failedPage by commentState::failedPage
        val isSubmitting by commentState::isSubmitting
        var inputText by commentState::inputText
        var replyTarget by commentState::replyTarget

        var manga by remember { mutableStateOf<Manga?>(null) }
        var alignedSource by remember { mutableStateOf<BaseAlignedMangaSource?>(null) }
        var comicId by remember { mutableStateOf<String?>(null) }

        var showLoginDialog by remember { mutableStateOf(false) }

        val listState = rememberLazyListState()

        fun loadComments(page: Int, isRefresh: Boolean = false) {
            val src = alignedSource ?: return
            val cId = comicId ?: return
            val _ = commentState.load(
                page = page,
                isRefresh = isRefresh,
                fetch = { src.fetchComments(cId, it) },
                onError = { snackbarHostState.showSnackbar("加载评论失败: ${it.message ?: "未知错误"}") },
            )
        }

        // 初始化加载漫画与图源
        LaunchedEffect(mangaId) {
            withContext(Dispatchers.IO) {
                val m = context.appGraph.getManga.await(mangaId) ?: return@withContext
                manga = m
                val s = context.appGraph.sourceManager.get(m.source) as? BaseAlignedMangaSource
                alignedSource = s
                comicId = s?.extractComicId(m.url)
            }
            loadComments(page = 1)
        }

        // 滑动到底部自动加载更多
        LaunchedEffect(listState) {
            snapshotFlow {
                val layoutInfo = listState.layoutInfo
                val totalItems = layoutInfo.totalItemsCount
                val lastVisibleIndex = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                val shouldLoad = totalItems > 0 && lastVisibleIndex >= totalItems - 3 &&
                    hasNextPage && !isLoading && !isRefreshing && failedPage == null
                if (shouldLoad) currentPage + 1 to refreshVersion else null
            }
                .distinctUntilChanged()
                .filter { it != null }
                .collect { request ->
                    loadComments(page = request!!.first)
                }
        }

        Scaffold(
            topBar = {
                val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
                AppBar(
                    titleContent = {
                        val countText = if (totalComments > 0) " ($totalComments)" else ""
                        AppBarTitle(
                            title = "评论$countText",
                            subtitle = manga?.title ?: initialComicTitle,
                        )
                    },
                    navigateUp = navigator::pop,
                    actions = {
                        AppBarActions(
                            actions = listOf(
                                AppBar.Action(
                                    title = "刷新",
                                    icon = MaterialSymbols.Rounded.Refresh,
                                    onClick = {
                                        loadComments(page = 1, isRefresh = true)
                                    },
                                ),
                            ),
                        )
                    },
                    scrollBehavior = scrollBehavior,
                )
            },
            bottomBar = {
                val src = alignedSource
                if (src != null && src.supportsComments) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .imePadding(),
                        tonalElevation = 3.dp,
                        shadowElevation = 8.dp,
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        ) {
                            // 回复目标指示
                            replyTarget?.let { target ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "回复 @${target.author}：${target.content.take(20)}...",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = { replyTarget = null },
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = MaterialSymbols.Rounded.Close,
                                            contentDescription = "取消回复",
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                }
                            }

                            if (src.canPostComment) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutlinedTextField(
                                        value = inputText,
                                        onValueChange = { inputText = it.take(200) },
                                        placeholder = {
                                            Text(
                                                text = if (replyTarget != null) "写下你的回复..." else "发表你的评论...",
                                                style = MaterialTheme.typography.bodyMedium,
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                        maxLines = 3,
                                        shape = RoundedCornerShape(20.dp),
                                    )

                                    IconButton(
                                        onClick = {
                                            if (inputText.isBlank() || isSubmitting) return@IconButton
                                            val cId = comicId ?: return@IconButton
                                            val _ = commentState.submit(
                                                post = { content, target ->
                                                    if (target != null) {
                                                        src.replyComment(cId, target.id, content)
                                                    } else {
                                                        src.postComment(cId, content)
                                                    }
                                                },
                                                onSuccess = {
                                                    loadComments(page = 1, isRefresh = true)
                                                    snackbarHostState.showSnackbar("评论发送成功！")
                                                },
                                                onError = { snackbarHostState.showSnackbar(it.message ?: "发表失败") },
                                            )
                                        },
                                        enabled = inputText.isNotBlank() && !isSubmitting,
                                    ) {
                                        if (isSubmitting) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(22.dp),
                                                strokeWidth = 2.dp,
                                            )
                                        } else {
                                            Icon(
                                                imageVector = MaterialSymbols.Rounded.Check,
                                                contentDescription = "发送",
                                                tint = if (inputText.isNotBlank()) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface.copy(
                                                        alpha = 0.38f,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            } else if (!src.isUserLoggedIn && src.requiresLogin) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "登录后即可发表评论",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    TextButton(onClick = { showLoginDialog = true }) {
                                        Text("立即登录")
                                    }
                                }
                            }
                        }
                    }
                }
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { paddingValues ->
            PullRefresh(
                refreshing = isRefreshing,
                enabled = !isLoading,
                onRefresh = { loadComments(page = 1, isRefresh = true) },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
            ) {
                when {
                    isLoading && comments.isEmpty() -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    comments.isEmpty() -> {
                        if (failedPage != null) {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { failedPage?.let { loadComments(it) } }) {
                                    Text("加载评论失败，点击重试")
                                }
                            }
                        } else {
                            EmptyScreen(
                                message = "暂无评论，快来抢首评吧！",
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                    else -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            itemsIndexed(
                                items = comments,
                                key = { index, item -> "${item.id}_${item.floor}_$index" },
                            ) { index, comment ->
                                val cacheVersion = refreshVersion
                                CommentCardItem(
                                    comment = comment,
                                    loadedReplies = replyCache[comment.id] ?: comment.replies,
                                    repliesPage = replyPagination[comment.id]?.first ?: 1,
                                    hasNextRepliesPage = replyPagination[comment.id]?.second ?: false,
                                    refreshVersion = refreshVersion,
                                    onRepliesChanged = { replies, page, hasNext ->
                                        commentState.updateReplies(comment.id, cacheVersion, replies, page, hasNext)
                                    },
                                    alignedSource = alignedSource,
                                    context = context,
                                    floor = if (comment.floor > 0) comment.floor else (comments.size - index),
                                    canReply = alignedSource?.canPostComment == true,
                                    onReply = {
                                        replyTarget = comment
                                    },
                                    onReplyTarget = { targetReply ->
                                        replyTarget = targetReply
                                    },
                                    onLike = { target ->
                                        val res = alignedSource?.likeComment(target.id)
                                        if (res?.isSuccess == true) {
                                            commentState.confirmLike(target.id)
                                            snackbarHostState.showSnackbar(
                                                if (target.isLiked) "取消点赞成功！" else "点赞成功！",
                                            )
                                            true
                                        } else {
                                            res?.exceptionOrNull()?.let { if (it is CancellationException) throw it }
                                            val msg = res?.exceptionOrNull()?.message ?: "点赞未支持"
                                            snackbarHostState.showSnackbar(msg)
                                            false
                                        }
                                    },
                                )
                            }

                            if (failedPage != null) {
                                item {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        TextButton(onClick = { failedPage?.let { loadComments(it) } }) {
                                            Text("加载评论失败，点击重试")
                                        }
                                    }
                                }
                            } else if (hasNextPage && isLoading) {
                                item {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(16.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showLoginDialog && alignedSource != null) {
            AlignedSourceLoginDialog(
                source = alignedSource!!,
                onDismissRequest = { showLoginDialog = false },
                onLoginSuccess = {
                    showLoginDialog = false
                    loadComments(page = 1, isRefresh = true)
                },
            )
        }
    }
}

@Composable
private fun CommentCardItem(
    comment: AlignedComment,
    loadedReplies: List<AlignedComment>,
    repliesPage: Int,
    hasNextRepliesPage: Boolean,
    refreshVersion: Int,
    onRepliesChanged: (List<AlignedComment>, Int, Boolean) -> Unit,
    alignedSource: BaseAlignedMangaSource?,
    context: Context,
    floor: Int,
    canReply: Boolean,
    onReply: () -> Unit,
    onReplyTarget: (AlignedComment) -> Unit,
    onLike: suspend (AlignedComment) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var expandedReplies by remember { mutableStateOf(false) }
    var repliesJob by remember { mutableStateOf<Job?>(null) }
    var repliesGeneration by remember { mutableIntStateOf(0) }
    var isRepliesLoading by remember { mutableStateOf(false) }
    var repliesError by remember { mutableStateOf<String?>(null) }

    fun loadReplies(page: Int) {
        val src = alignedSource ?: return
        val generation = ++repliesGeneration
        repliesJob?.cancel()
        repliesJob = scope.launch {
            isRepliesLoading = true
            repliesError = null
            try {
                val pageResult = src.fetchCommentReplies(comment.id, page)
                if (generation != repliesGeneration) return@launch
                onRepliesChanged(
                    ((if (page == 1) emptyList() else loadedReplies) + pageResult.comments).distinctBy { it.id },
                    pageResult.currentPage,
                    pageResult.hasNextPage,
                )
            } catch (e: Throwable) {
                if (e is CancellationException) throw e
                repliesError = e.message ?: "加载回复失败"
            } finally {
                if (generation == repliesGeneration) isRepliesLoading = false
            }
        }
    }

    LaunchedEffect(refreshVersion) {
        repliesGeneration++
        repliesJob?.cancel()
        isRepliesLoading = false
        if (expandedReplies) loadReplies(1)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (comment.isTop) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 用户信息行
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 头像
                if (!comment.avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(comment.avatarUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = comment.author,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                // 作者、等级与时间
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = comment.author,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (comment.level > 0) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "Lv.${comment.level}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }

                        if (comment.isTop) {
                            Surface(
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.primary,
                            ) {
                                Text(
                                    text = "置顶",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val timeStr = comment.formattedTime
                        if (timeStr.isNotBlank()) {
                            Text(
                                text = timeStr,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (comment.slogan != null) {
                            Text(
                                text = comment.slogan,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.outline,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // 楼层标记
                Text(
                    text = "#$floor",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            // 评论正文
            Text(
                text = comment.content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth(),
            )

            // 操作底栏（点赞、回复、子评论展开）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (alignedSource?.supportsCommentLikes == true) {
                    CommentLikeButton(comment = comment, onLike = onLike)
                }

                // 子回复展开按钮
                if (loadedReplies.isNotEmpty() || comment.replyCount > 0) {
                    Spacer(modifier = Modifier.width(8.dp))
                    TextButton(
                        onClick = {
                            if (!expandedReplies) {
                                expandedReplies = true
                                if (loadedReplies.isEmpty() && comment.replyCount > 0) {
                                    loadReplies(page = 1)
                                }
                            } else {
                                expandedReplies = false
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        val count = if (loadedReplies.isNotEmpty()) loadedReplies.size else comment.replyCount
                        Text(
                            text = if (expandedReplies) "收起回复 ($count)" else "查看回复 ($count)",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                // 回复按钮
                if (canReply) {
                    Spacer(modifier = Modifier.width(4.dp))
                    TextButton(
                        onClick = onReply,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = "回复",
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }

            // 展开的子回复列表
            if (expandedReplies) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isRepliesLoading && loadedReplies.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        }
                    } else if (repliesError != null && loadedReplies.isEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = repliesError ?: "加载回复失败",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            TextButton(onClick = { loadReplies(page = 1) }) {
                                Text("重试", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    } else {
                        loadedReplies.forEach { reply ->
                            SubReplyItem(
                                reply = reply,
                                context = context,
                                canLike = alignedSource?.supportsCommentLikes == true,
                                canReply = canReply,
                                onLike = onLike,
                                onReply = { onReplyTarget(reply) },
                            )
                        }

                        if (hasNextRepliesPage) {
                            if (isRepliesLoading) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                            } else {
                                TextButton(
                                    onClick = { loadReplies(repliesPage + 1) },
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                ) {
                                    Text("加载更多回复...", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubReplyItem(
    reply: AlignedComment,
    context: Context,
    canReply: Boolean,
    canLike: Boolean,
    onLike: suspend (AlignedComment) -> Boolean,
    onReply: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!reply.avatarUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(reply.avatarUrl)
                            .crossfade(true)
                            .build(),
                        contentDescription = reply.author,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Person,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = reply.author,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "#${reply.floor.coerceAtLeast(0)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (reply.level > 0) {
                            Surface(
                                shape = RoundedCornerShape(3.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "Lv.${reply.level}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 0.5.dp),
                                )
                            }
                        }
                    }
                    val timeStr = reply.formattedTime
                    if (timeStr.isNotBlank()) {
                        Text(
                            text = timeStr,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (canReply) {
                    TextButton(
                        onClick = onReply,
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                    ) {
                        Text("回复", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Text(
                text = reply.content,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 34.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                if (canLike) CommentLikeButton(comment = reply, onLike = onLike)
            }
        }
    }
}

@Composable
private fun CommentLikeButton(
    comment: AlignedComment,
    onLike: suspend (AlignedComment) -> Boolean,
) {
    val scope = rememberCoroutineScope()
    var isLoading by remember(comment.id) { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = !isLoading) {
                scope.launch {
                    isLoading = true
                    try {
                        val _ = onLike(comment)
                    } finally {
                        isLoading = false
                    }
                }
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = MaterialSymbols.Rounded.Favorite,
            contentDescription = if (comment.isLiked) "取消点赞" else "点赞",
            tint = if (comment.isLiked) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(16.dp),
        )
        if (comment.likesCount > 0) {
            Text(
                text = "${comment.likesCount}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
