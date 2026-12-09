// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EngineProviderOrderTest {
  private class NamedProvider(id: String, override val displayName: String = id) : EngineProvider {
    override val id: EngineProviderId = EngineProviderId(id)

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = error("Not used")
  }

  private fun order(vararg providers: EngineProvider): List<String> = providers.toList().inDisplayOrder().map { it.id.value }

  @Test
  fun `Docker comes first, then Podman, whatever the order of the registration`() {
    assertEquals(listOf("docker", "podman"), order(NamedProvider("podman"), NamedProvider("docker")))
    assertEquals(listOf("docker", "podman"), order(NamedProvider("docker"), NamedProvider("podman")))
  }

  @Test
  fun `the other providers follow by display name and ignore the case`() {
    val ordered = order(
      NamedProvider("z", "Zeta"), NamedProvider("podman"), NamedProvider("a", "alpha"), NamedProvider("docker"), NamedProvider("m", "Mu"),
    )
    assertEquals(listOf("docker", "podman", "a", "m", "z"), ordered)
  }

  @Test
  fun `the other providers come after Docker also when only one first provider exists`() {
    assertEquals(listOf("podman", "a"), order(NamedProvider("a", "Alpha"), NamedProvider("podman")))
  }
}
