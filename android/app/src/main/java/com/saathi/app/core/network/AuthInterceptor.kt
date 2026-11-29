package com.saathi.app.core.network

import com.saathi.app.core.datastore.SessionStore
import dagger.Lazy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AuthInterceptor @Inject constructor(
    private val sessionStore: SessionStore,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val token = runBlocking { sessionStore.sessionFlow.first().accessToken }
        val request = if (!token.isNullOrBlank() && chain.request().header("Authorization") == null) {
            chain.request().newBuilder()
                .header("Authorization", "Bearer $token")
                .build()
        } else {
            chain.request()
        }
        return chain.proceed(request)
    }
}

@Singleton
class TokenAuthenticator @Inject constructor(
    private val sessionStore: SessionStore,
    private val apiService: Lazy<SaathiApiService>,
) : Authenticator {
    private val refreshMutex = Mutex()

    override fun authenticate(route: Route?, response: Response): Request? {
        if (response.request.url.encodedPath.contains("/auth/")) return null

        return runBlocking {
            refreshMutex.withLock {
                val session = sessionStore.sessionFlow.first()
                val currentAccess = session.accessToken
                val failedAccess = response.request.header("Authorization")?.removePrefix("Bearer ")
                if (!currentAccess.isNullOrBlank() && currentAccess != failedAccess) {
                    return@withLock response.request.newBuilder()
                        .header("Authorization", "Bearer $currentAccess")
                        .build()
                }

                val refreshToken = session.refreshToken ?: return@withLock null
                val deviceId = sessionStore.getOrCreateDeviceId()
                val refreshResp = apiService.get().refresh(RefreshRequest(refreshToken, deviceId))
                if (!refreshResp.isSuccessful || refreshResp.body() == null) {
                    sessionStore.clear()
                    return@withLock null
                }

                val body = refreshResp.body()!!
                sessionStore.saveAuth(
                    accessToken = body.accessToken,
                    refreshToken = body.refreshToken,
                    userId = body.user.id,
                    accountType = body.user.accountType,
                    displayName = body.user.displayName,
                    preferredLanguage = body.user.preferredLanguage,
                    activeElderId = session.activeElderId ?: body.user.id,
                )

                response.request.newBuilder()
                    .header("Authorization", "Bearer ${body.accessToken}")
                    .build()
            }
        }
    }
}
