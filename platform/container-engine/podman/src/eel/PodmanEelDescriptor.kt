// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman.eel

import com.intellij.platform.containerEngine.EngineConnectionId
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.eel.ContainerEelDescriptor
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.eel.EelDescriptorWithIsolatedWorkspace
import com.intellij.platform.eel.EelDescriptorWithSshForwardingEnabled
import com.intellij.platform.eel.EelDescriptorWithoutNativeFileChooserSupport
import com.intellij.platform.eel.EelOsFamily
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import java.nio.file.Path

/**
 * The Eel descriptor of a Podman container of a saved engine connection.
 *
 * The descriptor has the same markers as the Docker descriptor:
 * - The project gets an isolated workspace.
 * - The IDE does not use the native file chooser.
 * - The local SSH agent is forwarded silently, as for a Docker container.
 *
 * Two descriptors are equal when their root paths are equal.
 */
@ApiStatus.Internal
class PodmanEelDescriptor(path: PodmanEelPath) : ContainerEelDescriptor, EelDescriptorWithoutNativeFileChooserSupport,
                                                 EelDescriptorWithIsolatedWorkspace, EelDescriptorWithSshForwardingEnabled {
  override val providerId: EngineProviderId get() = PODMAN_PROVIDER_ID

  override val containerId: String = path.containerId

  override val connectionId: EngineConnectionId = path.connectionId

  override val rootPathString: String = path.rootPathString

  override val rootPath: Path get() = Path.of(rootPathString)

  override val osFamily: EelOsFamily get() = EelOsFamily.Posix

  override val name: @NonNls String = "Podman: $containerId"

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as PodmanEelDescriptor

    return rootPathString == other.rootPathString
  }

  override fun hashCode(): Int = rootPathString.hashCode()

  override fun toString(): String = "PodmanEelDescriptor(rootPathString='$rootPathString')"
}
