// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.roots

import com.intellij.java.configurationStore.saveProjectState
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.ModuleRootEventTracker
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Checks that proper [com.intellij.openapi.roots.ModuleRootListener.rootsChanged] are sent for changes in module roots.
 */
@TestApplication
class ModuleRootsChangedTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val projectDir by projectDirFixture
  private val project by projectFixture

  @Test
  fun `saving a module file inside its content root sends no root events`() {
    val rootEvents = createModuleAndTrackRootEvents(projectDir)
    project.saveProjectState()
    rootEvents.assertNoEvents(true)
  }

  @Test
  fun `saving a module file outside its content root sends root events`() {
    val rootEvents = createModuleAndTrackRootEvents(projectDir.resolve("src"))
    project.saveProjectState()
    rootEvents.assertEventsCount(2)
  }

  private fun createModuleAndTrackRootEvents(contentRootPath: Path): ModuleRootEventTracker {
    val module = project.createModule("main")
    val contentRoot = checkNotNull(VfsUtil.findFile(Files.createDirectories(contentRootPath), true))
    ModuleRootModificationUtil.addContentRoot(module, contentRoot)
    return ModuleRootEventTracker(project).also {
      it.reset()
      project.messageBus.connect(project).subscribe(ModuleRootListener.TOPIC, it)
    }
  }
}
