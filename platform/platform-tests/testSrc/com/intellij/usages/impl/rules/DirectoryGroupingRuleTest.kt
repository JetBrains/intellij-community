// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.usages.impl.rules

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
internal class DirectoryGroupingRuleTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @Test
  fun `base directory belongs to the usage path in a multi-root project`() {
    val module = projectFixture.get().createModule()
    val firstRoot = projectDirFixture.get().newVirtualDirectory("firstRoot")
    val usageRoot = projectDirFixture.get().newVirtualDirectory("usageRoot")
    ModuleRootModificationUtil.addContentRoot(module, firstRoot)
    ModuleRootModificationUtil.addContentRoot(module, usageRoot)
    val usageDirectory = projectDirFixture.get().newVirtualDirectory("usageRoot/res/values")

    val baseDirectory = TestDirectoryGroupingRule(projectFixture.get()).findBaseDirectory(usageDirectory)

    assertSame(usageRoot, baseDirectory,
               "Directory grouping must make a usage path relative to the base directory which contains it")
  }
}

/** Exposes base-directory selection for a focused grouping-rule test. */
private class TestDirectoryGroupingRule(project: Project) : DirectoryGroupingRule(project) {
  /** Returns the base directory that production grouping will use for the supplied directory. */
  fun findBaseDirectory(directory: VirtualFile): VirtualFile? = baseDirectoryFor(directory)
}
