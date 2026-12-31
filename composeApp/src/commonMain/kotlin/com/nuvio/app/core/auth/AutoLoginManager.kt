package com.nuvio.app.core.auth

import co.touchlab.kermit.Logger
import com.nuvio.app.core.network.SupabaseProvider
import io.github.jan.supabase.auth.auth
import kotlinx.coroutines.CancellationException

// Fork: Build-time silent auto-login for personal CI-built IPAs.
// Security: Never log emails, passwords, access tokens, or refresh tokens.

internal enum class AutoLoginMode {
    NONE,
    REFRESH_TOKEN,
    ACCESS_AND_REFRESH_TOKEN,
    EMAIL_PASSWORD,
}

internal data class AutoLoginCredentials(
    val refreshToken: String = "",
    val accessToken: String = "",
    val email: String = "",
    val password: String = "",
)

internal fun resolveAutoLoginMode(credentials: AutoLoginCredentials): AutoLoginMode = when {
    credentials.accessToken.isNotBlank() && credentials.refreshToken.isNotBlank() ->
        AutoLoginMode.ACCESS_AND_REFRESH_TOKEN
    credentials.refreshToken.isNotBlank() ->
        AutoLoginMode.REFRESH_TOKEN
    credentials.email.isNotBlank() && credentials.password.isNotBlank() ->
        AutoLoginMode.EMAIL_PASSWORD
    else -> AutoLoginMode.NONE
}

internal object AutoLoginManager {
    private val log = Logger.withTag("AutoLoginManager")
    private var attemptedInCurrentProcess = false

    fun hasEmbeddedCredentials(
        credentials: AutoLoginCredentials = currentCredentials(),
    ): Boolean = resolveAutoLoginMode(credentials) != AutoLoginMode.NONE

    fun markHandled() {
        attemptedInCurrentProcess = true
    }

    /**
     * Attempts a single silent login if:
     * 1) No local anonymous or Supabase session is saved.
     * 2) Build-time credentials were injected via CI secrets into [AutoLoginConfig].
     * 3) An attempt has not already run during this app process (prevents sign-out loops).
     *
     * On success, supabase-kt persists the returned session in platform secure/local storage,
     * so subsequent launches restore the session automatically without re-running login.
     */
    suspend fun attemptIfNeeded(
        credentials: AutoLoginCredentials = currentCredentials(),
    ): Boolean {
        if (attemptedInCurrentProcess) return false
        if (AuthStorage.loadAnonymousUserId() != null) {
            attemptedInCurrentProcess = true
            return false
        }
        if (SupabaseProvider.client.auth.currentSessionOrNull() != null) {
            attemptedInCurrentProcess = true
            return false
        }

        val mode = resolveAutoLoginMode(credentials)
        if (mode == AutoLoginMode.NONE) {
            attemptedInCurrentProcess = true
            return false
        }

        attemptedInCurrentProcess = true
        log.i { "Attempting build-time auto-login (mode=$mode)" }

        return try {
            val result = when (mode) {
                AutoLoginMode.ACCESS_AND_REFRESH_TOKEN -> AuthRepository.importBuildTimeSession(
                    accessToken = credentials.accessToken.trim(),
                    refreshToken = credentials.refreshToken.trim(),
                )
                AutoLoginMode.REFRESH_TOKEN -> AuthRepository.signInWithRefreshToken(
                    refreshToken = credentials.refreshToken.trim(),
                )
                AutoLoginMode.EMAIL_PASSWORD -> AuthRepository.signInWithEmail(
                    email = credentials.email.trim(),
                    password = credentials.password,
                )
                AutoLoginMode.NONE -> return false
            }
            if (result.isSuccess) {
                log.i { "Build-time auto-login succeeded (mode=$mode)" }
                true
            } else {
                log.w { "Build-time auto-login failed (mode=$mode)" }
                AuthRepository.clearError()
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            log.w { "Build-time auto-login threw an error (mode=$mode)" }
            AuthRepository.clearError()
            false
        }
    }

    private fun currentCredentials(): AutoLoginCredentials = AutoLoginCredentials(
        refreshToken = AutoLoginConfig.REFRESH_TOKEN,
        accessToken = AutoLoginConfig.ACCESS_TOKEN,
        email = AutoLoginConfig.EMAIL,
        password = AutoLoginConfig.PASSWORD,
    )
}
