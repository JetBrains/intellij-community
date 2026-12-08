// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.docker.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.DockerDefaultEndpoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/** The `c~` selector of a saved engine connection in the Docker path format. The legacy cases stay in [DockerEelPathFormatTest]. */
class DockerEelConnectionSelectorTest {
  private val containerId = DockerEelPathFormat.ContainerIdentifier.Id("abc123def456")
  private val devcontainerId = DockerEelPathFormat.ContainerIdentifier.DevcontainerId("abc123def456")
  private val connectionKey = EngineConnectionKey("3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c")

  private fun formats(isWindows: Boolean): List<Pair<DockerEelPathFormat, DockerEelPathFormat.ContainerIdentifier>> =
    listOf(DockerEelPathFormat.Standard(isWindows) to containerId, DockerEelPathFormat.Devcontainer(isWindows) to devcontainerId)

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `each selector kind survives the round trip`(isWindows: Boolean) {
    val selectors = listOf(
      DockerEndpointSelector.Default,
      DockerEndpointSelector.Endpoint("tcp://192.168.1.10:2375"),
      DockerEndpointSelector.Endpoint("ssh://user@host:22/var/run/docker.sock"),
      DockerEndpointSelector.Endpoint("wsl://Ubuntu-22.04"),
      DockerEndpointSelector.Endpoint("sshcfg://my-docker-host"),
      DockerEndpointSelector.Connection(connectionKey),
      DockerEndpointSelector.Connection(EngineConnectionKey("My Engine/~:@")),
    )
    for ((format, identifier) in formats(isWindows)) {
      for (selector in selectors) {
        val built = format.buildRootPath(identifier, selector) + "/home/user"
        val parsed = format.parse(built.toString())

        assertNotNull(parsed, "$built")
        assertEquals(built, parsed)
        assertEquals(selector, parsed!!.selector)
        assertEquals("/home/user", parsed.innerPath)
      }
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a connection path has the connection selector and no endpoint`(isWindows: Boolean) {
    val format = DockerEelPathFormat.Standard(isWindows)
    val path = format.buildRootPath(containerId, DockerEndpointSelector.Connection(connectionKey))

    assertEquals("${format.pathPrefix}abc123def456@c~3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", path.stringRoot)
    assertNull(path.endpoint)

    val descriptor = path.toEelDescriptor()
    assertInstanceOf(DockerContainerEelDescriptor::class.java, descriptor)
    assertEquals(connectionKey, descriptor.connectionKey)
    assertEquals(DOCKER_PROVIDER_ID, descriptor.providerId)
    assertEquals("abc123def456", descriptor.containerId)
    assertNull(descriptor.endpoint)
    assertEquals(path.stringRoot, descriptor.rootPathString)
  }

  @Test
  fun `an escaped connection id stays in one segment`() {
    val format = DockerEelPathFormat.Standard(false)
    val path = format.buildRootPath(containerId, DockerEndpointSelector.Connection(EngineConnectionKey("My Engine/~:@"))) + "/x"

    assertEquals($$"/$docker.ij/abc123def456@c~~4dy~20~45ngine~2f~~~3a~40/x", path.toString())
    assertEquals(DockerEndpointSelector.Connection(EngineConnectionKey("My Engine/~:@")), format.parse(path.toString())?.selector)
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a legacy path has a legacy selector and no connection`(isWindows: Boolean) {
    val format = DockerEelPathFormat.Standard(isWindows)

    val endpoint = format.parse("${format.pathPrefix}abc123def456@u~var~run~docker.sock/home")
    assertEquals(DockerEndpointSelector.Endpoint("unix:///var/run/docker.sock"), endpoint?.selector)
    assertNull(endpoint!!.toEelDescriptor().connectionKey)

    val default = format.parse("${format.pathPrefix}abc123def456@/home")
    assertEquals(DockerEndpointSelector.Default, default?.selector)
    assertEquals(DockerDefaultEndpoint.current, default!!.endpoint)
    assertNull(default.toEelDescriptor().connectionKey)
  }

  @Test
  fun `a connection selector is not a legacy endpoint`() {
    assertThrows<IllegalArgumentException> { DockerEndpointEncoder.decode("c~3f2a9c1e") }
    assertInstanceOf(DockerEndpointSelector.Endpoint::class.java, DockerEndpointEncoder.decodeSelector("u~var~run~docker.sock"))
    assertInstanceOf(DockerEndpointSelector.Connection::class.java, DockerEndpointEncoder.decodeSelector("c~3f2a9c1e"))
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `an invalid selector gives no path and no exception`(isWindows: Boolean) {
    val format = DockerEelPathFormat.Standard(isWindows)

    assertNull(format.parse("${format.pathPrefix}abc123def456@c~/home"))
    assertNull(format.parse("${format.pathPrefix}abc123def456@c~A/home"))
    assertNull(format.parse("${format.pathPrefix}abc123def456@c~~61/home"))
    assertNull(format.parse("${format.pathPrefix}abc123def456@unknown~x/home"))
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a foreign prefix is rejected`(isWindows: Boolean) {
    val podmanRoot = if (isWindows) "//podman.ij/abc123def456@c~x/home" else $$"/$podman.ij/abc123def456@c~x/home"

    assertNull(DockerEelPathFormat.detect(podmanRoot, isWindows))
    assertNull(DockerEelPathFormat.Standard(isWindows).parse(podmanRoot))
    assertNull(DockerEelPathFormat.Devcontainer(isWindows).parse(podmanRoot))
  }
}
