// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lvcs.impl

import com.intellij.history.ActivityId
import com.intellij.history.LocalHistory
import com.intellij.history.core.HistoryPathFilter
import com.intellij.history.integration.IntegrationFixture.Companion.createChildData
import com.intellij.history.integration.IntegrationFixture.Companion.createChildDirectory
import com.intellij.history.integration.IntegrationFixture.Companion.move
import com.intellij.history.integration.integrationFixture
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.service
import com.intellij.openapi.util.Clock
import com.intellij.openapi.util.Disposer
import com.intellij.platform.lvcs.impl.settings.ActivityViewApplicationSettings
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.application
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class LocalHistoryActivityProviderTest {
  private val fixture by integrationFixture()

  private val showSystemLabels get() = application.service<ActivityViewApplicationSettings>().showSystemLabels

  @BeforeEach
  fun hideSystemLabels(@TestDisposable disposable: Disposable) {
    val applicationSettings = application.service<ActivityViewApplicationSettings>()
    val prev = applicationSettings.showSystemLabels
    applicationSettings.showSystemLabels = false
    Disposer.register(disposable) { applicationSettings.showSystemLabels = prev }
  }

  @Test
  fun `test single file`() {
    val file = fixture.createFile("file.txt")
    val otherFile = fixture.createFile("other.txt")

    val keyword = "239"
    val contents = listOf("initial", "content1$keyword", "content2", "content3", "current")

    for (c in contents) {
      fixture.setContent(file, c)
      fixture.setContent(otherFile, c)
    }

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFile(file)

    val fileActivity = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))
    assertEquals(/* file created + content changes */contents.size + 1, fileActivity.items.size)

    val activityContents = fixture.getContentFor(file, fileActivity.getChangeSets())
    assertEquals(/* content before change happened */listOf("") + contents.dropLast(1), activityContents.reversed())

    val filteredActivity = provider.filterActivityList(scope, fileActivity, ActivityFilter(null, keyword, showSystemLabels))
    assertEquals(fileActivity.items[2], filteredActivity?.single())
  }

  @Test
  fun `test multiple labels`() {
    val file = fixture.createFile("file.txt")

    fixture.setContent(file, "initial")
    val systemLabel = "system label"
    fixture.vcs.putSystemLabel(systemLabel, fixture.project.locationHash, -1)

    fixture.setContent(file, "content1")
    val userLabel = "user label"
    fixture.vcs.putUserLabel(userLabel, fixture.project.locationHash)

    fixture.setContent(file, "content2")
    val visibleUserLabel = "visible user label"
    fixture.vcs.putUserLabel(visibleUserLabel, fixture.project.locationHash)
    val hiddenUserLabel1 = "hidden user label 1"
    fixture.vcs.putUserLabel(hiddenUserLabel1, fixture.project.locationHash)
    val hiddenUserLabel2 = "hidden user label 2"
    fixture.vcs.putUserLabel(hiddenUserLabel2, fixture.project.locationHash)

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFile(file)

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))
    val labelNames = activityList.getLabelNameSet()

    assertTrue(labelNames.containsAll(listOf(userLabel, visibleUserLabel)))
    assertTrue(labelNames.intersect(listOf(systemLabel, hiddenUserLabel1, hiddenUserLabel2)).isEmpty())
  }

  @Test
  fun `test multiple event and user labels`() {
    val file = fixture.createFile("file.txt")

    val activityId = ActivityId("dummyProvider", "dummyActivity")
    val localHistory = LocalHistory.getInstance()

    fixture.setContent(file, "initial")
    val visibleEventLabel1 = "visible event label 1"
    localHistory.putEventLabel(fixture.project, visibleEventLabel1, activityId)
    val userLabel1 = "user label 1"
    localHistory.putUserLabel(fixture.project, userLabel1)
    localHistory.putEventLabel(fixture.project, "event label 1", activityId)
    val userLabel2 = "user label 2"
    localHistory.putUserLabel(fixture.project, userLabel2)

    fixture.setContent(file, "content1")
    val visibleEventLabel2 = "visible event label 2"
    localHistory.putEventLabel(fixture.project, visibleEventLabel2, activityId)
    localHistory.putEventLabel(fixture.project, "hidden event label 1", activityId)

    fixture.setContent(file, "content2")
    val userLabel3 = "user label 3"
    localHistory.putUserLabel(fixture.project, userLabel3)
    localHistory.putEventLabel(fixture.project, "hidden event label 2", activityId)
    localHistory.putEventLabel(fixture.project, "hidden event label 3", activityId)

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFile(file)

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))
    val labelNames = activityList.getLabelNameSet()

    assertEquals(listOf(userLabel1, userLabel2, userLabel3, visibleEventLabel1, visibleEventLabel2), labelNames.toList().sorted())
  }

  @Test
  fun `test directory`() {
    val directory = fixture.createDirectory("directory")
    val file = createChildData(directory, "file.txt")
    val otherFile = fixture.createFile("other.txt")

    fixture.setContent(file, "initial")
    val label = "label"
    fixture.vcs.putUserLabel(label, fixture.project.locationHash)

    fixture.setContent(otherFile, "initial")
    fixture.vcs.putUserLabel("hidden label", fixture.project.locationHash)

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFile(directory)

    val directoryActivity = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))
    assertEquals(4, directoryActivity.items.size)
    assertEquals(listOf("label",
                                 "Modify ${file.name}",
                                 "Create ${file.name}",
                                 "Create ${directory.name}"), directoryActivity.getNamesList())
  }

  @Test
  fun `test recent activity`() {
    val file = fixture.createFile("file.txt")
    val otherFile = fixture.createFile("other.txt")

    for (c in listOf("initial", "current")) {
      fixture.setContent(file, c)
      fixture.setContent(otherFile, c)
    }

    val label1 = "label1"
    val label2 = "label2"
    val systemLabel = "system label"
    val otherProjectLabel = "other fixture.project label"

    fixture.vcs.putUserLabel(label1, fixture.project.locationHash)
    fixture.vcs.putUserLabel(label2, fixture.project.locationHash)
    fixture.vcs.putSystemLabel(systemLabel, fixture.project.locationHash, -1)
    fixture.vcs.putUserLabel(otherProjectLabel, "other-fixture.project")

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.Recent

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))
    val labelNames = activityList.getLabelNameSet()

    assertTrue(labelNames.containsAll(listOf(label1, label2)))
    assertTrue(labelNames.intersect(listOf(systemLabel, otherProjectLabel)).isEmpty())

    for (f in listOf(file, otherFile)) {
      val filter = HistoryPathFilter.create(file.name, fixture.project)
      val fileActivity = provider.loadActivityList(scope, ActivityFilter(filter, null, showSystemLabels))
      assertEquals(3, fileActivity.items.size)

      val activityContents = fixture.getContentFor(file, fileActivity.getChangeSets())
      assertEquals(listOf("initial", ""), activityContents)
    }
  }

  @Test
  fun `test multiple files history`() {
    // Local History records the time in milliseconds, so the change sets of the two files often get the same timestamp
    Clock.setTime(1000)
    val file = fixture.createFile("file.txt")
    val otherFile = fixture.createFile("other.txt")
    val excludedFile = fixture.createFile("excluded.txt")

    for (c in listOf("initial", "current")) {
      fixture.setContent(file, c)
      fixture.setContent(otherFile, c)
      fixture.setContent(excludedFile, c)
    }

    val visibleLabel = "visible label"
    val hiddenLabel = "invisible label"
    fixture.vcs.putUserLabel(visibleLabel, fixture.project.locationHash)
    fixture.vcs.putUserLabel(hiddenLabel, fixture.project.locationHash)

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFiles(listOf(file, otherFile))

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))

    assertEquals(listOf(visibleLabel,
                                 "Modify ${otherFile.name}",
                                 "Modify ${file.name}",
                                 "Modify ${otherFile.name}",
                                 "Modify ${file.name}",
                                 "Create ${otherFile.name}",
                                 "Create ${file.name}"), activityList.getNamesList())
  }

  @Test
  fun `test parent directory and child file history`() {
    val file = fixture.createFile("file.txt")
    val directory = fixture.createDirectory("directory")

    fixture.setContent(file, "initial")
    fixture.setContent(file, "content")

    // Starting an action to set a normal name instead of WriteCommandAction.getDefaultCommandName
    val moveActionName = "Move ${file.name}"
    val action = LocalHistory.getInstance().startAction(moveActionName)
    move(file, directory)
    action.finish()

    fixture.setContent(file, "current")

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFiles(listOf(file, directory))

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))

    assertEquals(listOf("Modify ${file.name}",
                                 moveActionName,
                                 "Modify ${file.name}",
                                 "Modify ${file.name}",
                                 "Create ${directory.name}",
                                 "Create ${file.name}"), activityList.getNamesList())
  }

  @Test
  fun `test diff data`() {
    val file = fixture.createFile("file.txt")
    val directory = fixture.createDirectory("directory")
    val innerDirectory = createChildDirectory(directory, "innerDirectory")

    fixture.setContent(file, "initial")
    fixture.setContent(file, "content")

    val provider = LocalHistoryActivityProvider(fixture.project, fixture.gateway)
    val scope = ActivityScope.fromFiles(listOf(fixture.root))

    val activityList = provider.loadActivityList(scope, ActivityFilter(null, null, showSystemLabels))

    assertEquals(listOf("MODIFIED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, 0, 1))
    assertEquals(listOf("ADDED:${innerDirectory.name}"), getDiffDataForSelection(provider, scope, activityList, 1, 2))
    assertEquals(listOf("ADDED:${directory.name}"), getDiffDataForSelection(provider, scope, activityList, 2, 3))
    assertEquals(listOf("ADDED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, 3, 4))
    assertEquals(listOf("ADDED:${file.name}", "ADDED:${directory.name}", "ADDED:${innerDirectory.name}").sorted(),
                          getDiffDataForSelection(provider, scope, activityList, 0, 4))

    assertEquals(listOf("MODIFIED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithNext, 0))
    assertEquals(listOf("MODIFIED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, 0))

    assertEquals(listOf("MODIFIED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithNext, 1))
    assertEquals(listOf("MODIFIED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, 1))

    assertEquals(listOf("ADDED:${innerDirectory.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithNext, 2))
    assertEquals(listOf("MODIFIED:${file.name}", "ADDED:${innerDirectory.name}").sorted(),
                          getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, 2))

    assertEquals(listOf("ADDED:${directory.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithNext, 3))
    assertEquals(listOf("MODIFIED:${file.name}", "ADDED:${directory.name}", "ADDED:${innerDirectory.name}").sorted(),
                          getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, 3))

    assertEquals(listOf("ADDED:${file.name}"), getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithNext, 4))
    assertEquals(listOf("ADDED:${file.name}", "ADDED:${directory.name}", "ADDED:${innerDirectory.name}").sorted(),
                          getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, 4))
  }

  private fun getDiffDataForSelection(provider: LocalHistoryActivityProvider, scope: ActivityScope, activityList: ActivityData,
                                      diffMode: DirectoryDiffMode, index: Int): List<String> {
    return getDiffDataForSelection(provider, scope, activityList, diffMode, index, index)
  }

  private fun getDiffDataForSelection(provider: LocalHistoryActivityProvider, scope: ActivityScope, activityList: ActivityData,
                                      from: Int, to: Int): List<String> {
    return getDiffDataForSelection(provider, scope, activityList, DirectoryDiffMode.WithLocal, from, to)
  }

  private fun getDiffDataForSelection(provider: LocalHistoryActivityProvider, scope: ActivityScope, activityList: ActivityData,
                                      diffMode: DirectoryDiffMode, from: Int, to: Int): List<String> {
    val selection = ActivitySelection(listOf(from, to).distinct().map { activityList.items[it] }, activityList)
    return provider.loadDiffData(scope, selection, diffMode)!!.presentableChanges.map { "${it.fileStatus}:${it.filePath.name}" }.sorted()
  }

  private fun ActivityData.getLabelNameSet(): Set<String> {
    return items.mapNotNull { (it as? LabelActivityItem)?.name }.toSet()
  }

  private fun ActivityData.getNamesList(): List<String> {
    return items.mapNotNull { (it as? ChangeSetActivityItem)?.name }
  }
}
