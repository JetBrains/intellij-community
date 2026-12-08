// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileEditorState
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.history.PlaceInfo
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.impl.IdeFrameGuests
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * [RecentLocationsDataModel] shows the places of every project that the caller names, not only of one, so that a
 * frame of several projects can show them together, see [IdeFrameGuests.frameProjectsOf].
 */
@TestApplication
internal class RecentLocationsDataModelTest {
  companion object {
    private val project1Fixture = projectFixture()
    private val project2Fixture = projectFixture()
  }

  private val project1 get() = project1Fixture.get()
  private val project2 get() = project2Fixture.get()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `the back places of every project merge, newest first`() {
    val placeOfProject1 = placeInfo(timeStamp = 10)
    val placeOfProject2 = placeInfo(timeStamp = 20)
    replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    replaceHistory(project2, backPlaces = mutableListOf(placeOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val places = model.getPlaces(false)

    assertThat(places.map { it.info }).containsExactly(placeOfProject2, placeOfProject1)
    assertThat(places.map { it.project }).containsExactly(project2, project1)
  }

  @Test
  fun `each edited place in a shared history belongs to its project`() {
    val file = LightVirtualFile("shared.txt")
    val first = placeInfo(10, file, project1)
    val second = placeInfo(20, file, project2)
    val sharedPlaces = mutableListOf(first, second)
    replaceHistory(project1, changePlaces = sharedPlaces)
    replaceHistory(project2, changePlaces = sharedPlaces)

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val items = model.getPlaces(true)
    assertThat(items.map { it.info }).containsExactly(second, first)
    assertThat(items.map { it.project }).containsExactly(project2, project1)

    model.removeItems(true, listOf(items.first()))

    assertThat(sharedPlaces).containsExactly(first)
    assertThat(model.getPlaces(true).single().project).isSameAs(project1)
  }

  @Test
  fun `one history keeps the newest place first, also for places with no timestamp`() {
    // a place has no timestamp when the platform creates it without one
    val older = placeInfo(timeStamp = -1)
    val newer = placeInfo(timeStamp = -1)
    replaceHistory(project1, backPlaces = mutableListOf(older, newer))

    val model = RecentLocationsDataModel(listOf(project1), null, null)

    assertThat(model.getPlaces(false).map { it.info }).containsExactly(newer, older)
  }

  @Test
  fun `a project with no history contributes nothing`() {
    val placeOfProject1 = placeInfo(timeStamp = 10)
    replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    replaceHistory(project2)

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)

    assertThat(model.getPlaces(false).map { it.info }).containsExactly(placeOfProject1)
  }

  @Test
  fun `removing an item removes it from the history of its own project only`() {
    val placeOfProject1 = placeInfo(timeStamp = 10)
    val placeOfProject2 = placeInfo(timeStamp = 20)
    val historyOfProject1 = replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    val historyOfProject2 = replaceHistory(project2, backPlaces = mutableListOf(placeOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val itemOfProject2 = model.getPlaces(false).single { it.info === placeOfProject2 }

    model.removeItems(false, listOf(itemOfProject2))

    assertThat(historyOfProject1.backPlaces).containsExactly(placeOfProject1)
    assertThat(historyOfProject2.backPlaces).isEmpty()
  }

  @Test
  fun `removing an edited item keeps the other edited places of its project`() {
    val placeOfProject1 = placeInfo(timeStamp = 10)
    val removedPlaceOfProject2 = placeInfo(timeStamp = 20)
    val keptPlaceOfProject2 = placeInfo(timeStamp = 30)
    val historyOfProject1 = replaceHistory(project1, changePlaces = mutableListOf(placeOfProject1))
    val historyOfProject2 = replaceHistory(project2, changePlaces = mutableListOf(removedPlaceOfProject2, keptPlaceOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val removedItem = model.getPlaces(true).single { it.info === removedPlaceOfProject2 }

    model.removeItems(true, listOf(removedItem))

    assertThat(historyOfProject1.changePlaces).containsExactly(placeOfProject1)
    assertThat(historyOfProject2.changePlaces).containsExactly(keptPlaceOfProject2)
    assertThat(model.getPlaces(true).map { it.info }).containsExactly(keptPlaceOfProject2, placeOfProject1)
  }

  @Test
  fun `the same place of two projects gives an item for each project`() {
    val file = LightVirtualFile("shared.txt")
    val placeOfProject1 = placeInfo(timeStamp = 10, file)
    val placeOfProject2 = placeInfo(timeStamp = 20, file)
    replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    replaceHistory(project2, backPlaces = mutableListOf(placeOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val places = model.getPlaces(false)

    assertThat(places.map { it.info }).containsExactly(placeOfProject2, placeOfProject1)
    assertThat(places.map { it.project }).containsExactly(project2, project1)
  }

  @Test
  fun `the same place twice in one project gives one item, the newest`() {
    val file = LightVirtualFile("shared.txt")
    val older = placeInfo(timeStamp = 10, file)
    val newer = placeInfo(timeStamp = 20, file)
    replaceHistory(project1, backPlaces = mutableListOf(older, newer))
    replaceHistory(project2)

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)

    assertThat(model.getPlaces(false).map { it.info }).containsExactly(newer)
  }

  @Test
  fun `an item names its project when another project has a place of a file with the same name`() {
    val placeOfProject1 = placeInfo(timeStamp = 10, LightVirtualFile("same-name.txt"))
    val placeOfProject2 = placeInfo(timeStamp = 20, LightVirtualFile("same-name.txt"))
    val otherPlaceOfProject2 = placeInfo(timeStamp = 30)
    replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    replaceHistory(project2, backPlaces = mutableListOf(placeOfProject2, otherPlaceOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val places = model.getPlaces(false)

    assertThat(places.map { it.info }).containsExactly(otherPlaceOfProject2, placeOfProject2, placeOfProject1)
    assertThat(places.map { it.namesProject }).containsExactly(false, true, true)
  }

  @Test
  fun `the places of one project name no project`() {
    val older = placeInfo(timeStamp = 10, LightVirtualFile("same-name.txt"))
    val newer = placeInfo(timeStamp = 20, LightVirtualFile("same-name.txt"))
    replaceHistory(project1, backPlaces = mutableListOf(older, newer))
    replaceHistory(project2, backPlaces = mutableListOf(placeInfo(timeStamp = 30)))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)

    assertThat(model.getPlaces(false).map { it.namesProject }).containsExactly(false, false, false)
  }

  @Test
  fun `an item names no project after the item of the other project is removed`() {
    val placeOfProject1 = placeInfo(timeStamp = 10, LightVirtualFile("same-name.txt"))
    val placeOfProject2 = placeInfo(timeStamp = 20, LightVirtualFile("same-name.txt"))
    replaceHistory(project1, backPlaces = mutableListOf(placeOfProject1))
    replaceHistory(project2, backPlaces = mutableListOf(placeOfProject2))

    val model = RecentLocationsDataModel(listOf(project1, project2), null, null)
    val places = model.getPlaces(false)
    assertThat(places.map { it.namesProject }).containsExactly(true, true)

    model.removeItems(false, places.filter { it.project === project2 })

    val placesAfterRemove = model.getPlaces(false)
    assertThat(placesAfterRemove.map { it.info }).containsExactly(placeOfProject1)
    assertThat(placesAfterRemove.map { it.namesProject }).containsExactly(false)
  }

  @Test
  fun `an edited place that enters the list after a removal has its breadcrumbs`() {
    setRecentLocationsLimit(1)
    val older = placeInfo(timeStamp = 10)
    val newer = placeInfo(timeStamp = 20)
    replaceHistory(project1, changePlaces = mutableListOf(older, newer))

    val model = RecentLocationsDataModel(listOf(project1), null, null)
    val newerItem = model.getPlaces(true).single()
    assertThat(newerItem.info).isSameAs(newer)
    assertThat(model.getBreadcrumbsMap(true)[newer]).isEqualTo(newer.file.name)

    model.removeItems(true, listOf(newerItem))

    assertThat(model.getPlaces(true).map { it.info }).containsExactly(older)
    assertThat(model.getBreadcrumbsMap(true)[older]).isEqualTo(older.file.name)
  }

  @Test
  fun `a back place that enters the list after a removal has its breadcrumbs`() {
    setRecentLocationsLimit(1)
    val older = placeInfo(timeStamp = 10)
    val newer = placeInfo(timeStamp = 20)
    replaceHistory(project1, backPlaces = mutableListOf(older, newer))

    val model = RecentLocationsDataModel(listOf(project1), null, null)
    val newerItem = model.getPlaces(false).single()
    assertThat(newerItem.info).isSameAs(newer)
    assertThat(model.getBreadcrumbsMap(false)[newer]).isEqualTo(newer.file.name)

    model.removeItems(false, listOf(newerItem))

    assertThat(model.getPlaces(false).map { it.info }).containsExactly(older)
    assertThat(model.getBreadcrumbsMap(false)[older]).isEqualTo(older.file.name)
  }

  /** Sets the limit of the places that the model lists, until the end of the test. */
  private fun setRecentLocationsLimit(limit: Int) {
    val uiSettings = UISettings.getInstance()
    val oldLimit = uiSettings.recentLocationsLimit
    uiSettings.recentLocationsLimit = limit
    Disposer.register(disposable) { uiSettings.recentLocationsLimit = oldLimit }
  }

  private fun placeInfo(
    timeStamp: Long,
    file: VirtualFile = LightVirtualFile("recent-location-$timeStamp.txt"),
    project: Project? = null,
  ): PlaceInfo {
    val document = EditorFactory.getInstance().createDocument("line1\nline2\nline3\n")
    val caretPosition = document.createRangeMarker(0, 0)
    return PlaceInfo(
      file = file,
      navigationState = FileEditorState.INSTANCE,
      editorTypeId = "text-editor",
      window = null as EditorWindow?,
      isPreviewTab = false,
      caretPosition = caretPosition,
      timeStamp = timeStamp,
      project = project,
    )
  }

  private fun replaceHistory(
    project: Project,
    changePlaces: MutableList<PlaceInfo> = mutableListOf(),
    backPlaces: MutableList<PlaceInfo> = mutableListOf(),
  ): FakeIdeDocumentHistory {
    val history = FakeIdeDocumentHistory(changePlaces, backPlaces)
    project.replaceService(IdeDocumentHistory::class.java, history, disposable)
    return history
  }
}

/** Only the places that [RecentLocationsDataModel] reads and writes; every other member is unused by it. */
private class FakeIdeDocumentHistory(
  private val changePlaces: MutableList<PlaceInfo>,
  private val backPlaces: MutableList<PlaceInfo>,
) : IdeDocumentHistory() {
  override fun includeCurrentCommandAsNavigation(): Unit = throw UnsupportedOperationException()
  override fun setCurrentCommandHasMoves(): Unit = throw UnsupportedOperationException()
  override fun includeCurrentPlaceAsChangePlace(): Unit = throw UnsupportedOperationException()
  override fun clearHistory(): Unit = throw UnsupportedOperationException()
  override fun back(): Unit = throw UnsupportedOperationException()
  override fun forward(): Unit = throw UnsupportedOperationException()
  override fun isBackAvailable(): Boolean = throw UnsupportedOperationException()
  override fun isForwardAvailable(): Boolean = throw UnsupportedOperationException()
  override fun navigatePreviousChange(): Unit = throw UnsupportedOperationException()
  override fun navigateNextChange(): Unit = throw UnsupportedOperationException()
  override fun isNavigatePreviousChangeAvailable(): Boolean = throw UnsupportedOperationException()
  override fun isNavigateNextChangeAvailable(): Boolean = throw UnsupportedOperationException()
  override fun getChangedFiles(): List<VirtualFile> = throw UnsupportedOperationException()
  override fun prepareHistorySnapshot(): NavigationHistorySnapshot = throw UnsupportedOperationException()
  override fun getChangePlaces(): List<PlaceInfo> = changePlaces
  override fun getBackPlaces(): List<PlaceInfo> = backPlaces
  override fun getForwardPlaces(): List<PlaceInfo> = throw UnsupportedOperationException()
  override fun removeChangePlace(placeInfo: PlaceInfo) {
    changePlaces.remove(placeInfo)
  }

  override fun removeBackPlace(placeInfo: PlaceInfo) {
    backPlaces.remove(placeInfo)
  }

  override fun gotoPlaceInfo(info: PlaceInfo): Unit = throw UnsupportedOperationException()
  override fun gotoPlaceInfo(info: PlaceInfo, focusEditor: Boolean): Unit = throw UnsupportedOperationException()
  override fun onSelectionChanged(): Unit = throw UnsupportedOperationException()
  override fun reallyExcludeCurrentCommandAsNavigation(): Unit = throw UnsupportedOperationException()
  override fun isSame(first: PlaceInfo, second: PlaceInfo): Boolean = first.file == second.file && first.navigationState == second.navigationState
}
