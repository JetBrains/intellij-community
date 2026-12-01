// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.EelMachineResolver
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap

/**
 * The owner of the container machines: one machine for each served descriptor, see [ContainerEelRoots.servedDescriptorOrNull].
 *
 * The registry keeps a machine for the lifetime of [scope]. Each machine gets a child scope of [scope] for its sessions.
 * The functions do no I/O, start no process and deploy no IJent.
 */
internal class ContainerEelMachines(
  private val scope: CoroutineScope,
  private val environment: ContainerDeployEnvironment,
  private val starter: ContainerSessionStarter,
) {
  private val machines = ConcurrentHashMap<ContainerEelDescriptor, ContainerEelMachine>()

  /** Returns the machine of [descriptor], or null when this module does not serve it. The first call creates the machine. */
  fun machine(descriptor: EelDescriptor): ContainerEelMachine? {
    val served = ContainerEelRoots.servedDescriptorOrNull(descriptor) ?: return null
    return machines.computeIfAbsent(served) {
      ContainerEelMachine(it, ParentOfIjentScopes(scope.childScope("Container machine ${it.rootPathString}")), environment, starter)
    }
  }

  fun machineByInternalName(internalName: String): ContainerEelMachine? =
    ContainerEelRoots.descriptorOfInternalName(internalName)?.let(::machine)

  val descriptors: Collection<ContainerEelDescriptor> get() = machines.keys
}

/**
 * The extension `com.intellij.eelMachineResolver` for the descriptors that [ContainerEelRoots.servedDescriptorOrNull] accepts.
 *
 * Each descriptor is resolved at once, without I/O. A resolution starts no IJent and runs no engine CLI.
 * Each other descriptor is not for this resolver, and the functions return null.
 */
internal class ContainerEelMachineResolver(scope: CoroutineScope) : EelMachineResolver {
  private val machines = ContainerEelMachines(scope, PlatformContainerDeployEnvironment, ContainerSessionStarter.StrategyContainerSessionStarter)

  override fun getResolvedEelMachine(eelDescriptor: EelDescriptor): ContainerEelMachine? = machines.machine(eelDescriptor)

  override suspend fun resolveEelMachine(eelDescriptor: EelDescriptor): ContainerEelMachine? = machines.machine(eelDescriptor)

  override suspend fun resolveEelMachineByInternalName(internalName: String): ContainerEelMachine? = machines.machineByInternalName(internalName)

  override fun getCachedDescriptors(): Collection<EelDescriptor> = machines.descriptors
}
