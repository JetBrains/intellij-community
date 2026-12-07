package com.intellij.grazie.cloud

import com.intellij.platform.rpc.RemoteApiProviderService
import fleet.rpc.RemoteApi
import fleet.rpc.Rpc
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus

/**
 * Relays the Grazie endpoint from the frontend process to the backend process.
 *
 * Grazie runs its analysis in the backend process. A [GrazieLlmEndpointProvider] of the frontend process, such as the
 * LLM access proxy of Air, serves a URL of the frontend machine. The frontend makes that URL reachable from the machine
 * of the backend process and publishes it through this API.
 */
@ApiStatus.Internal
@Rpc
interface GrazieLlmEndpointApi : RemoteApi<Unit> {
  /**
   * `true` after Grazie in the backend process asks for its endpoint. The demand stays until the backend process ends.
   * The backend forgets the published endpoint when a collection starts and when it ends.
   */
  suspend fun endpointRequested(): Flow<Boolean>

  /** Publishes the endpoint, reachable from the machine of the backend process, or `null` while none serves. */
  suspend fun publishEndpoint(endpoint: GrazieLlmEndpoint?)

  companion object {
    suspend fun getInstance(): GrazieLlmEndpointApi = RemoteApiProviderService.resolve(remoteApiDescriptor<GrazieLlmEndpointApi>())
  }
}
