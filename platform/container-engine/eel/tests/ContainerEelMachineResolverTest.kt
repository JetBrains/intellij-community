// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.docker.DOCKER_PROVIDER_ID
import com.intellij.platform.containerEngine.docker.eel.DockerEelPathFormat
import com.intellij.platform.containerEngine.docker.eel.DockerEndpointSelector
import com.intellij.platform.containerEngine.docker.eel.toEelDescriptor
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.ijent.IjentSessionState
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/**
 * The resolution does no I/O: the machines use an environment and a starter that fail on each call.
 */
class ContainerEelMachineResolverTest {
  private val scope = CoroutineScope(Job())

  private val machines = ContainerEelMachines(scope, FailingEnvironment, failingStarter)

  @AfterEach
  fun tearDown() {
    scope.cancel()
  }

  @Test
  fun `a descriptor that names no engine connection is not for the resolver`() {
    val id = DockerEelPathFormat.ContainerIdentifier.Id(SHORT_ID)
    val notServed = listOf(
      FakeAccessEnvironment,
      DockerEelPathFormat.Standard().buildRootPath(id, DockerEndpointSelector.Default).toEelDescriptor(),
      DockerEelPathFormat.Standard().buildRootPath(id, DockerEndpointSelector.Endpoint("tcp://192.168.1.10:2375")).toEelDescriptor(),
      DockerEelPathFormat.Devcontainer().buildRootPath(DockerEelPathFormat.ContainerIdentifier.DevcontainerId(SHORT_ID),
                                                       DockerEndpointSelector.Connection(CONNECTION_KEY)).toEelDescriptor(),
    )
    for (descriptor in notServed) {
      assertNull(machines.machine(descriptor), "$descriptor")
    }
    assertEquals(emptyList<Any>(), machines.descriptors.toList())
  }

  @Test
  fun `equal descriptors give the same machine without I-O`() {
    for (providerId in listOf(DOCKER_PROVIDER_ID, PODMAN_PROVIDER_ID)) {
      val first = ContainerEelRoots.descriptorOf(providerId, FULL_ID, CONNECTION_KEY)!!
      val second = ContainerEelRoots.descriptorOfPath(first.rootPathString + "/etc/os-release")!!
      assertNotSame(first, second)
      assertEquals(first, second)

      val machine = machines.machine(first)!!
      assertSame(machine, machines.machine(second))
      assertSame(machine, machines.machineByInternalName(machine.internalName))
      assertSame(first, machine.descriptor)
      assertFalse(machine.isConnected)
      assertEquals(IjentSessionState.NotDeployed, machine.ijentSessionState.value)
    }
  }

  @Test
  fun `another connection or another container gives another machine`() {
    val machine = machines.machine(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!)!!
    val otherConnection = machines.machine(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, FULL_ID, EngineConnectionKey("other"))!!)!!
    val otherContainer = machines.machine(ContainerEelRoots.descriptorOf(DOCKER_PROVIDER_ID, "0123456789ab", CONNECTION_KEY)!!)!!
    val podman = machines.machine(ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!)!!
    assertEquals(4, setOf(machine, otherConnection, otherContainer, podman).size)
    assertFalse(machine.ownsDescriptor(podman.descriptor))
  }

  @Test
  fun `the platform resolver gives the same answers`(): Unit = timeoutRunBlocking {
    val resolver = ContainerEelMachineResolver(scope)
    val descriptor = ContainerEelRoots.descriptorOf(PODMAN_PROVIDER_ID, FULL_ID, CONNECTION_KEY)!!
    val machine = resolver.getResolvedEelMachine(descriptor)!!
    assertSame(machine, resolver.resolveEelMachine(descriptor))
    assertSame(machine, resolver.resolveEelMachineByInternalName(machine.internalName))
    assertNull(resolver.getResolvedEelMachine(FakeAccessEnvironment))
    assertNull(resolver.resolveEelMachineByInternalName("WSL-Ubuntu"))
    assertEquals(listOf(descriptor), resolver.getCachedDescriptors().toList())
  }
}
