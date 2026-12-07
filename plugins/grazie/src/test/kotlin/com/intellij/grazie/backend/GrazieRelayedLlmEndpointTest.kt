package com.intellij.grazie.backend

import com.intellij.grazie.cloud.GrazieLlmEndpoint
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Covers the backend side of the relayed Grazie endpoint. The test stands in for the frontend process and for Grazie. */
@Timeout(30)
class GrazieRelayedLlmEndpointTest {
  private val relayed = GrazieRelayedLlmEndpoint()

  @Test
  fun `the first collection of the endpoint is the demand`(): Unit = runBlocking {
    assertThat(relayed.endpointRequested().first()).isFalse()

    relayed.endpoint.first()

    assertThat(relayed.endpointRequested().first()).isTrue()
  }

  @Test
  fun `a publication reaches the endpoint and null clears it`(): Unit = runBlocking {
    relayed.publish(ENDPOINT)
    assertThat(relayed.endpoint.first()).isEqualTo(ENDPOINT)

    relayed.publish(null)
    assertThat(relayed.endpoint.first()).isNull()
  }

  @Test
  fun `a frontend collection forgets the endpoint when it starts and when it ends`(): Unit = runBlocking {
    relayed.publish(ENDPOINT)

    val collection = launch(start = CoroutineStart.UNDISPATCHED) { relayed.endpointRequested().collect {} }
    assertThat(relayed.endpoint.first()).isNull()

    relayed.publish(ENDPOINT)
    collection.cancelAndJoin()
    assertThat(relayed.endpoint.first()).isNull()
  }

  private companion object {
    private val ENDPOINT = GrazieLlmEndpoint("http://127.0.0.1:40000/jcp.feature.grazie.ai_gateway", mapOf("x-air-proxy-key" to "k"))
  }
}
