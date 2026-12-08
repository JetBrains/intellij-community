package com.intellij.grazie.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.grazie.cloud.GrazieLlmEndpoint
import com.intellij.grazie.cloud.GrazieLlmEndpointApi
import com.intellij.grazie.cloud.GrazieLlmEndpointState
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionNotApplicableException
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.platform.eel.EelConnectionError
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.ThrowsChecked
import com.intellij.platform.eel.eelProxy
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.acceptOnTcpPort
import com.intellij.platform.eel.provider.utils.connectToTcpPort
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.rpc.RemoteApiProviderService
import fleet.rpc.client.durable
import fleet.rpc.remoteApiDescriptor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.net.URI

private val LOG = logger<GrazieLlmEndpointRelay>()

/**
 * Relays the Grazie endpoint of this frontend process to the backend process, see [GrazieLlmEndpointApi].
 *
 * A monolith serves Grazie in one process, so only a frontend process starts the relay.
 */
@Service(Service.Level.APP)
internal class GrazieLlmEndpointRelay(cs: CoroutineScope) {
  /** The machine of the backend process, or `null` while no remote project names it. */
  private val host = MutableStateFlow<EelDescriptor?>(null)

  init {
    cs.launch {
      try {
        durable {
          val api = RemoteApiProviderService.resolve(remoteApiDescriptor<GrazieLlmEndpointApi>())
          relayGrazieEndpoint(
            requested = api.endpointRequested(),
            endpoints = flow { emitAll(serviceAsync<GrazieLlmEndpointState>().endpoint) },
            host = host,
            makeReachable = { descriptor, url -> tunnel(descriptor, url) },
            publish = api::publishEndpoint,
          )
        }
      }
      catch (e: Throwable) {
        rethrowControlFlowException(e)
        LOG.warn("The Grazie endpoint relay stopped", e)
      }
    }
  }

  /** A local project, such as the separate Agent Sessions window of Air, names no machine of the backend process. */
  fun projectOpened(project: Project) {
    val descriptor = project.getEelDescriptor()
    if (descriptor != LocalEelDescriptor) host.value = descriptor
  }
}

internal class GrazieLlmEndpointRelayActivity : ProjectActivity {
  init {
    if (!IdeProductMode.isFrontend) throw ExtensionNotApplicableException.create()
  }

  override suspend fun execute(project: Project) {
    serviceAsync<GrazieLlmEndpointRelay>().projectOpened(project)
  }
}

/**
 * While [requested] is `true`, publishes each value of [endpoints] with its URL reachable from [host]. [makeReachable]
 * runs the tunnel of the URL in its scope. When that tunnel ends, the endpoint is `null` again. No endpoint, no host, or
 * a failed tunnel publishes `null`.
 */
@ApiStatus.Internal
@VisibleForTesting
suspend fun relayGrazieEndpoint(
  requested: Flow<Boolean>,
  endpoints: Flow<GrazieLlmEndpoint?>,
  host: Flow<EelDescriptor?>,
  makeReachable: suspend CoroutineScope.(EelDescriptor, String) -> String,
  publish: suspend (GrazieLlmEndpoint?) -> Unit,
) {
  requested.collectLatest { isRequested ->
    if (!isRequested) return@collectLatest
    combine(endpoints, host, ::Pair).collectLatest { (endpoint, machine) ->
      if (endpoint == null || machine == null) return@collectLatest publish(null)
      coroutineScope {
        val url = try {
          makeReachable(machine, endpoint.url)
        }
        catch (e: Throwable) {
          rethrowControlFlowException(e)
          LOG.warn("The Grazie endpoint is not reachable from $machine", e)
          null
        }
        publish(if (url == null) null else GrazieLlmEndpoint(url, endpoint.headers))
      }
      publish(null)
    }
  }
}

/** Binds a socket on [host] that pipes each connection to the port of [url] on this machine, and gives the URL of it. */
@ThrowsChecked(EelConnectionError::class)
private suspend fun CoroutineScope.tunnel(host: EelDescriptor, url: String): String {
  val uri = URI(url)
  val proxy = eelProxy()
    .acceptOnTcpPort(host.toEelApi().tunnels, port = 0u)
    .connectToTcpPort(localEel.tunnels, port = uri.port.toUShort())
    .debugLabel("Grazie endpoint tunnel (local:${uri.port})")
    .eelIt()
  launch {
    try {
      proxy.runForever()
    }
    catch (e: EelUnavailableException) {
      LOG.warn("The Grazie endpoint tunnel to $host ended: Eel lost the machine", e)
    }
  }
  return URI(uri.scheme, uri.userInfo, uri.host, proxy.acceptor.boundAddress.port.toInt(), uri.path, uri.query, uri.fragment).toString()
}
