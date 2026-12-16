package com.intellij.settingsSync

import com.intellij.idea.TestFor
import com.intellij.openapi.application.ApplicationManager
import com.intellij.settingsSync.core.ServerState
import com.intellij.settingsSync.core.SettingsSnapshot
import com.intellij.settingsSync.core.SettingsSyncMain
import com.intellij.settingsSync.core.SettingsSyncPushResult
import com.intellij.settingsSync.core.SettingsSyncSettings
import com.intellij.settingsSync.core.getLocalApplicationInfo
import com.intellij.settingsSync.core.auth.SettingsSyncAuthService
import com.intellij.settingsSync.jba.CloudConfigServerCommunicator
import com.intellij.settingsSync.jba.CloudConfigVersionContext
import com.intellij.settingsSync.jba.auth.JBAAuthService
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.ui.JBAccountInfoService
import com.intellij.ui.JBAccountInfoService.AccessTokenResult
import com.jetbrains.cloudconfig.CloudConfigFileClientV2
import com.jetbrains.cloudconfig.Configuration
import com.jetbrains.cloudconfig.FileVersionInfo
import com.jetbrains.cloudconfig.exception.UnauthorizedException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.spy
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import java.util.Date
import java.util.concurrent.CompletableFuture

private const val AUDIENCE = "settings-sync"

@TestApplication
@OptIn(ExperimentalCoroutinesApi::class)
internal class SettingsSyncAuthTest {

  private lateinit var testScope: TestScope

  /** `Authorization` headers of the requests the server has received */
  private val receivedAuthorization = mutableListOf<String?>()

  /** Bodies of the write requests the server has received */
  private val writtenContent = mutableListOf<String>()

  private fun dummyFileVersionInfo(): FileVersionInfo {
    return object : FileVersionInfo() {
      override fun getVersionId(): String {
        return "aaaaa"
      }

      override fun getModifiedDate(): Date {
        return Date()
      }

      override fun isLatest(): Boolean {
        return true
      }
    }
  }

  @BeforeEach
  fun setUp() {
    testScope = TestScope(StandardTestDispatcher(TestCoroutineScheduler()))
  }

  private fun loggedInAccountInfoService(): JBAccountInfoService {
    val accountInfoService = mock<JBAccountInfoService>()
    `when`(accountInfoService.userData).thenReturn(JBAccountInfoService.JBAData("id", "login", "user@example.com", "User"))
    return accountInfoService
  }

  private fun JBAccountInfoService.issues(forceTokenReissue: Boolean, result: AccessTokenResult) {
    `when`(getGlobalAccessToken(AUDIENCE, forceTokenReissue)).thenReturn(CompletableFuture.completedFuture(result))
  }

  /** Like the platform cache: [initial] until a re-issue is forced, [reissued] from then on. */
  private fun JBAccountInfoService.issuesCached(initial: String, reissued: String) {
    var current = initial
    `when`(getGlobalAccessToken(AUDIENCE, false)).thenAnswer {
      CompletableFuture.completedFuture<AccessTokenResult>(AccessTokenResult.AccessToken(current))
    }
    `when`(getGlobalAccessToken(AUDIENCE, true)).thenAnswer {
      current = reissued
      CompletableFuture.completedFuture<AccessTokenResult>(AccessTokenResult.AccessToken(current))
    }
  }

  private fun authService(accountInfoService: JBAccountInfoService): JBAAuthService {
    val authServiceSpy = spy(JBAAuthService(testScope))
    ApplicationManager.getApplication().replaceService(SettingsSyncAuthService::class.java, authServiceSpy, SettingsSyncMain.getInstance())
    `when`(authServiceSpy.getAccountInfoService()).thenReturn(accountInfoService)
    return authServiceSpy
  }

  /** A communicator whose server accepts a request when [accepts] returns true for its `Authorization` header. */
  private fun communicator(authService: JBAAuthService, accepts: (String?) -> Boolean): CloudConfigServerCommunicator {
    return object : CloudConfigServerCommunicator("http://localhost:7777/cloudconfig", authService) {
      override fun createCloudConfigClient(url: String, versionContext: CloudConfigVersionContext): CloudConfigFileClientV2? {
        // the parent method decides whether there is a client at all
        super.createCloudConfigClient(url, versionContext) ?: return null

        return object : CloudConfigFileClientV2(url, Configuration(), CloudConfigServerCommunicator.DUMMY_E_TAG_STORAGE,
                                                CloudConfigVersionContext()) {
          override fun getLatestVersion(file: String?): FileVersionInfo {
            val connection = RecordingConnection()
            authProvider.authenticate(connection)
            val authorization = connection.getRequestProperty("Authorization")
            receivedAuthorization.add(authorization)
            if (!accepts(authorization)) {
              throw UnauthorizedException("Invalid credentials!!!")
            }
            return dummyFileVersionInfo()
          }

          override fun write(file: String, content: InputStream) {
            val connection = RecordingConnection()
            authProvider.authenticate(connection)
            val authorization = connection.getRequestProperty("Authorization")
            receivedAuthorization.add(authorization)
            // the body is sent before the server answers
            writtenContent.add(content.readAllBytes().decodeToString())
            if (!accepts(authorization)) {
              throw UnauthorizedException("Invalid credentials!!!")
            }
          }
        }
      }
    }
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `request carries the settings-sync global access token`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, AccessTokenResult.AccessToken("ACCESS-TOKEN"))
    val authService = authService(accountInfoService)

    communicator(authService) { it == "Bearer ACCESS-TOKEN" }.checkServerState()

    assertFalse(receivedAuthorization.isEmpty())
    assertTrue(receivedAuthorization.all { it == "Bearer ACCESS-TOKEN" })
    assertNull(authService.getPendingUserAction("jba"))
  }

  @Test
  @TestFor(issues = ["IDEA-307565", "IJPL-252261"])
  fun `rejected token is re-issued within the same request`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issuesCached(initial = "OLD-TOKEN", reissued = "NEW-TOKEN")
    val authService = authService(accountInfoService)

    // the Backup and Sync settings page makes a single check with a new communicator
    val state = communicator(authService) { it == "Bearer NEW-TOKEN" }.checkServerState()

    assertFalse(state is ServerState.Error)
    assertEquals("Bearer OLD-TOKEN", receivedAuthorization.first())
    assertTrue(receivedAuthorization.drop(1).isNotEmpty())
    assertTrue(receivedAuthorization.drop(1).all { it == "Bearer NEW-TOKEN" })
    verify(accountInfoService, times(1)).getGlobalAccessToken(AUDIENCE, true)
    assertNull(authService.getPendingUserAction("jba"))
    verify(authService, never()).invalidateAuth()
  }

  @Test
  @TestFor(issues = ["IDEA-343073", "IJPL-252261"])
  fun `login is required when the re-issued token is rejected too`() {
    SettingsSyncSettings.getInstance().syncEnabled = true
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, AccessTokenResult.AccessToken("OLD-TOKEN"))
    accountInfoService.issues(forceTokenReissue = true, AccessTokenResult.AccessToken("NEW-TOKEN"))
    val authService = authService(accountInfoService)
    val communicator = communicator(authService) { false }

    // a single check is enough for the login action
    communicator.checkServerState()

    assertEquals(listOf<String?>("Bearer OLD-TOKEN", "Bearer NEW-TOKEN"), receivedAuthorization)
    assertNotNull(authService.getPendingUserAction("jba"))
    verify(authService, times(1)).invalidateAuth()

    // no further requests with rejected credentials until the user logs in again
    communicator.checkServerState()
    assertEquals(2, receivedAuthorization.size)
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `failed push does not reset the re-issue attempt`() {
    SettingsSyncSettings.getInstance().syncEnabled = true
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, AccessTokenResult.AccessToken("OLD-TOKEN"))
    accountInfoService.issues(forceTokenReissue = true, AccessTokenResult.AccessToken("NEW-TOKEN"))
    val authService = authService(accountInfoService)
    val communicator = communicator(authService) { false }
    val snapshot = SettingsSnapshot(SettingsSnapshot.MetaInfo(Instant.now(), getLocalApplicationInfo()),
                                    emptySet(), null, emptyMap(), emptySet())

    // the push swallows the 401 of the re-issued token and calls requestSuccessful()
    assertTrue(communicator.push(snapshot, force = false, expectedServerVersionId = null) is SettingsSyncPushResult.Error)
    assertNull(authService.getPendingUserAction("jba"))
    communicator.checkServerState()

    assertEquals(listOf<String?>("Bearer OLD-TOKEN", "Bearer NEW-TOKEN", "Bearer OLD-TOKEN"), receivedAuthorization)
    verify(accountInfoService, times(1)).getGlobalAccessToken(AUDIENCE, true)
    assertNotNull(authService.getPendingUserAction("jba"))
    verify(authService, times(1)).invalidateAuth()
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `failed re-issue is retried on the next request`() {
    val accountInfoService = loggedInAccountInfoService()
    // like the platform cache: a failed re-issue keeps the old token cached
    var cached = "OLD-TOKEN"
    var reissues = 0
    `when`(accountInfoService.getGlobalAccessToken(AUDIENCE, false)).thenAnswer {
      CompletableFuture.completedFuture<AccessTokenResult>(AccessTokenResult.AccessToken(cached))
    }
    `when`(accountInfoService.getGlobalAccessToken(AUDIENCE, true)).thenAnswer {
      if (reissues++ == 0) {
        CompletableFuture.completedFuture<AccessTokenResult>(AccessTokenResult.RequestFailed(null, "Network is unreachable"))
      }
      else {
        cached = "NEW-TOKEN"
        CompletableFuture.completedFuture<AccessTokenResult>(AccessTokenResult.AccessToken(cached))
      }
    }
    val authService = authService(accountInfoService)
    val communicator = communicator(authService) { it == "Bearer NEW-TOKEN" }

    communicator.checkServerState() // 401, the re-issue fails
    assertEquals(listOf<String?>("Bearer OLD-TOKEN"), receivedAuthorization)
    communicator.checkServerState() // the re-issue is tried again

    assertTrue(receivedAuthorization.drop(1).isNotEmpty())
    assertTrue(receivedAuthorization.drop(1).all { it == "Bearer NEW-TOKEN" })
    verify(accountInfoService, times(2)).getGlobalAccessToken(AUDIENCE, true)
    assertNull(authService.getPendingUserAction("jba"))
    verify(authService, never()).invalidateAuth()
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `rejected write is not repeated, the next request re-issues the token`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issuesCached(initial = "OLD-TOKEN", reissued = "NEW-TOKEN")
    val authService = authService(accountInfoService)
    val communicator = communicator(authService) { it == "Bearer NEW-TOKEN" }

    assertThrows(UnauthorizedException::class.java) { communicator.createFile("file", "content") }
    assertEquals(listOf<String?>("Bearer OLD-TOKEN"), receivedAuthorization)
    assertEquals(listOf("content"), writtenContent)

    communicator.checkServerState()

    assertTrue(receivedAuthorization.drop(1).isNotEmpty())
    assertTrue(receivedAuthorization.drop(1).all { it == "Bearer NEW-TOKEN" })
    verify(accountInfoService, times(1)).getGlobalAccessToken(AUDIENCE, true)
    assertNull(authService.getPendingUserAction("jba"))
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `ID token is sent when no access token can be issued`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, JBAccountInfoService.AuthRequired.INSTANCE)
    `when`(accountInfoService.idToken).thenReturn("ID-TOKEN")
    val authService = authService(accountInfoService)

    communicator(authService) { it == "JBA-ID-Token ID-TOKEN" }.checkServerState()

    assertFalse(receivedAuthorization.isEmpty())
    assertTrue(receivedAuthorization.all { it == "JBA-ID-Token ID-TOKEN" })
    assertNull(authService.getPendingUserAction("jba"))
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `login is required when the ID token is rejected twice`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, JBAccountInfoService.AuthRequired.INSTANCE)
    accountInfoService.issues(forceTokenReissue = true, JBAccountInfoService.AuthRequired.INSTANCE)
    `when`(accountInfoService.idToken).thenReturn("ID-TOKEN")
    val authService = authService(accountInfoService)

    communicator(authService) { false }.checkServerState()

    assertEquals(listOf<String?>("JBA-ID-Token ID-TOKEN", "JBA-ID-Token ID-TOKEN"), receivedAuthorization)
    assertNotNull(authService.getPendingUserAction("jba"))
    verify(authService, times(1)).invalidateAuth()
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `login is required when neither an access token nor an ID token is available`() {
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, JBAccountInfoService.AuthRequired.INSTANCE)
    `when`(accountInfoService.idToken).thenReturn(null)
    val authService = authService(accountInfoService)

    communicator(authService) { true }.checkServerState()

    assertNotNull(authService.getPendingUserAction("jba"))
    verify(accountInfoService, never()).getGlobalAccessToken(AUDIENCE, true)
  }

  @Test
  @TestFor(issues = ["IJPL-252261"])
  fun `failed token request keeps settings sync enabled`() {
    SettingsSyncSettings.getInstance().syncEnabled = true
    val accountInfoService = loggedInAccountInfoService()
    accountInfoService.issues(forceTokenReissue = false, AccessTokenResult.RequestFailed(503, "Service unavailable"))
    val authService = authService(accountInfoService)

    communicator(authService) { true }.checkServerState()

    assertTrue(SettingsSyncSettings.getInstance().syncEnabled)
    assertNull(authService.getPendingUserAction("jba"))
    verify(authService, never()).invalidateAuth()
  }

  @Test
  @TestFor(issues = ["IJPL-13365"])
  fun `don't disable setting sync when not logged in`() {
    SettingsSyncSettings.getInstance().syncEnabled = true
    assertTrue(SettingsSyncSettings.getInstance().syncEnabled)

    val accountInfoService = mock<JBAccountInfoService>()
    `when`(accountInfoService.userData).thenReturn(null)
    val authService = authService(accountInfoService)

    communicator(authService) { true }.checkServerState()

    assertTrue(SettingsSyncSettings.getInstance().syncEnabled)
    assertTrue(receivedAuthorization.isEmpty())
    verify(accountInfoService, never()).getGlobalAccessToken(anyString(), anyBoolean())
  }

  private class RecordingConnection : HttpURLConnection(URI("http://localhost:7777/cloudconfig").toURL()) {
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy(): Boolean = false
  }
}
