// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.projectView

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.createChildDirectory
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture.Companion.getOrCreateModuleDir
import com.intellij.ide.projectView.ProjectViewNode
import com.intellij.ide.projectView.ProjectViewSettings
import com.intellij.ide.projectView.ViewSettings
import com.intellij.ide.projectView.impl.ProjectViewState
import com.intellij.ide.util.treeView.NodeOptions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.directoryContent
import com.intellij.util.io.generateInVirtualTempDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertNotEquals

@TestApplication
class ProjectFilesPaneTest {
  private val fixture by projectViewPaneFixture()

  private val contentRootPresentation: String
    get() = FileUtil.getLocationRelativeToUserHome(ModuleRootManager.getInstance(fixture.module).contentRoots[0].presentableUrl)

  @BeforeEach
  fun setUp(): Unit = with(fixture) {
    selectProjectFilesPane()
  }

  private fun allowed(any: Any?): Boolean {
    val node = any as? ProjectViewNode<*> ?: return true
    val file = node.virtualFile ?: return true
    return ProjectFileIndex.getInstance(fixture.project).isInContent(file)
  }

  @Test
  fun `test default settings`(): Unit = with(fixture) {
    val settings = currentSettings // mutable delegate
    val state = ProjectViewState.getInstance(project)

    // ProjectViewSettings

    val defaultShowExcludedFiles = ProjectViewSettings.Immutable.DEFAULT.isShowExcludedFiles
    assertEquals(defaultShowExcludedFiles, settings.isShowExcludedFiles)
    state.showExcludedFiles = !defaultShowExcludedFiles
    assertEquals(!defaultShowExcludedFiles, settings.isShowExcludedFiles)

    val defaultShowVisibilityIcons = ProjectViewSettings.Immutable.DEFAULT.isShowVisibilityIcons
    assertEquals(defaultShowVisibilityIcons, settings.isShowVisibilityIcons)
    state.showVisibilityIcons = !defaultShowVisibilityIcons
    assertEquals(!defaultShowVisibilityIcons, settings.isShowVisibilityIcons)

    val defaultUseFileNestingRules = ProjectViewSettings.Immutable.DEFAULT.isUseFileNestingRules
    assertEquals(defaultUseFileNestingRules, settings.isUseFileNestingRules)
    state.useFileNestingRules = !defaultUseFileNestingRules
    assertEquals(!defaultUseFileNestingRules, settings.isUseFileNestingRules)

    // ViewSettings

    val defaultFoldersAlwaysOnTop = ViewSettings.Immutable.DEFAULT.isFoldersAlwaysOnTop
    assertEquals(defaultFoldersAlwaysOnTop, settings.isFoldersAlwaysOnTop)
    state.foldersAlwaysOnTop = !defaultFoldersAlwaysOnTop
    assertEquals(!defaultFoldersAlwaysOnTop, settings.isFoldersAlwaysOnTop)

    val defaultShowMembers = ViewSettings.Immutable.DEFAULT.isShowMembers
    assertEquals(defaultShowMembers, settings.isShowMembers)
    state.showMembers = !defaultShowMembers
    assertEquals(!defaultShowMembers, settings.isShowMembers)

    val defaultStructureView = ViewSettings.Immutable.DEFAULT.isStructureView
    assertEquals(defaultStructureView, settings.isStructureView)

    val defaultShowModules = ViewSettings.Immutable.DEFAULT.isShowModules
    assertEquals(defaultShowModules, settings.isShowModules)
    state.showModules = !defaultShowModules
    assertEquals(!defaultShowModules, settings.isShowModules)

    val defaultFlattenModules = ViewSettings.Immutable.DEFAULT.isFlattenModules
    assertEquals(defaultFlattenModules, settings.isFlattenModules)
    state.flattenModules = !defaultFlattenModules
    assertEquals(false, settings.isFlattenModules) // depends on show modules
    state.showModules = true // to test dependency of FlattenModules and ShowModules
    assertEquals(!defaultFlattenModules, settings.isFlattenModules)

    val defaultShowURL = ViewSettings.Immutable.DEFAULT.isShowURL
    assertEquals(defaultShowURL, settings.isShowURL)
    state.showURL = !defaultShowURL
    assertEquals(defaultShowURL, settings.isShowURL) // TODO: cannot be changed now

    // NodeOptions

    val defaultFlattenPackages = NodeOptions.Immutable.DEFAULT.isFlattenPackages
    assertEquals(defaultFlattenPackages, settings.isFlattenPackages)
    state.flattenPackages = !defaultFlattenPackages
    assertEquals(!defaultFlattenPackages, settings.isFlattenPackages)

    val defaultAbbreviatePackageNames = NodeOptions.Immutable.DEFAULT.isAbbreviatePackageNames
    assertEquals(false, settings.isAbbreviatePackageNames) // not supported in the Scope view
    state.abbreviatePackageNames = !defaultAbbreviatePackageNames
    assertEquals(false, settings.isAbbreviatePackageNames) // not supported in the Scope view

    val defaultHideEmptyMiddlePackages = NodeOptions.Immutable.DEFAULT.isHideEmptyMiddlePackages
    assertEquals(defaultHideEmptyMiddlePackages, settings.isHideEmptyMiddlePackages)
    state.hideEmptyMiddlePackages = !defaultHideEmptyMiddlePackages
    assertEquals(!defaultHideEmptyMiddlePackages, settings.isHideEmptyMiddlePackages)

    val defaultCompactDirectories = NodeOptions.Immutable.DEFAULT.isCompactDirectories
    assertEquals(defaultCompactDirectories, settings.isCompactDirectories)
    state.compactDirectories = !defaultCompactDirectories
    assertEquals(!defaultCompactDirectories, settings.isCompactDirectories)

    val defaultShowLibraryContents = NodeOptions.Immutable.DEFAULT.isShowLibraryContents
    assertEquals(false, settings.isShowLibraryContents) // not supported in the Scope view
    state.showLibraryContents = !defaultShowLibraryContents
    assertEquals(false, settings.isShowLibraryContents) // not supported in the Scope view
  }

  @Test
  fun `test default settings with modules in project`(): Unit = with(fixture) {
    val root = directoryContent {
      dir("one") {}
      dir("two") {}
    }.generateInVirtualTempDir()
    PsiTestUtil.addContentRoot(createModule("qualified.one"), root.findChild("one")!!)
    PsiTestUtil.addContentRoot(createModule("qualified.two"), root.findChild("two")!!)
    waitWhileBusy()

    val settings = currentSettings // mutable delegate
    val state = ProjectViewState.getInstance(project)

    // ProjectViewSettings

    val defaultShowExcludedFiles = ProjectViewSettings.Immutable.DEFAULT.isShowExcludedFiles
    assertEquals(defaultShowExcludedFiles, settings.isShowExcludedFiles)
    state.showExcludedFiles = !defaultShowExcludedFiles
    assertEquals(!defaultShowExcludedFiles, settings.isShowExcludedFiles)

    val defaultShowVisibilityIcons = ProjectViewSettings.Immutable.DEFAULT.isShowVisibilityIcons
    assertEquals(defaultShowVisibilityIcons, settings.isShowVisibilityIcons)
    state.showVisibilityIcons = !defaultShowVisibilityIcons
    assertEquals(!defaultShowVisibilityIcons, settings.isShowVisibilityIcons)

    val defaultUseFileNestingRules = ProjectViewSettings.Immutable.DEFAULT.isUseFileNestingRules
    assertEquals(defaultUseFileNestingRules, settings.isUseFileNestingRules)
    state.useFileNestingRules = !defaultUseFileNestingRules
    assertEquals(!defaultUseFileNestingRules, settings.isUseFileNestingRules)

    // ViewSettings

    val defaultFoldersAlwaysOnTop = ViewSettings.Immutable.DEFAULT.isFoldersAlwaysOnTop
    assertEquals(defaultFoldersAlwaysOnTop, settings.isFoldersAlwaysOnTop)
    state.foldersAlwaysOnTop = !defaultFoldersAlwaysOnTop
    assertEquals(!defaultFoldersAlwaysOnTop, settings.isFoldersAlwaysOnTop)

    val defaultShowMembers = ViewSettings.Immutable.DEFAULT.isShowMembers
    assertEquals(defaultShowMembers, settings.isShowMembers)
    state.showMembers = !defaultShowMembers
    assertEquals(!defaultShowMembers, settings.isShowMembers)

    val defaultStructureView = ViewSettings.Immutable.DEFAULT.isStructureView
    assertEquals(defaultStructureView, settings.isStructureView)

    val defaultShowModules = ViewSettings.Immutable.DEFAULT.isShowModules
    assertEquals(defaultShowModules, settings.isShowModules)
    state.showModules = !defaultShowModules
    assertEquals(!defaultShowModules, settings.isShowModules)

    val defaultFlattenModules = ViewSettings.Immutable.DEFAULT.isFlattenModules
    assertEquals(defaultFlattenModules, settings.isFlattenModules)
    state.flattenModules = !defaultFlattenModules
    assertEquals(false, settings.isFlattenModules) // depends on show modules
    state.showModules = true // to test dependency of FlattenModules and ShowModules
    assertEquals(!defaultFlattenModules, settings.isFlattenModules)

    val defaultShowURL = ViewSettings.Immutable.DEFAULT.isShowURL
    assertEquals(defaultShowURL, settings.isShowURL)
    state.showURL = !defaultShowURL
    assertEquals(defaultShowURL, settings.isShowURL) // TODO: cannot be changed now

    // NodeOptions

    val defaultFlattenPackages = NodeOptions.Immutable.DEFAULT.isFlattenPackages
    assertEquals(defaultFlattenPackages, settings.isFlattenPackages)
    state.flattenPackages = !defaultFlattenPackages
    assertEquals(!defaultFlattenPackages, settings.isFlattenPackages)

    val defaultAbbreviatePackageNames = NodeOptions.Immutable.DEFAULT.isAbbreviatePackageNames
    assertEquals(false, settings.isAbbreviatePackageNames) // not supported in the Scope view
    state.abbreviatePackageNames = !defaultAbbreviatePackageNames
    assertEquals(false, settings.isAbbreviatePackageNames) // not supported in the Scope view

    val defaultHideEmptyMiddlePackages = NodeOptions.Immutable.DEFAULT.isHideEmptyMiddlePackages
    assertEquals(defaultHideEmptyMiddlePackages, settings.isHideEmptyMiddlePackages)
    state.hideEmptyMiddlePackages = !defaultHideEmptyMiddlePackages
    assertEquals(!defaultHideEmptyMiddlePackages, settings.isHideEmptyMiddlePackages)

    val defaultCompactDirectories = NodeOptions.Immutable.DEFAULT.isCompactDirectories
    assertEquals(defaultCompactDirectories, settings.isCompactDirectories)
    state.compactDirectories = !defaultCompactDirectories
    assertEquals(!defaultCompactDirectories, settings.isCompactDirectories)

    val defaultShowLibraryContents = NodeOptions.Immutable.DEFAULT.isShowLibraryContents
    assertEquals(false, settings.isShowLibraryContents) // not supported in the Scope view
    state.showLibraryContents = !defaultShowLibraryContents
    assertEquals(false, settings.isShowLibraryContents) // not supported in the Scope view
  }

  @Test
  fun `test node collapse on sibling add`(): Unit = with(fixture) {
    with(ProjectViewState.getInstance(project)) {
      showExcludedFiles = false
      showModules = false
    }
    val test = createTreeTest().setFilter { allowed(it.lastPathComponent) }
    val temp = getOrCreateModuleDir(module)
    val root = createChildDirectory(temp, "module")
    PsiTestUtil.addSourceRoot(module, root)

    val parent = createChildDirectory(root, "parent")
    val folder = createChildDirectory(parent, "folder")

    selectFile(folder)
    assertStructure(test, " -" + contentRootPresentation + "\n" +
                          "  -parent\n" +
                          "   folder\n")

    selectFile(createChildDirectory(folder, "child"))
    assertStructure(test, " -" + contentRootPresentation + "\n" +
                          "  -parent\n" +
                          "   -folder\n" +
                          "    child\n")

    selectFile(createChildDirectory(parent, "sibling"))
    assertStructure(test, " -" + contentRootPresentation + "\n" +
                          "  -parent\n" +
                          "   -folder\n" +
                          "    child\n" +
                          "   sibling\n")
  }

  @Test
  fun `test file nesting support`(): Unit = with(fixture) {
    with(ProjectViewState.getInstance(project)) {
      showModules = false
    }
    val test = createTreeTest().setFilter { allowed(it.lastPathComponent) }
    val root = directoryContent {
      dir("src") {
        dir("com") {
          file("test.js")
          file("test.js.map")
        }
      }
    }.generateInVirtualTempDir()
    PsiTestUtil.addSourceRoot(module, root.findChild("src")!!)
    val mapFile = root.findFileByRelativePath("src/com/test.js.map")!!

    setFileNestingRules(".js" to ".js.map")
    selectFile(mapFile)
    assertStructure(test, " -" + contentRootPresentation + "\n" +
                          "  -com\n" +
                          "   -test.js\n" +
                          "    test.js.map\n")

    val structureBefore = print(test)
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        projectView.setUseFileNestingRules(false)
      }
    }
    selectFile(mapFile)
    assertStructure(test, " -" + contentRootPresentation + "\n" +
                          "  -com\n" +
                          "   test.js\n" +
                          "   test.js.map\n")

    assertNotEquals(structureBefore, print(test))
  }
}
