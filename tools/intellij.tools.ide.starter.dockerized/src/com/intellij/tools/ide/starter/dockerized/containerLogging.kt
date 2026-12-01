package com.intellij.tools.ide.starter.dockerized

import com.intellij.tools.ide.util.common.logOutput
import org.testcontainers.containers.GenericContainer

/**
 * Routes everything the container writes to stdout and stderr into the starter log, tagged with [prefix].
 *
 * Worth wiring everywhere: without it the output lives only in `docker logs`, which a stopped container takes with it.
 */
fun <T : GenericContainer<*>> T.logToStarter(prefix: String): T = apply {
  withLogConsumer { logOutput("[$prefix] ${it.utf8String.trimEnd()}") }
}

/** Containers are identified by the short form everywhere, the way `docker ps` prints it. */
val GenericContainer<*>.shortId: String get() = (containerId ?: "<not started>").take(12)
