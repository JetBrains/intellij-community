// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel.impl

import com.intellij.platform.core.nio.fs.MultiRoutingFileSystemProvider
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelMachine
import com.intellij.platform.eel.EelUnavailableException
import com.intellij.platform.eel.provider.EelEnvironmentInitializer
import com.intellij.platform.eel.provider.resolveEelMachine
import java.nio.file.FileSystems

/**
 * The extension `com.intellij.eelEnvironmentInitializer` for the descriptors that [ContainerEelRoots.servedDescriptorOrNull] accepts.
 *
 * It deploys IJent with [EelMachine.toEelApi] and registers the root in the multi-routing file system.
 * It does not start a container that does not run. Each other descriptor gives null at once.
 */
internal class ContainerEelEnvironmentInitializer : EelEnvironmentInitializer {
  @Throws(EelUnavailableException::class)
  override suspend fun tryInitialize(eelDescriptor: EelDescriptor): EelMachine? {
    val descriptor = ContainerEelRoots.servedDescriptorOrNull(eelDescriptor) ?: return null
    val provider = FileSystems.getDefault().provider()
    if (provider !is MultiRoutingFileSystemProvider) return null
    val machine = descriptor.resolveEelMachine()
    machine.toEelApi(descriptor)
    provider.theOnlyFileSystem.getBackend(descriptor.rootPathString)
    return machine
  }
}
