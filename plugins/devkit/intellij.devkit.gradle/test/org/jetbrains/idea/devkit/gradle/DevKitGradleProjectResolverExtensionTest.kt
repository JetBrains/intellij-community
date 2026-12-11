// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.gradle

import com.intellij.devkit.gradle.tooling.IntelliJPlatformGradleModel
import com.intellij.gradle.toolingExtension.modelAction.GradleModelFetchPhase
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Files

internal class DevKitGradleProjectResolverExtensionTest {

  @Test
  fun testModelIsFetchedBeforeTaskExecution() {
    val modelProvider = DevKitGradleProjectResolverExtension().modelProviders.single()

    assertEquals(GradleModelFetchPhase.PROJECT_LOADED_PHASE, modelProvider.phase)
  }

  @Test
  fun testFailedFetchWithoutIntelliJPlatformModelIsIgnored() {
    val context = Proxy.newProxyInstance(
      javaClass.classLoader,
      arrayOf(ProjectResolverContext::class.java),
    ) { _, method, arguments ->
      when (method.name) {
        "hasModulesWithModel" -> {
          assertSame(IntelliJPlatformGradleModel::class.java, arguments.single())
          false
        }
        else -> error("Unexpected ProjectResolverContext call: ${method.name}")
      }
    } as ProjectResolverContext

    IntelliJPlatformGradleSyncListener().onModelFetchFailed(context, RuntimeException("Expected sync failure"))
  }

  @Test
  fun testReadsProductReleaseCatalog() {
    val file = Files.createTempFile("product-releases", ".txt")
    try {
      Files.writeString(
        file,
        """
          IU${'\t'}2025.2.6${'\t'}RELEASE
          IU${'\t'}253.123${'\t'}EAP
          IC-2024.3
          IC${'\t'}2024.3
          IC${'\t'}2024.3${'\t'}RELEASE${'\t'}unexpected
        """.trimIndent(),
      )

      assertEquals(
        mapOf(
          "IU" to listOf(
            IntelliJPlatformProductRelease("2025.2.6", "RELEASE"),
            IntelliJPlatformProductRelease("253.123", "EAP"),
          ),
        ),
        file.toString().readProductReleases(),
      )
    }
    finally {
      Files.deleteIfExists(file)
    }
  }

  @Test
  fun testReadsBundledPluginsCatalog() {
    val file = Files.createTempFile("bundled-plugins", ".txt")
    try {
      Files.writeString(
        file,
        """
          com.intellij.java${'\t'}Java
          org.jetbrains.kotlin${'\t'}Kotlin
          com.intellij.copyright
          ${'\t'}empty-id
        """.trimIndent(),
      )

      assertEquals(
        listOf(
          IntelliJPlatformBundledArtifact("com.intellij.java", "Java"),
          IntelliJPlatformBundledArtifact("org.jetbrains.kotlin", "Kotlin"),
          IntelliJPlatformBundledArtifact("com.intellij.copyright", ""),
        ),
        file.toString().readBundledPlugins(),
      )
    }
    finally {
      Files.deleteIfExists(file)
    }
  }

  @Test
  fun testReadsBundledModulesCatalog() {
    val file = Files.createTempFile("bundled-modules", ".txt")
    try {
      Files.writeString(
        file,
        """
          intellij.platform.vcs.impl${'\t'}VCS Implementation
          intellij.java.psi${'\t'}Java PSI
          intellij.platform.core
        """.trimIndent(),
      )

      assertEquals(
        listOf(
          IntelliJPlatformBundledArtifact("intellij.platform.vcs.impl", "VCS Implementation"),
          IntelliJPlatformBundledArtifact("intellij.java.psi", "Java PSI"),
          IntelliJPlatformBundledArtifact("intellij.platform.core", ""),
        ),
        file.toString().readBundledModules(),
      )
    }
    finally {
      Files.deleteIfExists(file)
    }
  }
}
