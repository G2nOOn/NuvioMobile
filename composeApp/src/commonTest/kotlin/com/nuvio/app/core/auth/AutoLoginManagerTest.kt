package com.nuvio.app.core.auth

import kotlin.test.Test
import kotlin.test.assertEquals

class AutoLoginManagerTest {
    @Test
    fun resolvesNoneWhenCredentialsAreBlank() {
        assertEquals(AutoLoginMode.NONE, resolveAutoLoginMode(AutoLoginCredentials()))
        assertEquals(
            AutoLoginMode.NONE,
            resolveAutoLoginMode(AutoLoginCredentials(email = "user@example.com", password = "")),
        )
        assertEquals(
            AutoLoginMode.NONE,
            resolveAutoLoginMode(AutoLoginCredentials(accessToken = "token-only")),
        )
    }

    @Test
    fun prefersTokenModesOverEmailPassword() {
        assertEquals(
            AutoLoginMode.ACCESS_AND_REFRESH_TOKEN,
            resolveAutoLoginMode(
                AutoLoginCredentials(
                    accessToken = "access",
                    refreshToken = "refresh",
                    email = "user@example.com",
                    password = "secret",
                ),
            ),
        )
        assertEquals(
            AutoLoginMode.REFRESH_TOKEN,
            resolveAutoLoginMode(
                AutoLoginCredentials(
                    refreshToken = "refresh",
                    email = "user@example.com",
                    password = "secret",
                ),
            ),
        )
        assertEquals(
            AutoLoginMode.EMAIL_PASSWORD,
            resolveAutoLoginMode(
                AutoLoginCredentials(
                    email = "user@example.com",
                    password = "secret",
                ),
            ),
        )
    }
}
