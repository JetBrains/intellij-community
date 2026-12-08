// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.eel.DockerContainerEelDescriptor
import com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormat
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointSelector
import com.intellij.platform.containerEngine.docker.eel.toEelDescriptor
import com.intellij.platform.containerEngine.eel.EngineConnectionSelector
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.containerEngine.podman.eel.PodmanEelDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ContainerEelRootsTest {
  private val selector = EngineConnectionSelector.encode(CONNECTION_KEY)

  /**
   * The Docker plugin claims a Docker path when its selector is not [DockerEndpointSelector.Connection], and each Dev Container path.
   * This module claims a Docker path when its selector is [DockerEndpointSelector.Connection], and each valid Podman path.
   * The test checks both rules on the same paths, so no path has two backends.
   */
  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `the roots of the Docker plugin and of this module are disjoint`(isWindows: Boolean) {
    val docker = DockerEelPathFormat.Standard(isWindows).pathPrefix
    val devcontainer = DockerEelPathFormat.Devcontainer(isWindows).pathPrefix
    val podman = if (isWindows) "//podman.ij/" else "/\$podman.ij/"
    val paths = listOf(
      "$docker$SHORT_ID@/etc/os-release",
      "$docker$SHORT_ID@",
      "$docker$SHORT_ID@u~var~run~docker.sock/home",
      "$docker$SHORT_ID@tcp~192.168.1.10~2375",
      "$docker$SHORT_ID@ssh~user@host~22~var~run~docker.sock/tmp",
      "$docker$SHORT_ID@$selector/etc/os-release",
      "$docker$SHORT_ID@$selector",
      "$devcontainer$SHORT_ID@/workspace",
      "$devcontainer$SHORT_ID@np~.~pipe~docker_engine/workspace",
      "$devcontainer$SHORT_ID@$selector/workspace",
      "$podman$SHORT_ID@$selector/etc",
      "$podman$SHORT_ID@",
      "$docker$SHORT_ID@c~Bad/etc",
      "${docker}short@$selector/etc",
      "/home/user/project",
      "C:/Users/user",
    )
    var ours = 0
    var plugin = 0
    for (path in paths) {
      val claimedByUs = ContainerEelRoots.descriptorOfPath(path, isWindows) != null
      val claimedByPlugin = claimedByDockerPlugin(path, isWindows)
      assertFalse(claimedByUs && claimedByPlugin, "Both backends claim $path")
      if (claimedByUs) ours++
      if (claimedByPlugin) plugin++
    }
    assertEquals(3, ours)
    assertEquals(7, plugin)
  }

  /** The rule of `EelDockerMrfsBackend.compute` of the Docker plugin. */
  private fun claimedByDockerPlugin(path: String, isWindows: Boolean): Boolean {
    val format = DockerEelPathFormat.detect(path, isWindows) ?: return false
    val parsed = format.parse(path) ?: return false
    return when (parsed.selector) {
      DockerEndpointSelector.Default, is DockerEndpointSelector.Endpoint -> true
      is DockerEndpointSelector.Connection -> false
    }
  }

  @Test
  fun `a served root gives the descriptor of the path format`() {
    val docker = ContainerEelRoots.descriptorOfPath("/\$docker.ij/$SHORT_ID@$selector/etc/os-release", isWindows = false)
    assertEquals(DockerEelPathFormat.Standard(false).buildRootPath(DockerEelPathFormat.ContainerIdentifier.Id(SHORT_ID),
                                                                   DockerEndpointSelector.Connection(CONNECTION_KEY)).toEelDescriptor(),
                 docker)
    assertInstanceOf(DockerContainerEelDescriptor::class.java, docker)
    assertEquals(CONNECTION_KEY, docker!!.connectionKey)
    assertEquals(SHORT_ID, docker.containerId)

    val podman = ContainerEelRoots.descriptorOfPath("/\$podman.ij/$SHORT_ID@$selector/tmp", isWindows = false)
    assertInstanceOf(PodmanEelDescriptor::class.java, podman)
    assertEquals("/\$podman.ij/$SHORT_ID@$selector", podman!!.rootPathString)
    assertEquals(CONNECTION_KEY, podman.connectionKey)
  }

  @ParameterizedTest
  @ValueSource(strings = ["/\$docker.ij/", "//docker.ij/", "/\$podman.ij/", "//podman.ij/"])
  fun `the prefix check knows each prefix`(prefix: String) {
    assertTrue(ContainerEelRoots.hasContainerPrefix("$prefix$SHORT_ID@$selector"))
    assertFalse(ContainerEelRoots.hasContainerPrefix(prefix.drop(1)))
  }

  @Test
  fun `the descriptor builder takes the short ID and rejects an unknown provider`() {
    val docker = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    assertEquals(SHORT_ID, docker.containerId)
    assertEquals(ContainerEelRoots.descriptorOfPath(docker.rootPathString), docker)
    val podman = ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    assertEquals(ContainerEelRoots.descriptorOfPath(podman.rootPathString), podman)
    assertNull(ContainerEelRoots.descriptorOf(EngineProviderId("other"), FULL_ID, CONNECTION_KEY))
    assertNull(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, "short", CONNECTION_KEY))
  }

  @Test
  fun `the internal name is reversible and independent of the OS`() {
    for (providerId in listOf(DOCKER_PROVIDER_ID, PODMAN_PROVIDER_ID)) {
      val descriptor = ContainerEelRoots.descriptorOf(providerId, FULL_ID, CONNECTION_KEY)!!
      val name = ContainerEelRoots.internalName(descriptor)
      assertEquals("ContainerEngine-${providerId.value}-$SHORT_ID@$selector", name)
      assertEquals(descriptor, ContainerEelRoots.descriptorOfInternalName(name))
    }
    assertNull(ContainerEelRoots.descriptorOfInternalName("Docker-$SHORT_ID@$selector"))
    assertNull(ContainerEelRoots.descriptorOfInternalName("ContainerEngine-"))
    assertNull(ContainerEelRoots.descriptorOfInternalName("ContainerEngine-docker-$SHORT_ID@"))
    assertNull(ContainerEelRoots.descriptorOfInternalName("ContainerEngine-other-$SHORT_ID@$selector"))
  }

  @Test
  fun `the file system URI differs from the URI of the Docker plugin and between descriptors`() {
    val docker = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    val otherConnection = ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, EngineConnectionKey("other"))!!
    val podman = ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    val uri = ContainerEelRoots.nioFsUri(docker)
    assertEquals("ijent://container-engine/docker-$SHORT_ID@$selector", uri.toString())
    assertNotEquals("docker", uri.authority)
    assertNotEquals(uri, ContainerEelRoots.nioFsUri(otherConnection))
    assertNotEquals(uri, ContainerEelRoots.nioFsUri(podman))
  }
}
