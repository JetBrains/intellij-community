package com.intellij.tools.ide.starter.dockerized

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.useDockerContainer
import java.net.InetAddress
import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.stream.Stream

/**
 * Makes the docker network aliases `backendAlias` / `frontendAlias` resolvable from the host test JVM.
 *
 * Motivation:
 * Dockerized remote-dev tests run two IDE containers (backend = `serverMode`, frontend = `thinClient` or `ijLight`)
 * on a shared docker network and drive them over JMX. JMX-over-RMI is a two-hop protocol:
 *
 *   1. Client connects to the RMI registry at `<host>:<registryPort>` (taken from the JMX URL).
 *   2. Registry returns a stub that contains *another* `host:port` — taken from the server JVM's
 *      `-Djava.rmi.server.hostname` flag at export time. Client opens a second TCP connection
 *      there to actually invoke JMX methods.
 *
 * To make step 2 succeed from the frontend container, [DockerIDEProcess] configures the backend
 * with `-Djava.rmi.server.hostname=backendAlias` (its docker network alias) instead of `0.0.0.0`. That
 * string is baked into the stub for every client — including the host test JVM, which also talks
 * to the backend directly (see `IDEBackendHandler` / `LocalDriverRunner`). The host cannot resolve
 * `backendAlias` via system DNS, so without help, step 2 fails there with `UnknownHostException`.
 *
 * This provider plugs into the JDK 18+ resolver SPI ([InetAddressResolverProvider], JEP 418) and
 * intercepts only `backendAlias` and `frontendAlias`, pointing both at the loopback address. Everything else
 * is delegated back to the builtin resolver via `Configuration.builtinResolver()`, so regular DNS
 * for the test JVM (artifact mirrors, telemetry, arbitrary hosts) continues to work. This is the
 * reason we use the resolver SPI instead of `-Djdk.net.hosts.file`, which would replace the system
 * resolver entirely and fail every unlisted name.
 *
 * The loopback indirection only reaches the right container because docker port bindings are pinned
 * 1:1 in [IdeContainer] (`container.portBindings = portsToPopulate.map { "$it:$it" }`), so the RMI
 * port advertised in the stub is the same on the host as inside the container. Follow the chain:
 *
 *     test JVM → connect backendAlias:<rmiPort>
 *             → resolver (this class) → 127.0.0.1
 *             → docker port forwarding (1:1) → backend container, 0.0.0.0:<rmiPort> listener
 *
 * Loaded via `ServiceLoader` from `META-INF/services/java.net.spi.InetAddressResolverProvider`, but
 * gated on [ConfigurationStorage.useDockerContainer] — in a JVM that merely has this jar on its
 * classpath (e.g. build-scripts resolving Maven dependencies) the resolver is a pass-through to
 * the builtin JDK resolver.
 */
class DockerAliasResolverProvider : InetAddressResolverProvider() {
  companion object {
    internal const val backendAlias = "backendAlias"
    internal const val frontendAlias = "frontendAlias"
  }
  override fun name(): String = "ide-starter-docker-aliases"

  override fun get(configuration: Configuration): InetAddressResolver {
    val builtin = configuration.builtinResolver()
    val loopback = InetAddress.getLoopbackAddress()
    val aliases = mapOf(
      backendAlias to loopback,
      frontendAlias to loopback,
    )
    return object : InetAddressResolver {
      override fun lookupByName(host: String, lookupPolicy: InetAddressResolver.LookupPolicy): Stream<InetAddress> {
        if (ConfigurationStorage.useDockerContainer()) {
          return aliases[host]?.let { Stream.of(it) } ?: builtin.lookupByName(host, lookupPolicy)
        }
        return builtin.lookupByName(host, lookupPolicy)
      }

      override fun lookupByAddress(addr: ByteArray): String =
        builtin.lookupByAddress(addr)
    }
  }
}
