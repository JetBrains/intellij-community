// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.eel

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class ContainerEelPathSyntaxTest {
  @Test
  fun `the root splits into the container id, the selector and the inner path`() {
    assertEquals(ContainerRootParts("abc123def456", "c~x", "/home/user"), ContainerEelPathSyntax.splitRoot("abc123def456@c~x/home/user"))
    assertEquals(ContainerRootParts("abc123def456", "", "/"), ContainerEelPathSyntax.splitRoot("abc123def456@/"))
    assertEquals(ContainerRootParts("abc123def456", "ssh~user@host~22", null), ContainerEelPathSyntax.splitRoot("abc123def456@ssh~user@host~22"))
  }

  @Test
  fun `a root without a separator or without a container id does not split`() {
    assertNull(ContainerEelPathSyntax.splitRoot("abc123def456/home"))
    assertNull(ContainerEelPathSyntax.splitRoot("@c~x/home"))
  }

  @Test
  fun `a valid container id has 12 ASCII letters or digits`() {
    assertDoesNotThrow { ContainerEelPathSyntax.requireValidContainerId("abc123DEF456", "Container ID") }
    assertEquals(12, ContainerEelPathSyntax.CONTAINER_ID_LENGTH)
  }

  @ParameterizedTest
  @ValueSource(strings = ["", "abc123def45", "abc123def4567", "abc-123_def!", "abc123деф456"])
  fun `an invalid container id is rejected`(value: String) {
    assertThrows<IllegalArgumentException> { ContainerEelPathSyntax.requireValidContainerId(value, "Container ID") }
  }

  @Test
  fun `the prefix has the Unix and the Windows form`() {
    assertEquals($$"/$podman.ij/", ContainerEelPathSyntax.pathPrefix("podman.ij", isWindows = false))
    assertEquals("//podman.ij/", ContainerEelPathSyntax.pathPrefix("podman.ij", isWindows = true))
  }
}
