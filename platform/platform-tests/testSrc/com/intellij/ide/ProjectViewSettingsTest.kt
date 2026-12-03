// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide

import com.intellij.ide.projectView.ProjectViewSettings
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.util.treeView.NodeOptions
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ProjectViewSettingsTest {

  @Test
  fun testDefaultNodeOptions() {
    assertDefaultNodeOptions(NodeOptions.Immutable.DEFAULT)
    assertDefaultNodeOptions(object : NodeOptions {})
  }

  private fun assertDefaultNodeOptions(options: NodeOptions) {
    assertFalse(options.isFlattenPackages)
    assertFalse(options.isAbbreviatePackageNames)
    assertFalse(options.isHideEmptyMiddlePackages)
    assertFalse(options.isCompactDirectories)
    assertFalse(options.isShowLibraryContents)
  }


  @Test
  fun testDefaultViewSettings() {
    assertDefaultViewSettings(ViewSettings.Immutable.DEFAULT)
    assertDefaultViewSettings(object : ViewSettings {})
  }

  private fun assertDefaultViewSettings(settings: ViewSettings) {
    assertDefaultNodeOptions(settings)
    assertTrue(settings.isFoldersAlwaysOnTop)
    assertFalse(settings.isShowMembers)
    assertFalse(settings.isStructureView)
    assertTrue(settings.isShowModules)
    assertFalse(settings.isFlattenModules)
    assertTrue(settings.isShowURL)
  }


  @Test
  fun testDefaultProjectViewSettings() {
    assertDefaultProjectViewSettings(ProjectViewSettings.Immutable.DEFAULT)
    assertDefaultProjectViewSettings(object : ProjectViewSettings {})
  }

  private fun assertDefaultProjectViewSettings(settings: ProjectViewSettings) {
    assertDefaultViewSettings(settings)
    assertTrue(settings.isShowExcludedFiles)
    assertFalse(settings.isShowVisibilityIcons)
    assertTrue(settings.isUseFileNestingRules)
  }
}