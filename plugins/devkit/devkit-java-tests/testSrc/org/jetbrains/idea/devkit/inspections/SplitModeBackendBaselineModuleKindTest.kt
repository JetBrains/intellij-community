// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService.ModuleKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
internal class SplitModeBackendBaselineModuleKindTest : SplitModeModuleKindTestBase() {
  @Test
  fun testMarkerAloneIsBackendBaseline() {
    val descriptor = addContentModule("a", descriptorWithDependencies("intellij.platform.backend.baseline"))

    val resolvedModuleKind = assertModuleKind(ModuleKind.BACKEND_BASELINE, descriptor)
    assertEquals(MARKER_LINE, resolvedModuleKind.reasoning)
  }

  @Test
  fun testMarkerWithBackendDependencyIsBackend() {
    val descriptor = addContentModule("a", descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.backend"))

    assertModuleKind(ModuleKind.BACKEND, descriptor)
  }

  @Test
  fun testMarkerWithRpcIsBackend() {
    val descriptor = addContentModule("a", descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.rpc"))

    val resolvedModuleKind = assertModuleKind(ModuleKind.BACKEND, descriptor)
    assertEquals("$MARKER_LINE\n$RPC_LINE", resolvedModuleKind.reasoning)
  }

  @Test
  fun testMarkerWithFrontendDependencyIsMonolithLight() {
    val descriptor = addContentModule("a", descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.frontend"))

    val resolvedModuleKind = assertModuleKind(ModuleKind.MONOLITH_LIGHT, descriptor)
    assertEquals("Frontend dependency 'intellij.platform.frontend' from descriptor 'a.xml' in module 'a'\n\n$MARKER_LINE", resolvedModuleKind.reasoning)
  }

  @Test
  fun testMarkerWithFrontendDependencyAndRpcIsMixed() {
    val descriptor = addContentModule(
      "a",
      descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.frontend", "intellij.platform.rpc"),
    )

    val resolvedModuleKind = assertModuleKind(ModuleKind.MIXED, descriptor)
    assertEquals(
      "Frontend dependency 'intellij.platform.frontend' from descriptor 'a.xml' in module 'a'\n\n$MARKER_LINE\n$RPC_LINE",
      resolvedModuleKind.reasoning,
    )
  }

  @Test
  fun testMarkerWithFrontendAndBackendDependenciesIsMixed() {
    val descriptor = addContentModule(
      "a",
      descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.frontend", "intellij.platform.backend"),
    )

    assertModuleKind(ModuleKind.MIXED, descriptor)
  }

  @Test
  fun testMarkerWithMonolithDependencyIsMonolith() {
    val descriptor = addContentModule("a", descriptorWithDependencies("intellij.platform.backend.baseline", "intellij.platform.monolith"))

    assertModuleKind(ModuleKind.MONOLITH, descriptor)
  }

  @Test
  fun testTransitiveMarkerIsBackendBaseline() {
    addContentModule("b", descriptorWithDependencies("intellij.platform.backend.baseline"))
    val descriptor = addContentModule("a", descriptorWithDependencies("b"))

    assertModuleKind(ModuleKind.BACKEND_BASELINE, descriptor)
  }

  @Test
  fun testRequiredContentModuleWithMarkerMakesPluginBackendBaseline() {
    val pluginDescriptor = addPluginModule(
      "baseline.plugin",
      """
        <idea-plugin>
          <content>
            <module name="baseline.plugin.content" loading="required"/>
          </content>
        </idea-plugin>
      """.trimIndent(),
    )
    addContentModule("baseline.plugin.content", descriptorWithDependencies("intellij.platform.backend.baseline"))

    assertModuleKind(ModuleKind.BACKEND_BASELINE, pluginDescriptor)
  }

  @Test
  fun testPredefinedModuleKindWinsOverMarker() {
    val descriptor = addContentModule("intellij.platform.backend.split", descriptorWithDependencies("intellij.platform.backend.baseline"))

    assertModuleKind(ModuleKind.BACKEND, descriptor)
  }

  private fun descriptorWithDependencies(vararg dependencyNames: String): String {
    val dependencies = dependencyNames.joinToString("") { "<module name=\"$it\"/>" }
    return "<idea-plugin><dependencies>$dependencies</dependencies></idea-plugin>"
  }

  private companion object {
    const val MARKER_LINE = "Backend baseline dependency 'intellij.platform.backend.baseline' from descriptor 'a.xml' in module 'a'"
    const val RPC_LINE = "The dependency on 'intellij.platform.rpc' from descriptor 'a.xml' in module 'a' excludes JetBrains Light"
  }
}
