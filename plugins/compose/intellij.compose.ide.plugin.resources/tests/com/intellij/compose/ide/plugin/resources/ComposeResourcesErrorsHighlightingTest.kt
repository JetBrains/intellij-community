// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compose.ide.plugin.resources

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal abstract class ComposeResourcesErrorsHighlightingTest : ComposeResourcesCodeInsightTestCase() {

  @Test
  fun `test no errors in source files`() = testComposeResourcesProject {
    assertNoHighlightingErrors(sourceSetKotlinFiles())
  }

  /**
   * Collects the Kotlin files of the current source set.
   * The resource resolution needs the canonical file, so this function maps every file through [canonicalProjectFile].
   */
  private fun sourceSetKotlinFiles(): List<VirtualFile> {
    val sourceSetRoot = projectRoot.findFileByRelativePath("composeApp/src/$sourceSetName/kotlin")
                        ?: error("Cannot find the Kotlin source root of $sourceSetName")

    val kotlinFiles = mutableListOf<VirtualFile>()
    VfsUtilCore.iterateChildrenRecursively(sourceSetRoot, null) { file ->
      if (!file.isDirectory && file.extension == "kt") {
        kotlinFiles.add(file)
      }
      true
    }

    return kotlinFiles.map { canonicalProjectFile(projectRelativePath(it)) }
  }

  private fun assertNoHighlightingErrors(files: List<VirtualFile>) {
    val errorsByFileName = mutableMapOf<String, List<String>>()

    timeoutRunBlocking {
      for (file in files) {
        withContext(Dispatchers.EDT) { codeInsightFixture.configureFromExistingVirtualFile(file) }

        val errors = codeInsightFixture
          .doHighlighting()
          .filter { it.severity == HighlightSeverity.ERROR }
          .mapNotNull { it.description }

        if (errors.isNotEmpty()) {
          errorsByFileName[file.name] = errors
        }
      }
    }

    assertTrue(
      errorsByFileName.isEmpty(),
      errorsByFileName.entries.joinToString("\n\n") { (fileName, errors) ->
        "$fileName:\n${errors.joinToString("\n") { "  - $it" }}"
      }
    )
  }
}

@ComposeResourcesAllSourceSets
internal class PhysicalFilesComposeResourcesErrorsHighlightingTest : ComposeResourcesErrorsHighlightingTest() {
  override val accessorsMode: ComposeResourcesAccessorsMode
    get() = ComposeResourcesAccessorsMode.PHYSICAL_FILES
}

@ComposeResourcesAllSourceSets
internal class ResolveExtensionComposeResourcesErrorsHighlightingTest : ComposeResourcesErrorsHighlightingTest() {
  override val accessorsMode: ComposeResourcesAccessorsMode
    get() = ComposeResourcesAccessorsMode.RESOLVE_EXTENSION
}
