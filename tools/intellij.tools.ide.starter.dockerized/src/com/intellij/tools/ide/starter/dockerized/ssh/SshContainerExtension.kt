package com.intellij.tools.ide.starter.dockerized.ssh

import com.intellij.tools.ide.starter.dockerized.ssh.utils.ContainerLifecycle
import com.intellij.tools.ide.starter.dockerized.ssh.utils.SshContainerConfig
import com.intellij.tools.ide.starter.dockerized.ssh.utils.SshContainerConnections
import com.intellij.tools.ide.starter.dockerized.ssh.utils.SshDockerContainer
import com.intellij.tools.ide.starter.dockerized.ssh.utils.SshDockerImage
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import java.nio.file.Path

/**
 * JUnit 5 extension that runs an [com.intellij.tools.ide.starter.dockerized.ssh.utils.SshDockerContainer] built from [image] and hands out its connections.
 *
 * **PER_TEST** (default): container starts/stops around every test — full isolation.
 * **PER_CLASS**: container starts once in `@BeforeAll`, cleans up in `@AfterEach`,
 *   stops in `@AfterAll`. Requires `@TestInstance(Lifecycle.PER_CLASS)` so that
 *   `@BeforeAll` can receive parameters and `@RegisterExtension` field is non-static.
 *
 * Usage:
 * ```kotlin
 * // PER_TEST — default, no annotation needed
 * @RegisterExtension
 * val ssh = SshContainerExtension(SshDockerImage.Alpine) {
 *   user(name = "ci", auth = SshAuth.Password("secret"))
 *   user(name = "admin", auth = SshAuth.Password("admin-secret"))
 * }
 *
 * @Test
 * fun test(connections: SshContainerConnections) {
 *   val ciConnection = connections["ci"]
 *   val adminConnection = connections["admin"]
 *   // ...
 * }
 *
 * // PER_CLASS — container shared across tests, processes killed between them
 * @TestInstance(Lifecycle.PER_CLASS)
 * class MyTest {
 *   @RegisterExtension
 *   val ssh = SshContainerExtension {
 *       lifecycle = ContainerLifecycle.PER_CLASS
 *       cleanup = CleanupConfig(killUserProcesses = true, cleanHomeDirectory = true)
 *   }
 *
 *   @BeforeAll
 *   fun setup(connections: SshContainerConnections) { ... }
 *
 *   @Test
 *   fun test(connections: SshContainerConnections) { ... }
 * }
 * ```
 */
class SshContainerExtension(
  private val image: SshDockerImage = SshDockerImage.Ubuntu,
  configBlock: SshContainerConfig.Builder.() -> Unit,
) :
  BeforeAllCallback, AfterAllCallback, BeforeEachCallback, AfterEachCallback, ParameterResolver {

  private val config: SshContainerConfig = SshContainerConfig.build(configBlock)
  private var container: SshDockerContainer? = null

  // BeforeAll — only used for PER_CLASS
  override fun beforeAll(context: ExtensionContext) {
    if (config.lifecycle == ContainerLifecycle.PER_CLASS) {
      container = createAndStartContainer()
    }
  }

  // AfterAll — only used for PER_CLASS
  override fun afterAll(context: ExtensionContext) {
    if (config.lifecycle == ContainerLifecycle.PER_CLASS) {
      container?.stop()
      container = null
    }
  }

  // BeforeEach — only used for PER_TEST
  override fun beforeEach(context: ExtensionContext) {
    if (config.lifecycle == ContainerLifecycle.PER_TEST) {
      container = createAndStartContainer()
    }
  }

  // AfterEach — stop for PER_TEST, cleanup for PER_CLASS
  override fun afterEach(context: ExtensionContext) {
    when (config.lifecycle) {
      ContainerLifecycle.PER_TEST -> {
        container?.stop()
        container = null
      }
      ContainerLifecycle.PER_CLASS -> container?.cleanup()
    }
  }

  override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean =
    parameterContext.parameter.type == SshContainerConnections::class.java

  override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any =
    requireContainer().connections

  /** Copies [source] into the home of [userName] in the running container; see [SshDockerContainer.copyFileToUserHome]. */
  fun copyFileToUserHome(userName: String, source: Path, relativeTarget: Path) {
    requireContainer().copyFileToUserHome(userName, source, relativeTarget)
  }

  /** Copies the file [containerPath] of the running container to [target]; see [SshDockerContainer.copyFileFromContainer]. */
  fun copyFileFromContainer(containerPath: String, target: Path) {
    requireContainer().copyFileFromContainer(containerPath, target)
  }

  /** Runs [command] as root in the running container and returns its output; see [SshDockerContainer.executeAsRoot]. */
  fun executeAsRoot(vararg command: String): String = requireContainer().executeAsRoot(*command)

  private fun createAndStartContainer(): SshDockerContainer {
    val container = SshDockerContainer(config, image)
    try {
      container.start()
      return container
    }
    catch (startupError: Throwable) {
      try {
        container.stop()
      }
      catch (stopError: Throwable) {
        startupError.addSuppressed(stopError)
      }
      throw startupError
    }
  }

  private fun requireContainer(): SshDockerContainer = container ?: error("Container not started")
}
