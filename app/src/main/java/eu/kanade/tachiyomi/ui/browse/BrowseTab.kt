package eu.kanade.tachiyomi.ui.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.result.ResultEffect
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.browse.BrowseScreen
import eu.kanade.tachiyomi.ui.home.TopLevelRoute
import eu.kanade.tachiyomi.ui.main.MainActivity
import mihon.core.navigation.BrowseSourceRoute
import mihon.core.navigation.GlobalSearchRoute
import mihon.core.navigation.LocalNavigator
import mihon.core.navigation.MangaRoute

@Composable
fun BrowseTab() {
    val context = LocalContext.current
    val navigator = LocalNavigator.current

    val viewModel = metroViewModel<BrowseViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()

    BrowseScreen(
        state = state,
        getManga = { viewModel.getManga(it) },
        onClickSource = { source ->
            navigator.push(BrowseSourceRoute(source.id, null))
        },
        onClickItem = { manga ->
            navigator.push(MangaRoute(manga.id, true))
        },
        onLongClickItem = { manga ->
            navigator.push(MangaRoute(manga.id, true))
        },
        onClickSearch = {
            navigator.push(GlobalSearchRoute())
        },
        onRefresh = {
            viewModel.loadPopularManga(isRefresh = true)
        },
    )

    LaunchedEffect(Unit) {
        (context as? MainActivity)?.ready = true
    }

    ResultEffect<Unit>(resultKey = TopLevelRoute.Browse.reselectEventKey) {
        navigator.push(GlobalSearchRoute())
    }
}

data object BrowseShowExtensionsEvent
