// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService.ModuleKind
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeModuleKindResolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class SplitModeLightFrontendModuleKindTest : SplitModeModuleKindTestBase() {
  @Test
  fun testFrontendModuleWithoutRpcIsLightFrontendAndNotInspected() {
    val descriptor = addContentModule(
      "lite.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <localInspection/>
          </extensions>
        </idea-plugin>
      """.trimIndent(),
    )
    myFixture.configureFromExistingVirtualFile(descriptor.virtualFile)

    myFixture.checkHighlighting()

    val resolvedModuleKind = runReadActionBlocking {
      SplitModeModuleKindResolver.getOrComputeDescriptorAnalysis(descriptor as XmlFile).resolvedModuleKind
    }
    assertEquals(ModuleKind.LIGHT_FRONTEND, resolvedModuleKind.kind)
    assertEquals(
      """
        Frontend dependency 'intellij.platform.frontend' from descriptor 'lite.module.frontend.xml' in module 'lite.module.frontend'
        No dependency on 'intellij.platform.rpc' was found
      """.trimIndent(),
      resolvedModuleKind.reasoning,
    )
  }

  @Test
  fun testBackendModuleWithoutRpcIsBackend() {
    val descriptor = addContentModule(
      "regular.module.backend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.BACKEND, descriptor)
  }

  @Test
  fun testFrontendModuleWithRpcIsFrontend() {
    val descriptor = addContentModule(
      "regular.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.FRONTEND, descriptor)
  }

  @Test
  fun testFrontendModuleWithTransitiveRpcIsFrontend() {
    addContentModule(
      "rpc.user",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )
    val descriptor = addContentModule(
      "regular.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="rpc.user"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.FRONTEND, descriptor)
  }

  @Test
  fun testPredefinedFrontendDependencyImpliesRpc() {
    val descriptor = addContentModule(
      "regular.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend.split"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.FRONTEND, descriptor)
  }

  @Test
  fun testResolvedPredefinedFrontendDependencyImpliesRpc() {
    addContentModule("intellij.platform.frontend.split", "<idea-plugin/>")
    val descriptor = addContentModule(
      "regular.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend.split"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.FRONTEND, descriptor)
  }

  @Test
  fun testResolvedPlatformFrontendDependencyDoesNotImplyRpc() {
    addContentModule("intellij.platform.frontend", "<idea-plugin/>")
    val descriptor = addContentModule(
      "lite.module.frontend",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.LIGHT_FRONTEND, descriptor)
  }

  @Test
  fun testPredefinedModuleKindWinsOverLightFrontendKind() {
    val descriptor = addContentModule(
      "intellij.platform.frontend.split",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.FRONTEND, descriptor)
  }

  @Test
  fun testFrontendAndBackendModuleWithoutRpcIsMixed() {
    val descriptor = addContentModule(
      "mixed.module",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.MIXED, descriptor)
  }

  @Test
  fun testModuleWithOnlyRpcIsShared() {
    val descriptor = addContentModule(
      "shared.module",
      """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent(),
    )

    assertModuleKind(ModuleKind.SHARED, descriptor)
  }
}
