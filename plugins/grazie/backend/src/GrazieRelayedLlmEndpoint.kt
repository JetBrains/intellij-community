package com.intellij.grazie.backend

import com.intellij.grazie.cloud.GrazieLlmEndpoint
import com.intellij.grazie.cloud.GrazieLlmEndpointApi
import com.intellij.grazie.cloud.GrazieLlmEndpointProvider
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.rpc.backend.RemoteApiProvider
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

private val LOG = logger<GrazieRelayedLlmEndpoint>()

/**
 * The Grazie endpoint that the frontend process relays to this process, see [GrazieLlmEndpointApi].
 *
 * The first collection of [endpoint] is the demand of Grazie. The demand stays until the application closes. The tunnel
 * of a frontend lives only while that frontend collects [endpointRequested], so each start and each end of a collection
 * clears the endpoint.
 */
@ApiStatus.Internal
@VisibleForTesting
@Service(Service.Level.APP)
class GrazieRelayedLlmEndpoint {
  private val requested = MutableStateFlow(false)
  private val published = MutableStateFlow<GrazieLlmEndpoint?>(null)

  val endpoint: Flow<GrazieLlmEndpoint?> = published.onStart { requested.value = true }

  fun endpointRequested(): Flow<Boolean> = requested.onStart { publish(null) }.onCompletion { publish(null) }

  fun publish(endpoint: GrazieLlmEndpoint?) {
    if (published.getAndUpdate { endpoint } != endpoint) LOG.info("The frontend relays the Grazie endpoint $endpoint")
  }
}

internal class GrazieRelayedLlmEndpointProvider : GrazieLlmEndpointProvider {
  override val endpoint: Flow<GrazieLlmEndpoint?>
    get() = service<GrazieRelayedLlmEndpoint>().endpoint
}

internal class GrazieLlmEndpointApiProvider : RemoteApiProvider {
  override fun RemoteApiProvider.Sink.remoteApis() {
    remoteApi(remoteApiDescriptor<GrazieLlmEndpointApi>()) { BackendGrazieLlmEndpointApi() }
  }
}

private class BackendGrazieLlmEndpointApi : GrazieLlmEndpointApi {
  override suspend fun endpointRequested(): Flow<Boolean> = serviceAsync<GrazieRelayedLlmEndpoint>().endpointRequested()

  override suspend fun publishEndpoint(endpoint: GrazieLlmEndpoint?) {
    serviceAsync<GrazieRelayedLlmEndpoint>().publish(endpoint)
  }
}
