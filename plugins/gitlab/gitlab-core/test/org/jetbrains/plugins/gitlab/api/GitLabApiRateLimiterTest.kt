// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.api

import com.intellij.collaboration.api.httpclient.HttpClientUtil
import com.intellij.collaboration.api.sendAndAwait
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.mockk.mockk
import org.jetbrains.plugins.gitlab.GitLabServersManager
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val TOKEN = "test-token"
private const val OTHER_TOKEN = "other-token"
private const val USER_PATH = "/api/v4/user"
private const val NOTES_PATH = "/api/v4/projects/1/merge_requests/1/notes"

private const val RATE_LIMIT_NAME_HEADER = "RateLimit-Name"
private const val RATE_LIMIT_REMAINING_HEADER = "RateLimit-Remaining"
private const val RATE_LIMIT_RESET_HEADER = "RateLimit-Reset"
private const val RETRY_AFTER_HEADER = "Retry-After"

/**
 * Checks the rate limits of the GitLab API clients against a local HTTP server.
 *
 * Each case starts its own server on a new port, so the limits of the cases don't mix in the shared limiter.
 */
@TestApplication
internal class GitLabApiRateLimiterTest {
  private lateinit var server: HttpServer
  private lateinit var serverPath: GitLabServerPath
  private lateinit var api: GitLabApi

  private val received = AtomicInteger()

  @Volatile
  private var answer: (HttpExchange) -> Unit = { respondOk(it) }

  @BeforeEach
  fun startServer() {
    server = startServer { answer(it) }
    serverPath = GitLabServerPath("http://127.0.0.1:${server.address.port}")
    api = createApi(serverPath, TOKEN)
  }

  @AfterEach
  fun stopServer() {
    server.stop(0)
  }

  @Test
  fun `a 429 of a general throttle fails the next requests without a call to the server`(): Unit = timeoutRunBlocking {
    answer = { respondThrottled(it, name = "throttle_authenticated_api", retryAfterSeconds = 120) }

    val error = assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
    assertRetryAt(Clock.System.now() + 120.seconds, error)
    val blocked = assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }

    assertEquals(1, received.get())
    assertRetryAt(Clock.System.now() + 120.seconds, blocked)
  }

  @Test
  fun `other throttles and limits do not block API requests`(): Unit = timeoutRunBlocking {
    val names = listOf(
      null,
      "",
      "throttle_authenticated_web",
      "throttle_unauthenticated_web",
      "throttle_authenticated_files_api",
      "throttle_authenticated_packages_api",
      "throttle_authenticated_deprecated_api",
      "throttle_authenticated_protected_paths_api",
      "throttle_authenticated_get_protected_paths_api",
      "throttle_authenticated_api_custom",
      "burst_traffic_per_user_free_plan",
      "notes_create",
    )
    for (name in names) {
      for (status in listOf(200, HttpClientUtil.HTTP_TOO_MANY_REQUESTS)) {
        val before = received.get()
        val resetAt = inSeconds(120)
        answer = {
          if (name != null) it.responseHeaders.add(RATE_LIMIT_NAME_HEADER, name)
          it.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "0")
          it.responseHeaders.add(RATE_LIMIT_RESET_HEADER, resetAt.epochSeconds.toString())
          if (status == HttpClientUtil.HTTP_TOO_MANY_REQUESTS) respondTooManyRequests(it, name = null, retryAfterSeconds = 120)
          else respondOk(it)
        }

        if (status == HttpClientUtil.HTTP_TOO_MANY_REQUESTS) {
          val error = assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
          assertRetryAt(resetAt, error)
        }
        else {
          send(api, NOTES_PATH)
        }
        answer = { respondOk(it) }
        send(api, USER_PATH)

        assertEquals(before + 2, received.get(), "Throttle $name with status $status")
      }
    }
  }

  @Test
  fun `a general API block leaves web and specialized endpoints available`(): Unit = timeoutRunBlocking {
    val paths = listOf(
      "/uploads/avatar.png",
      "/api/v4/projects/1/repository/files/README.md/raw",
      "/api/v4/projects/group%2Frepo/repository/files/src%2Fmain.kt/raw",
      "/api/v4/projects/1/packages/maven/artifact",
      "/api/v4/groups/1",
    )
    answer = { respondThrottled(it, name = "throttle_authenticated_api", retryAfterSeconds = 120) }
    assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }
    answer = { respondOk(it) }

    for (path in paths) {
      send(api, path)
    }
    assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
    assertThrows<GitLabRateLimitExceededException> { send(api, "/api/v4/jobs/1/artifacts") }

    assertEquals(1 + paths.size, received.get())
  }

  @Test
  fun `a throttle blocks the next requests of its budget only`(): Unit = timeoutRunBlocking {
    val cases = listOf(
      Triple("throttle_authenticated_web", "/uploads/avatar.png", "/group/project/-/raw/main/README.md"),
      Triple("throttle_authenticated_files_api", "/api/v4/projects/1/repository/files/README.md/raw", "/api/v4/projects/2/repository/files/a.kt"),
      Triple("throttle_authenticated_packages_api", "/api/v4/projects/1/packages/maven/artifact", "/api/v4/groups/1/-/packages/npm/x"),
      Triple("throttle_authenticated_deprecated_api", "/api/v4/groups/1", "/api/v4/groups/2?with_projects=true"),
    )
    for ((name, path, pathOfSameBudget) in cases) {
      for (status in listOf(200, HttpClientUtil.HTTP_TOO_MANY_REQUESTS)) {
        val before = received.get()
        val api = createApi(serverPath, "$TOKEN-$name-$status")
        answer = {
          it.responseHeaders.add(RATE_LIMIT_NAME_HEADER, name)
          it.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "0")
          it.responseHeaders.add(RATE_LIMIT_RESET_HEADER, inSeconds(120).epochSeconds.toString())
          if (status == HttpClientUtil.HTTP_TOO_MANY_REQUESTS) respondTooManyRequests(it, name = null, retryAfterSeconds = 120)
          else respondOk(it)
        }

        if (status == HttpClientUtil.HTTP_TOO_MANY_REQUESTS) assertThrows<GitLabRateLimitExceededException> { send(api, path) }
        else send(api, path)
        answer = { respondOk(it) }
        assertThrows<GitLabRateLimitExceededException> { send(api, pathOfSameBudget) }
        send(api, USER_PATH)

        assertEquals(before + 2, received.get(), "Throttle $name with status $status")
      }
    }
  }

  @Test
  fun `a files request that the general API throttle counts blocks the API requests`(): Unit = timeoutRunBlocking {
    answer = { respondThrottled(it, name = "throttle_authenticated_api", retryAfterSeconds = 120) }
    assertThrows<GitLabRateLimitExceededException> { send(api, "/api/v4/projects/1/repository/files/README.md/raw") }
    answer = { respondOk(it) }

    assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }
    send(api, "/api/v4/projects/2/repository/files/a.kt")

    assertEquals(2, received.get())
  }

  @Test
  fun `groups requests without the projects and OAuth requests count against the general API throttle`(): Unit = timeoutRunBlocking {
    answer = { respondThrottled(it, name = "throttle_authenticated_api", retryAfterSeconds = 120) }
    assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }
    answer = { respondOk(it) }

    for (path in listOf("/api/v4/groups/1?with_projects=0", "/api/v4/groups/1?with_projects=false", "/oauth/userinfo")) {
      assertThrows<GitLabRateLimitExceededException> { send(api, path) }
    }
    for (path in listOf("/api/v4/groups/1?with_projects=", "/api/v4/groups/1?with_projects=Yes")) {
      send(api, path)
    }

    assertEquals(3, received.get())
  }

  @Test
  fun `an exhausted API budget covers REST and GraphQL under the server path`(): Unit = timeoutRunBlocking {
    for (prefix in listOf("", "/gitlab")) {
      val before = received.get()
      val api = createApi(GitLabServerPath(serverPath.uri + prefix), TOKEN + prefix)
      answer = {
        it.responseHeaders.add(RATE_LIMIT_NAME_HEADER, "throttle_authenticated_api")
        it.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "0")
        it.responseHeaders.add(RATE_LIMIT_RESET_HEADER, inSeconds(120).epochSeconds.toString())
        respondOk(it)
      }
      send(api, USER_PATH)
      answer = { respondOk(it) }

      assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
      assertThrows<GitLabRateLimitExceededException> { api.sendAndAwait(api.request(api.server.gqlApiUri).GET().build()) }
      send(api, "/uploads/avatar.png")

      assertEquals(before + 2, received.get(), "Server path $prefix")
    }
  }

  @Test
  fun `a 429 of the limit of an endpoint fails only its own request`(): Unit = timeoutRunBlocking {
    answer = {
      if (it.requestURI.path == NOTES_PATH) {
        // the headers report the general throttle, which still has remaining requests
        it.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "33")
        respondTooManyRequests(it, name = "notes_create", retryAfterSeconds = 60)
      }
      else respondOk(it)
    }

    val error = assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
    send(api, USER_PATH)

    assertEquals(2, received.get())
    assertRetryAt(Clock.System.now() + 60.seconds, error)
  }

  @Test
  fun `a 429 without a name fails only its own request`(): Unit = timeoutRunBlocking {
    answer = { if (it.requestURI.path == NOTES_PATH) respondTooManyRequests(it, name = null, retryAfterSeconds = null) else respondOk(it) }

    val error = assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
    send(api, USER_PATH)

    assertEquals(2, received.get())
    assertNull(error.retryAt)
  }

  @Test
  fun `a 429 of a throttle without the reset fails only its own request`(): Unit = timeoutRunBlocking {
    answer = {
      if (it.requestURI.path == NOTES_PATH) respondTooManyRequests(it, name = "throttle_authenticated_api", retryAfterSeconds = 60)
      else respondOk(it)
    }

    val error = assertThrows<GitLabRateLimitExceededException> { send(api, NOTES_PATH) }
    send(api, USER_PATH)

    assertEquals(2, received.get())
    assertRetryAt(Clock.System.now() + 60.seconds, error)
  }

  @Test
  fun `a response without remaining requests fails the next requests until the reset`(): Unit = timeoutRunBlocking {
    val resetAt = inSeconds(3600)
    answer = {
      it.responseHeaders.add(RATE_LIMIT_NAME_HEADER, "throttle_authenticated_api")
      it.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "0")
      it.responseHeaders.add(RATE_LIMIT_RESET_HEADER, resetAt.epochSeconds.toString())
      respondOk(it)
    }
    send(api, USER_PATH)

    val error = assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }

    assertEquals(1, received.get())
    assertEquals(resetAt, error.retryAt)
  }

  @Test
  fun `a block of a token doesn't block the requests with another token`(): Unit = timeoutRunBlocking {
    answer = { if (received.get() == 1) respondThrottled(it, name = "throttle_authenticated_api", retryAfterSeconds = 30) else respondOk(it) }
    assertThrows<GitLabRateLimitExceededException> { send(api, USER_PATH) }

    send(createApi(serverPath, OTHER_TOKEN), USER_PATH)

    assertEquals(2, received.get())
  }

  private fun startServer(handle: (HttpExchange) -> Unit): HttpServer =
    HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
      createContext("/") { exchange ->
        exchange.use {
          received.incrementAndGet()
          handle(it)
        }
      }
      start()
    }

  private fun createApi(serverPath: GitLabServerPath, token: String): GitLabApi =
    GitLabApiImpl(mockk<GitLabServersManager>(), serverPath) { token }

  private suspend fun send(api: GitLabApi, path: String) {
    api.sendAndAwait(api.request(api.server.toURI().resolve(path.removePrefix("/"))).GET().build())
  }

  private fun assertRetryAt(expected: Instant, error: GitLabRateLimitExceededException) {
    val retryAt = error.retryAt ?: throw AssertionError("The error has no retry time")
    val difference = (retryAt - expected).absoluteValue
    assertTrue(difference <= 5.seconds) { "Unexpected retry time $retryAt, expected about $expected" }
  }

  // the headers hold whole seconds
  private fun inSeconds(seconds: Long): Instant = Instant.fromEpochSeconds(Clock.System.now().epochSeconds + seconds)

  /**
   * Responds as GitLab does when a Rack::Attack throttle rejects a request.
   * See https://gitlab.com/gitlab-org/gitlab/-/blob/v18.6.0-ee/lib/gitlab/rack_attack/request_throttle_data.rb.
   */
  private fun respondThrottled(exchange: HttpExchange, name: String, retryAfterSeconds: Long) {
    exchange.responseHeaders.add(RATE_LIMIT_NAME_HEADER, name)
    exchange.responseHeaders.add(RATE_LIMIT_REMAINING_HEADER, "0")
    exchange.responseHeaders.add(RATE_LIMIT_RESET_HEADER, inSeconds(retryAfterSeconds).epochSeconds.toString())
    respondTooManyRequests(exchange, name = null, retryAfterSeconds = retryAfterSeconds.toInt())
  }

  private fun respondTooManyRequests(exchange: HttpExchange, name: String?, retryAfterSeconds: Int?) {
    if (name != null) exchange.responseHeaders.add(RATE_LIMIT_NAME_HEADER, name)
    if (retryAfterSeconds != null) exchange.responseHeaders.add(RETRY_AFTER_HEADER, retryAfterSeconds.toString())
    val bytes = "Retry later".toByteArray()
    exchange.responseHeaders.add(HttpClientUtil.CONTENT_TYPE_HEADER, "text/plain")
    exchange.sendResponseHeaders(HttpClientUtil.HTTP_TOO_MANY_REQUESTS, bytes.size.toLong())
    exchange.responseBody.write(bytes)
  }

  private fun respondOk(exchange: HttpExchange) {
    val bytes = "{}".toByteArray()
    exchange.responseHeaders.add(HttpClientUtil.CONTENT_TYPE_HEADER, HttpClientUtil.MIME_TYPE_JSON)
    exchange.sendResponseHeaders(200, bytes.size.toLong())
    exchange.responseBody.write(bytes)
  }
}
