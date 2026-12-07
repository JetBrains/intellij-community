// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl.indexing

import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class IndexableFilesExcludedWithDirectoryIndexExcludePolicyTest {
  private val indexableFiles by indexableFilesFixture()
  private val project: Project get() = indexableFiles.project
  @Test
  fun `file residing under directory excluded by DirectoryIndexExcludePolicy must not be indexed`() {
    lateinit var excludedDir: DirectorySpec
    indexableFiles.createJavaModule("moduleName") {
      content("contentRoot") {
        excludedDir = dir("excludedByPolicy") {
          file("ExcludedFile.java", "class ExcludedFile {}")
        }
      }
    }
    val excludedDirFile = excludedDir.file  // load VFS synchronously outside read action
    val directoryIndexExcludePolicy = object : DirectoryIndexExcludePolicy {
      override fun getExcludeUrlsForProject() = arrayOf(excludedDirFile.url)
    }
    maskDirectoryIndexExcludePolicy(directoryIndexExcludePolicy)
    indexableFiles.assertIndexableFiles()
  }

  private fun maskDirectoryIndexExcludePolicy(vararg directoryIndexExcludePolicy: DirectoryIndexExcludePolicy) {
    runWriteActionAndWait {
      (DirectoryIndexExcludePolicy.EP_NAME.getPoint(project) as ExtensionPointImpl<DirectoryIndexExcludePolicy>).maskAll(
        directoryIndexExcludePolicy.toList(), indexableFiles.disposable, true)
      indexableFiles.fireRootsChanged()
    }
  }
}
