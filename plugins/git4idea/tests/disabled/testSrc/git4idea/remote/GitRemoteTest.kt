// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package git4idea.remote

import com.intellij.idea.IJIgnore
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.text.StringUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.vcs.test.assertErrorNotification
import com.intellij.util.UriUtil
import com.intellij.util.io.URLUtil
import git4idea.checkout.GitCheckoutProvider
import git4idea.commands.GitHttpAuthService
import git4idea.commands.GitHttpAuthenticator
import git4idea.commands.GitShallowCloneOptions
import git4idea.config.GitVersion
import git4idea.test.GitHttpAuthTestService
import git4idea.test.GitPlatformTestContext
import git4idea.test.gitPlatformContextFixture
import git4idea.test.registerRepo
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.Nls
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@TestApplication
@Disabled("no server")
@IJIgnore(issue = "no server")
class GitRemoteTest {
  private val fixture = gitPlatformContextFixture(hasRemoteGitOperation = true)
  private val context: GitPlatformTestContext get() = fixture.get()

  private val asyncTasks = mutableListOf<AsyncTask>()
  private lateinit var testName: String

  private lateinit var authenticator: TestAuthenticator
  private lateinit var authTestService: GitHttpAuthTestService

  private lateinit var host: String
  private lateinit var token: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = testInfo.testMethod.get().name

    host = System.getenv("idea_test_github_host") ?: System.getenv("idea.test.github.host")
    token = System.getenv("idea_test_github_token1") ?: System.getenv("idea.test.github.token1")

    authenticator = TestAuthenticator()
    authTestService = service<GitHttpAuthService>() as GitHttpAuthTestService
    authTestService.register(authenticator)
  }

  private fun makeUrl(): String {
    return "${host}/testmaster/$PROJECT_NAME.git"
  }

  private fun makeUrlWithUsername(): String {
    return UriUtil.splitScheme(host).let {
      val scheme = it.first
      if (scheme.isNotEmpty()) it.first + URLUtil.SCHEME_SEPARATOR + USERNAME + "@" + it.second + "/testmaster/" + PROJECT_NAME + ".git"
      else USERNAME + "@" + it.second + "/testmaster/" + PROJECT_NAME + ".git"
    }
  }

  @AfterEach
  fun tearDown() {
    try {
      waitForPendingTasks()
    }
    finally {
      if (::authTestService.isInitialized) {
        authTestService.cleanup()
      }
    }
  }

  @Test
  fun `test clone from http with username`() {
    val cloneWaiter = cloneOnPooledThread(makeUrlWithUsername())

    assertPasswordAsked()
    authenticator.supplyPassword(token)

    assertCloneSuccessful(cloneWaiter)
  }

  @Test
  fun `test clone from http without username`() {
    val cloneWaiter = cloneOnPooledThread(makeUrl())

    assertUsernameAsked()
    authenticator.supplyUsername(USERNAME)
    assertPasswordAsked()
    authenticator.supplyPassword(token)

    assertCloneSuccessful(cloneWaiter)
  }

  @Test
  fun `test shallow clone`() {
    val cloneWaiter = cloneOnPooledThread(makeUrlWithUsername(), GitShallowCloneOptions(depth = 1))

    assertPasswordAsked()
    authenticator.supplyPassword(token)

    assertCloneSuccessful(cloneWaiter)

    val repo = registerRepo(context.project, context.testNioRoot)
    assertTrue(repo.info.isShallow)
  }

  @Test
  fun `test clone fails if incorrect password`() {
    val url = makeUrlWithUsername()

    val cloneWaiter = cloneOnPooledThread(url)

    assertPasswordAsked()
    authenticator.supplyPassword("incorrect")

    assertTrue(cloneWaiter.await(30, TimeUnit.SECONDS), "Clone didn't complete during the reasonable period of time")
    assertThat(context.testNioRoot.resolve(PROJECT_NAME)).describedAs("Repository directory shouldn't be created").doesNotExist()

    val gitVersion = context.vcs.version
    val expectedAuthFailureMessage = when {
      gitVersion.isLaterOrEqual(GitVersion(2, 22, 0, 0)) -> {
        StringUtil.escapeXmlEntities("Authentication failed for '${makeUrl()}/'")
      }
      gitVersion.isLaterOrEqual(GitVersion(1, 8, 3, 0)) -> {
        StringUtil.escapeXmlEntities("Authentication failed for '$url/'")
      }
      else -> {
        "Authentication failed"
      }
    }
    context.assertErrorNotification("Clone failed", expectedAuthFailureMessage)
  }

  private fun cloneOnPooledThread(url: String, shallowCloneOptions: GitShallowCloneOptions? = null): CountDownLatch {
    val cloneWaiter = CountDownLatch(1)
    executeOnPooledThread {
      val projectName = url.substring(url.lastIndexOf('/') + 1).replace(".git", "")
      GitCheckoutProvider.doClone(context.project, context.git, projectName, context.testNioRoot.toString(), url, shallowCloneOptions)
      cloneWaiter.countDown()
    }
    return cloneWaiter
  }

  private fun executeOnPooledThread(runnable: () -> Unit) {
    val indicator = EmptyProgressIndicator()
    val future = ApplicationManager.getApplication().executeOnPooledThread {
      ProgressManager.getInstance().executeProcessUnderProgress({ runnable() }, indicator)
    }
    asyncTasks.add(AsyncTask(testName, indicator, future))
  }

  private fun waitForPendingTasks() {
    for ((name, indicator, future) in asyncTasks) {
      if (!future.isDone) {
        logger<GitRemoteTest>().error("Task $name didn't finish within the test")
        indicator.cancel()
        future.get(10, TimeUnit.SECONDS)
      }
    }
  }

  private data class AsyncTask(val name: String, val indicator: EmptyProgressIndicator, val future: Future<*>)

  private fun assertCloneSuccessful(cloneCompleted: CountDownLatch) {
    assertTrue(cloneCompleted.await(30, TimeUnit.SECONDS), "Clone didn't complete during the reasonable period of time")
    assertThat(context.testNioRoot.resolve(PROJECT_NAME)).describedAs("Repository directory was not found").exists()
  }

  private fun assertPasswordAsked() {
    authenticator.waitUntilPasswordIsAsked()
    assertTrue(authenticator.wasPasswordAsked(), "Password was not requested")
  }

  private fun assertUsernameAsked() {
    authenticator.waitUntilUsernameIsAsked()
    assertTrue(authenticator.wasUsernameAsked(), "Username was not requested")
  }

  private class TestAuthenticator : GitHttpAuthenticator {
    private val TIMEOUT = 10

    private val passwordAskedWaiter = CountDownLatch(1)
    private val usernameAskedWaiter = CountDownLatch(1)
    private val passwordSuppliedWaiter = CountDownLatch(1)
    private val usernameSuppliedWaiter = CountDownLatch(1)

    @Volatile
    private var passwordAsked: Boolean = false
    @Volatile
    private var usernameAsked: Boolean = false

    @Volatile
    private lateinit var password: String
    @Volatile
    private lateinit var username: String

    override fun askPassword(url: String): String {
      passwordAsked = true
      passwordAskedWaiter.countDown()
      assertTrue(passwordSuppliedWaiter.await(TIMEOUT.toLong(), TimeUnit.SECONDS),
                 "Password was not supplied during the reasonable period of time")
      return password
    }

    override fun askUsername(url: String): String {
      usernameAsked = true
      usernameAskedWaiter.countDown()
      assertTrue(usernameSuppliedWaiter.await(TIMEOUT.toLong(), TimeUnit.SECONDS),
                 "Password was not supplied during the reasonable period of time")
      return username
    }


    internal fun supplyPassword(password: String) {
      this.password = password
      passwordSuppliedWaiter.countDown()
    }

    internal fun supplyUsername(username: String) {
      this.username = username
      usernameSuppliedWaiter.countDown()
    }

    internal fun waitUntilPasswordIsAsked() {
      assertTrue(passwordAskedWaiter.await(TIMEOUT.toLong(), TimeUnit.SECONDS),
                 "Password was not asked during the reasonable period of time")
    }

    internal fun waitUntilUsernameIsAsked() {
      assertTrue(usernameAskedWaiter.await(TIMEOUT.toLong(), TimeUnit.SECONDS),
                 "Username was not asked during the reasonable period of time")
    }

    override fun saveAuthData() {}

    override fun forgetPassword() {}

    override fun wasCancelled(): Boolean {
      return false
    }

    override fun wasRequested(): Boolean {
      return wasPasswordAsked() || wasUsernameAsked()
    }

    override fun getPresentableErrorMessage(errorOutput: List<String>): @Nls String? {
      return null
    }

    internal fun wasPasswordAsked(): Boolean {
      return passwordAsked
    }

    internal fun wasUsernameAsked(): Boolean {
      return usernameAsked
    }
  }

  companion object {
    private const val PROJECT_NAME = "GitRemoteTest"
    private const val USERNAME = "x-oauth-basic"
  }
}