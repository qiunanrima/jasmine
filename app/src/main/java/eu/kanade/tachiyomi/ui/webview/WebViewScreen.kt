package eu.kanade.tachiyomi.ui.webview

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.zacsweers.metrox.viewmodel.assistedMetroViewModel
import eu.kanade.presentation.webview.WebViewScreenContent
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mihon.core.navigation.LocalAssistUrl
import mihon.core.navigation.WebViewRoute
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
fun WebViewScreen(
    route: WebViewRoute,
    onNavigateUp: () -> Unit,
) {
    val setAssistUrl = LocalAssistUrl.current
    val context = LocalContext.current

    if (!remember { WebViewUtil.supportsWebView(context) }) {
        LaunchedEffect(Unit) {
            context.toast(MR.strings.information_webview_required, Toast.LENGTH_LONG)
            onNavigateUp()
        }
        return
    }

    val viewModel =
        assistedMetroViewModel<WebViewViewModel, WebViewViewModel.Factory> { create(sourceId = route.sourceId) }

    val headers by viewModel.headers.collectAsState()
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var awaitingEx by remember { mutableStateOf(false) }
    if (headers == null) {
        LoadingScreen()
        return
    }

    WebViewScreenContent(
        onNavigateUp = onNavigateUp,
        initialTitle = route.initialTitle,
        url = route.url,
        headers = if (route.ehLogin) emptyMap() else headers.orEmpty(),
        defaultUserAgentProvider = viewModel::defaultUserAgentProvider,
        onUrlChange = setAssistUrl,
        onShare = { viewModel.shareWebpage(context, it) },
        onOpenInBrowser = { viewModel.openInBrowser(context, it) },
        onClearCookies = viewModel::clearCookies,
        onPageFinished = { webView, pageUrl ->
            val host = pageUrl.toHttpUrlOrNull()?.host
            if (route.ehLogin && !importing &&
                (
                    host == "forums.e-hentai.org" || (!awaitingEx && host == "e-hentai.org") ||
                        (awaitingEx && host in listOf("exhentai.org", "e-hentai.org"))
                    )
            ) {
                importing = true
                scope.launch {
                    delay(750)
                    var result = viewModel.importEhLogin()
                    repeat(2) { attempt ->
                        if (result.isSuccess) return@repeat
                        result = viewModel.importEhLogin()
                        if (result.isSuccess) return@repeat
                        if (attempt < 2) delay(1000)
                    }
                    if (result.isSuccess) {
                        if (!awaitingEx) {
                            awaitingEx = true
                            webView.loadUrl("https://exhentai.org/")
                        } else {
                            onNavigateUp()
                        }
                    }
                    importing = false
                }
            }
        },
    )
}
