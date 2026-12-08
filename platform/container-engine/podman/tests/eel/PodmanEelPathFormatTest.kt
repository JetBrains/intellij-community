// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.podman.eel

import com.intellij.platform.containerEngine.EngineConnectionKey
import com.intellij.platform.containerEngine.podman.PODMAN_PROVIDER_ID
import com.intellij.platform.eel.EelDescriptorWithIsolatedWorkspace
import com.intellij.platform.eel.EelDescriptorWithSshForwardingEnabled
import com.intellij.platform.eel.EelDescriptorWithoutNativeFileChooserSupport
import com.intellij.platform.eel.EelOsFamily
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class PodmanEelPathFormatTest {
  private val connectionKey = EngineConnectionKey("3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c")

  private fun prefix(isWindows: Boolean): String = if (isWindows) "//podman.ij/" else $$"/$podman.ij/"

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `the root has the podman prefix and the connection selector`(isWindows: Boolean) {
    val format = PodmanEelPathFormat(isWindows)
    val root = format.buildRootPath("abc123def456", connectionKey)

    assertEquals(prefix(isWindows), format.pathPrefix)
    assertEquals("${prefix(isWindows)}abc123def456@c~3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", root.rootPathString)
    assertEquals(root.rootPathString, root.toString())
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a path survives the round trip`(isWindows: Boolean) {
    val format = PodmanEelPathFormat(isWindows)
    for (id in listOf(connectionKey, EngineConnectionKey("My Engine/~:@"))) {
      val path = format.buildRootPath("abc123def456", id) + "/home/user/file.txt"
      val parsed = format.parse(path.toString())

      assertEquals(path, parsed)
      assertEquals(id, parsed!!.connectionKey)
      assertEquals("abc123def456", parsed.containerId)
      assertEquals("/home/user/file.txt", parsed.innerPath)
    }
    assertEquals("", format.parse(format.buildRootPath("abc123def456", connectionKey).toString())?.innerPath)
  }

  @Test
  fun `a connection id with characters that need an escape stays in one segment`() {
    val path = PodmanEelPathFormat(false).buildRootPath("abc123def456", EngineConnectionKey("My Engine/~:@")) + "/x"

    assertEquals($$"/$podman.ij/abc123def456@c~~4dy~20~45ngine~2f~~~3a~40/x", path.toString())
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a path without a connection selector is rejected`(isWindows: Boolean) {
    val format = PodmanEelPathFormat(isWindows)
    val prefix = prefix(isWindows)

    assertNull(format.parse("${prefix}abc123def456@/home"))
    assertNull(format.parse("${prefix}abc123def456@u~var~run~docker.sock/home"))
    assertNull(format.parse("${prefix}abc123def456@tcp~host~2375/home"))
    assertNull(format.parse("${prefix}abc123def456@c~A/home"))
    assertNull(format.parse("${prefix}abc123def456/home"))
    assertNull(format.parse("${prefix}short@c~x/home"))
    assertNull(format.parse("${prefix}abc-123-def4@c~x/home"))
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `a foreign prefix is rejected`(isWindows: Boolean) {
    val format = PodmanEelPathFormat(isWindows)
    val docker = if (isWindows) "//docker.ij/abc123def456@c~x/home" else $$"/$docker.ij/abc123def456@c~x/home"

    assertNull(format.parse(docker))
    assertNull(format.parse("/home/user"))
    assertNull(format.parse("${prefix(!isWindows)}abc123def456@c~x/home"))
  }

  @Test
  fun `an invalid container id or an empty connection id has no root`() {
    assertThrows<IllegalArgumentException> { PodmanEelPathFormat(false).buildRootPath("short", connectionKey) }
    assertThrows<IllegalArgumentException> { PodmanEelPathFormat(false).buildRootPath("abc123def456", EngineConnectionKey("")) }
  }

  @Test
  fun `the descriptor holds the parts of the root and compares by the root`() {
    val format = PodmanEelPathFormat(false)
    val descriptor = PodmanEelDescriptor(format.buildRootPath("abc123def456", connectionKey) + "/home")

    assertEquals(PODMAN_PROVIDER_ID, descriptor.providerId)
    assertEquals("abc123def456", descriptor.containerId)
    assertEquals(connectionKey, descriptor.connectionKey)
    assertEquals($$"/$podman.ij/abc123def456@c~3f2a9c1e-0b7d-4e8a-9c6f-1d2e3f4a5b6c", descriptor.rootPathString)
    assertEquals(EelOsFamily.Posix, descriptor.osFamily)
    assertInstanceOf(EelDescriptorWithIsolatedWorkspace::class.java, descriptor)
    assertInstanceOf(EelDescriptorWithoutNativeFileChooserSupport::class.java, descriptor)
    assertInstanceOf(EelDescriptorWithSshForwardingEnabled::class.java, descriptor)

    assertEquals(descriptor, PodmanEelDescriptor(format.buildRootPath("abc123def456", connectionKey)))
    assertNotEquals(descriptor, PodmanEelDescriptor(format.buildRootPath("abc123def456", EngineConnectionKey("other"))))
  }
}
