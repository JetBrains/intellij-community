// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.roots

import com.intellij.java.configurationStore.saveProjectState
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.testFramework.ModuleRootEventTracker
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Checks that proper [com.intellij.openapi.roots.ModuleRootListener.rootsChanged] are sent for changes in module roots.
 */
@TestApplication
class ModuleRootsChangedTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val project by projectFixture

  private lateinit var moduleRootListener: ModuleRootEventTracker
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    module = project.createModule("main")
    moduleRootListener = ModuleRootEventTracker(project)
    project.messageBus.connect(project).subscribe(ModuleRootListener.TOPIC, moduleRootListener)
  }

  @Test
  fun `no rootsChanged on saving iml file`() {
    project.saveProjectState()
    moduleRootListener.assertNoEvents(true)
  }
}