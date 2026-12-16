package com.intellij.settingsSync.jba.auth

import com.intellij.settingsSync.jba.SettingsSyncJbaBundle
import com.intellij.ui.JBAccountInfoService.AccessTokenResult
import com.intellij.ui.JBAccountInfoService.AuthRequired
import com.jetbrains.cloudconfig.auth.AuthProvider
import com.jetbrains.cloudconfig.auth.JbaJwtTokenAuthProvider
import com.jetbrains.cloudconfig.exception.UnauthorizedException
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicBoolean

/** The audience of the Settings Sync (Cloud Config) backend. */
internal const val SETTINGS_SYNC_AUDIENCE: String = "settings-sync"

/** Thrown when the user has to log in again to get an access token. */
internal class LoginRequiredException(message: String) : UnauthorizedException(message)

/**
 * Authenticates Cloud Config requests with `Authorization: Bearer <global access token>` for [SETTINGS_SYNC_AUDIENCE],
 * or with the JBA ID token when no access token can be issued (see [authenticateWithIdToken]).
 *
 * The token is requested on every request; the platform caches and refreshes it.
 * When the server rejects a token, the communicator repeats the request with a re-issued token once (see [onUnauthorized]).
 */
internal class GlobalAccessTokenAuthProvider(private val authService: JBAAuthService) : AuthProvider {
  private val reissueOnNextRequest = AtomicBoolean(false)
  private val reissueAttempted = AtomicBoolean(false)

  override fun authenticate(connection: HttpURLConnection) {
    when (val result = authService.getGlobalAccessToken(reissueOnNextRequest.get())) {
      is AccessTokenResult.AccessToken -> {
        // cleared only once a token is issued: after a failed re-issue the platform still caches the rejected token
        reissueOnNextRequest.set(false)
        connection.setRequestProperty("Authorization", "Bearer ${result.accessToken}")
      }
      is AuthRequired -> authenticateWithIdToken(connection)
      is AccessTokenResult.RequestFailed -> throw IOException(
        result.httpStatusCode?.let { SettingsSyncJbaBundle.message("auth.access.token.request.failed.status", it, result.message) }
        ?: SettingsSyncJbaBundle.message("auth.access.token.request.failed", result.message))
    }
  }

  /**
   * No access token without a shared refresh token, e.g., when the user has logged in with an IDE that doesn't store it.
   * The server still accepts the JBA ID token of such a user, so the user doesn't have to log in again.
   */
  private fun authenticateWithIdToken(connection: HttpURLConnection) {
    val idToken = authService.getAccountInfoService()?.idToken
                  ?: throw LoginRequiredException(SettingsSyncJbaBundle.message("auth.access.token.login.required"))
    JbaJwtTokenAuthProvider(idToken).authenticate(connection)
  }

  /**
   * Called when the server answered 401.
   * @return true if the next request re-issues the token; false if a re-issued token has been rejected as well.
   *   A failed re-issue stays pending for the requests after it.
   */
  fun onUnauthorized(): Boolean {
    if (!reissueAttempted.compareAndSet(false, true)) return false
    reissueOnNextRequest.set(true)
    return true
  }

  /** After a request the server has accepted, or a login change: a later 401 gets a re-issue attempt again. */
  fun reset() {
    reissueAttempted.set(false)
  }
}
