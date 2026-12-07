package eu.kanade.tachiyomi.source.builtin.picacg

import com.picaapi.PicaClient
import com.picaapi.PicaTokenStore
import com.picacomic.fregata.objects.requests.SignInBody
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/** Shares a commit boundary for App credentials, persisted tokens and account changes. */
internal class PicacgSession(
    private val client: () -> PicaClient,
    private val tokenStore: PicaTokenStore,
) {
    private val lock = Any()
    private var generation = 0L
    private var pendingLogin: LoginFlight? = null

    private data class LoginAttempt(
        val generation: Long,
        val client: PicaClient,
        val account: String,
        val password: String,
    )

    private class LoginFlight(val attempt: LoginAttempt) {
        val completion = CompletableFuture<Unit>()
    }

    fun login(account: String, password: String, saveCredentials: () -> Unit) {
        val flight = synchronized(lock) {
            invalidatePendingLogin()
            LoginFlight(LoginAttempt(++generation, client(), account, password)).also { pendingLogin = it }
        }
        completeLogin(flight, saveCredentials)
    }

    private fun completeLogin(flight: LoginFlight, saveCredentials: () -> Unit = {}) {
        try {
            val attempt = flight.attempt
            // signIn does not publish a token. Neither network I/O nor waiting holds the lifecycle lock.
            val result = attempt.client.signIn(SignInBody(attempt.account, attempt.password))
            synchronized(lock) {
                check(attempt.generation == generation && pendingLogin === flight) { "PicACG 登录会话已变更，请重试" }
                val token = result.getOrThrow().token
                tokenStore.saveToken(token)
                generation++
                attempt.client.updateAuthorization(token)
                saveCredentials()
                pendingLogin = null
                flight.completion.complete(Unit)
            }
        } catch (error: Throwable) {
            synchronized(lock) {
                if (pendingLogin === flight) pendingLogin = null
                flight.completion.completeExceptionally(error)
            }
        }
        awaitLogin(flight)
    }

    private fun awaitLogin(flight: LoginFlight) {
        try {
            flight.completion.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        }
    }

    // Called only under lock; invalidate waiters immediately, without waiting for the old response.
    private fun invalidatePendingLogin() {
        pendingLogin?.completion?.completeExceptionally(IllegalStateException("PicACG 登录会话已变更，请重试"))
        pendingLogin = null
    }

    fun logout(clearCredentials: () -> Unit) = synchronized(lock) {
        generation++
        invalidatePendingLogin()
        tokenStore.saveToken(null)
        client().updateAuthorization(null)
        clearCredentials()
    }

    fun ensureLoggedIn(credentials: () -> Pair<String, String>?) {
        val (flight, owner) = synchronized(lock) {
            val current = client()
            if (!current.authorization.isNullOrBlank()) return
            // A manual login also occupies this slot, so automatic callers cannot supersede it.
            pendingLogin?.let { return@synchronized it to false }
            val token = tokenStore.loadToken()
            if (!token.isNullOrBlank()) {
                current.updateAuthorization(token)
                return
            }
            val (account, password) = credentials()
                ?: throw IllegalStateException("PicACG 需要登录才能浏览。请点击屏幕下方或右上角的【登录账号】。")
            LoginFlight(LoginAttempt(++generation, current, account, password)).also { pendingLogin = it } to true
        }
        if (owner) completeLogin(flight) else awaitLogin(flight)
    }

    class Snapshot internal constructor(val client: PicaClient, internal val generation: Long)

    fun snapshot(): Snapshot = synchronized(lock) {
        val current = client()
        val token = current.authorization
        check(!token.isNullOrBlank()) { "PicACG 需要登录" }
        // Pin the token as well as checking the generation: an account switch after
        // the check must still never send a toggle authenticated as the new user.
        Snapshot(PicaClient(current.config.copy(authorization = token)), generation)
    }

    fun checkCurrent(snapshot: Snapshot) = synchronized(lock) {
        check(snapshot.generation == generation) { "PicACG 账号已变更，请重试" }
    }
}
