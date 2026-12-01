package com.intellij.tools.ide.starter.dockerized

import org.testcontainers.Testcontainers
import org.testcontainers.containers.PortForwardingContainer

/**
 * Makes [ports] of this machine reachable from every container as `host.testcontainers.internal:<port>`.
 *
 * Testcontainers forwards them through one shared SSH container that it never stops on its own. Close the result when
 * the owning test class is done, so that the container and its transport thread do not outlive the class.
 */
fun exposeHostPortsToContainers(vararg ports: Int): AutoCloseable {
  require(ports.isNotEmpty()) { "At least one host port must be specified" }
  require(ports.all { it in 1..65535 }) { "Host ports must be in the range 1..65535: ${ports.toList()}" }
  Testcontainers.exposeHostPorts(*ports)
  return AutoCloseable {
    // package-private, and the only way to stop the forwarding container: Testcontainers has no public cleanup API
    val reset = PortForwardingContainer::class.java.getDeclaredMethod("reset")
    check(reset.trySetAccessible()) { "Cannot access PortForwardingContainer.reset" }
    reset.invoke(PortForwardingContainer.INSTANCE)
  }
}
