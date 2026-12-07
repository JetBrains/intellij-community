package com.intellij.grazie.frontend

import com.intellij.grazie.cloud.GrazieLlmEndpoint
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import kotlin.time.Duration.Companion.milliseconds

/** Covers the relay of the Grazie endpoint. The flows stand in for the backend process and for the frontend providers. */
@Timeout(30)
class GrazieLlmEndpointRelayTest {
  private val requested = MutableStateFlow(false)
  private val endpoints = MutableStateFlow<GrazieLlmEndpoint?>(ENDPOINT)
  private val host = MutableStateFlow<EelDescriptor?>(LocalEelDescriptor)
  private val published = Channel<GrazieLlmEndpoint?>(Channel.UNLIMITED)

  @Test
  fun `nothing is published before the demand`(): Unit = withRelay {
    assertThat(withTimeoutOrNull(100.milliseconds) { published.receive(); true }).describedAs("a publication").isNull()

    requested.value = true

    assertThat(published.receive()).isNotNull()
  }

  @Test
  fun `the endpoint carries the reachable URL and the headers`(): Unit =
    withRelay(makeReachable = { _, url -> launch { awaitCancellation() }; url.replace(":52133", ":40000") }) {
      requested.value = true

      val relayed = published.receive()!!
      assertThat(relayed.url).isEqualTo("http://127.0.0.1:40000/jcp.feature.grazie.ai_gateway")
      assertThat(relayed.headers).isEqualTo(ENDPOINT.headers)
    }

  @Test
  fun `no endpoint or no host publishes no endpoint`(): Unit = withRelay {
    requested.value = true
    assertThat(published.receive()).isNotNull()

    endpoints.value = null
    assertThat(published.receive()).isNull()

    endpoints.value = ENDPOINT
    assertThat(published.receive()).isNotNull()

    host.value = null
    assertThat(published.receive()).isNull()
  }

  @Test
  fun `a failed tunnel publishes no endpoint`(): Unit = withRelay(makeReachable = { _, _ -> error("no tunnel") }) {
    requested.value = true

    assertThat(published.receive()).isNull()
  }

  @Test
  fun `an ended tunnel publishes no endpoint`() {
    val pipe = CompletableDeferred<Unit>()
    withRelay(makeReachable = { _, url -> launch { pipe.await() }; url }) {
      requested.value = true
      assertThat(published.receive()).isNotNull()

      pipe.complete(Unit)

      assertThat(published.receive()).isNull()
    }
  }

  private fun withRelay(
    makeReachable: suspend CoroutineScope.(EelDescriptor, String) -> String = { _, url -> launch { awaitCancellation() }; url },
    block: suspend () -> Unit,
  ): Unit = runBlocking {
    val relay = launch { relayGrazieEndpoint(requested, endpoints, host, makeReachable) { published.send(it) } }
    try {
      block()
    }
    finally {
      relay.cancelAndJoin()
    }
  }

  private companion object {
    private val ENDPOINT = GrazieLlmEndpoint("http://127.0.0.1:52133/jcp.feature.grazie.ai_gateway", mapOf("x-air-proxy-key" to "k"))
  }
}
