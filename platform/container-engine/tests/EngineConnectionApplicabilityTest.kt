// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelDescriptorWithIsolatedWorkspace
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.provider.LocalEelDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

/** The rows and columns are the visibility table of `DockerCloudConfiguration.isVisibleInProject`. */
class EngineConnectionApplicabilityTest {
  @TestFactory
  fun `connection applies to context`(): List<DynamicTest> = cases.map { (accessEnvironment, context, expected) ->
    DynamicTest.dynamicTest("connection of $accessEnvironment in context $context: $expected") {
      assertEquals(expected, isApplicable(accessEnvironment, context) { first, second -> first == second })
    }
  }

  private class Remote(override val name: String) : EelDescriptor {
    override val osFamily: EelOsFamily = EelOsFamily.Posix
    override fun toString(): String = name
  }

  private class Container(override val name: String) : EelDescriptorWithIsolatedWorkspace {
    override val osFamily: EelOsFamily = EelOsFamily.Posix
    override fun toString(): String = name
  }

  companion object {
    private val local = LocalEelDescriptor
    private val remote1 = Remote("remote1")
    private val remote2 = Remote("remote2")
    private val container1 = Container("container1")
    private val container2 = Container("container2")

    private val cases: List<Triple<EelDescriptor, EelDescriptor, Boolean>> = listOf(
      // No project, or a local project.
      Triple(local, local, true),
      Triple(remote1, local, true),
      Triple(container1, local, false),
      // A project in another durable environment: a WSL distribution or an SSH machine.
      Triple(local, remote1, true),
      Triple(remote1, remote1, true),
      Triple(remote2, remote1, false),
      Triple(container1, remote1, false),
      // A project in a container.
      Triple(local, container1, false),
      Triple(remote1, container1, false),
      Triple(container1, container1, true),
      Triple(container2, container1, false),
    )
  }
}
