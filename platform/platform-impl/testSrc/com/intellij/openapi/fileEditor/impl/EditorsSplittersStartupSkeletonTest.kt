// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileEditor.FileEditorManagerKeys
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vfs.FileIdAdapter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.fileEditorManagerFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.StartupUiGate
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import java.awt.Insets

/**
 * The startup skeleton copies the saved editor layout, see [EditorsSplittersStartupSkeleton].
 * The startup restore replaces only its leaves.
 */
@TestApplication
internal class EditorsSplittersStartupSkeletonTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture(
    openProjectTask = OpenProjectTask {
      beforeInitTasks += { it.putUserData(FileEditorManagerKeys.ALLOW_IN_LIGHT_PROJECT, true) }
    },
    openAfterCreation = true,
  )
  private val managerFixture = projectFixture.fileEditorManagerFixture()

  private val left = LightVirtualFile("left.txt", PlainTextFileType.INSTANCE, "left")
  private val right = LightVirtualFile("right.txt", PlainTextFileType.INSTANCE, "right")

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    managerFixture.get().closeAllFiles()
  }

  @Test
  fun `the skeleton copies the saved split layout`(): Unit = timeoutRunBlocking {
    val splitters = managerFixture.get().mainSplitters
    val saved = splitState(leftInsets = "10.00,0.00,0.00,0.00")

    withContext(Dispatchers.EDT) {
      splitters.showStartupSkeleton(saved)

      val splitter = splitters.components.filterIsInstance<Splitter>().single()
      assertThat(splitter.orientation).isTrue()
      assertThat(splitter.proportion).isEqualTo(0.3f)
      assertThat(splitter.getClientProperty(EditorsSplitters.SPLITTER_KEY)).isEqualTo(true)
      val first = splitter.firstComponent as StartupSkeletonLeafPanel
      val second = splitter.secondComponent as StartupSkeletonLeafPanel
      @Suppress("UseDPIAwareInsets")
      assertThat(first.insets).isEqualTo(Insets(10, 0, 0, 0))
      // a leaf without measured insets keeps one tab row free on the default side of the tabs, the top
      @Suppress("UseDPIAwareInsets")
      assertThat(second.insets).isEqualTo(Insets(JBUI.scale(editorTabRowHeight()), 0, 0, 0))
      assertThat(splitters.startupSkeletonFadeIn).isNotNull()

      splitters.finishStartupEditorRestore()
    }
  }

  @Test
  fun `the restore keeps the splitter of the skeleton and replaces each leaf with a window`(): Unit = timeoutRunBlocking {
    val splitters = managerFixture.get().mainSplitters
    val saved = splitState(leftInsets = null)
    val splitter = withContext(Dispatchers.EDT) {
      splitters.showStartupSkeleton(saved)
      splitters.components.filterIsInstance<Splitter>().single()
    }

    splitters.createTestEditors(saved.state)

    withContext(Dispatchers.EDT) {
      assertThat(splitters.components.filterIsInstance<Splitter>().single()).isSameAs(splitter)
      assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
      assertThat(splitters.windows().count()).isEqualTo(2)
      assertThat(splitters.startupSkeletonFadeIn).isNull()
    }
  }

  @Test
  fun `an empty leaf of a split leaves the editor area with its window`(): Unit = timeoutRunBlocking {
    val splitters = managerFixture.get().mainSplitters
    resolveFiles(left)
    val saved = SavedState("""
      <component>
        <splitter split-orientation="horizontal" split-proportion="0.5">
          <split-first><leaf>${fileElement(left)}</leaf></split-first>
          <split-second><leaf /></split-second>
        </splitter>
      </component>
    """.trimIndent())
    withContext(Dispatchers.EDT) {
      splitters.showStartupSkeleton(saved)
      assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).hasSize(2)
    }

    splitters.createTestEditors(saved.state)

    withContext(Dispatchers.EDT) {
      assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
      assertThat(splitters.windows().count()).isEqualTo(1)
    }
  }

  @Test
  fun `the end of a restore without windows takes the skeleton away`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = managerFixture.get().mainSplitters
    splitters.showStartupSkeleton(leafState(left))
    assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).hasSize(1)

    splitters.finishStartupEditorRestore()

    assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
    assertThat(splitters.startupSkeletonFadeIn).isNull()
  }

  @Test
  fun `the end of a restore without windows takes a split skeleton away`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = managerFixture.get().mainSplitters
    splitters.showStartupSkeleton(nestedSplitState())
    assertThat(UIUtil.findComponentsOfType(splitters, Splitter::class.java)).hasSize(2)

    splitters.finishStartupEditorRestore()

    assertThat(UIUtil.findComponentsOfType(splitters, Splitter::class.java)).isEmpty()
    assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
    assertThat(splitters.startupSkeletonFadeIn).isNull()
  }

  @Test
  fun `the restore of another state takes the skeleton away`(): Unit = timeoutRunBlocking {
    val splitters = managerFixture.get().mainSplitters
    val skeletonSplitter = withContext(Dispatchers.EDT) {
      splitters.showStartupSkeleton(splitState(leftInsets = null))
      splitters.components.filterIsInstance<Splitter>().single()
    }

    splitters.createTestEditors(splitState(leftInsets = null).state)

    withContext(Dispatchers.EDT) {
      assertThat(splitters.components.filterIsInstance<Splitter>().single()).isNotSameAs(skeletonSplitter)
      assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
      assertThat(splitters.windows().count()).isEqualTo(2)
    }
  }

  @Test
  fun `the restore after the editor area was cleared builds its own splitter`(): Unit = timeoutRunBlocking {
    val splitters = managerFixture.get().mainSplitters
    val saved = splitState(leftInsets = null)
    val skeletonSplitter = withContext(Dispatchers.EDT) {
      splitters.showStartupSkeleton(saved)
      val splitter = splitters.components.filterIsInstance<Splitter>().single()
      splitters.clear()
      splitter
    }

    splitters.createTestEditors(saved.state)

    withContext(Dispatchers.EDT) {
      assertThat(splitters.components.filterIsInstance<Splitter>().single()).isNotSameAs(skeletonSplitter)
      assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
      assertThat(splitters.windows().count()).isEqualTo(2)
    }
  }

  @Test
  fun `the editor area writes the saved state while the skeleton shows`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = managerFixture.get().mainSplitters
    val saved = splitState(leftInsets = "10.00,0.00,0.00,0.00")
    splitters.showStartupSkeleton(saved)

    val written = Element("state")
    splitters.writeExternal(written)

    assertThat(written.children).hasSize(1)
    assertThat(JDOMUtil.areElementsEqual(written.children.single(), saved.element.getChild("splitter"))).isTrue()

    splitters.finishStartupEditorRestore()
  }

  @Test
  fun `a state without files shows no skeleton`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = managerFixture.get().mainSplitters
    splitters.showStartupSkeleton(SavedState("<component><leaf /></component>"))
    assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
    assertThat(splitters.startupSkeletonFadeIn).isNull()
  }

  @Test
  fun `a closed startup UI gate shows no skeleton`(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val splitters = managerFixture.get().mainSplitters
    StartupUiGate.arm()
    try {
      splitters.showStartupSkeleton(leafState(left))
    } finally {
      StartupUiGate.resetForTest()
    }
    assertThat(UIUtil.findComponentsOfType(splitters, StartupSkeletonLeafPanel::class.java)).isEmpty()
    assertThat(splitters.startupSkeletonFadeIn).isNull()
  }

  @Test
  fun `the composite insets keep their pixels at the scale that measured them`() {
    @Suppress("UseDPIAwareInsets")
    val measured = Insets(41, 0, 3, 1)
    val value = formatCompositeInsets(measured, scale = 1.25f)
    assertThat(value).isEqualTo("32.80,0.00,2.40,0.80")
    assertThat(scaleCompositeInsets(parseCompositeInsets(value)!!, scale = 1.25f)).isEqualTo(measured)
  }

  @Test
  fun `malformed composite insets give no insets`() {
    assertThat(parseCompositeInsets(null)).isNull()
    assertThat(parseCompositeInsets("1,2,3")).isNull()
    assertThat(parseCompositeInsets("1,2,x,4")).isNull()
    assertThat(parseCompositeInsets("1,2,-3,4")).isNull()
    @Suppress("UseDPIAwareInsets")
    assertThat(formatCompositeInsets(Insets(-1, 0, 0, 0), scale = 1f)).isNull()
  }

  /**
   * The saved state of the editor manager: the [element] and the [state] that the manager reads from it.
   */
  private class SavedState(xml: String) {
    val element: Element = JDOMUtil.load(xml)
    val state: EditorSplitterState = EditorSplitterState(element)
  }

  private fun EditorsSplitters.showStartupSkeleton(saved: SavedState) {
    showStartupSkeleton(state = saved.state, savedState = saved.element)
  }

  private fun splitState(leftInsets: String?): SavedState {
    resolveFiles(left, right)
    val insetsAttribute = leftInsets?.let { """ $COMPOSITE_INSETS_ATTRIBUTE="$it"""" } ?: ""
    return SavedState("""
      <component>
        <splitter split-orientation="vertical" split-proportion="0.3">
          <split-first><leaf$insetsAttribute>${fileElement(left)}</leaf></split-first>
          <split-second><leaf>${fileElement(right)}</leaf></split-second>
        </splitter>
      </component>
    """.trimIndent())
  }

  private fun nestedSplitState(): SavedState {
    resolveFiles(left, right)
    return SavedState("""
      <component>
        <splitter split-orientation="vertical" split-proportion="0.5">
          <split-first><leaf>${fileElement(left)}</leaf></split-first>
          <split-second>
            <splitter split-orientation="horizontal" split-proportion="0.5">
              <split-first><leaf>${fileElement(right)}</leaf></split-first>
              <split-second><leaf>${fileElement(left)}</leaf></split-second>
            </splitter>
          </split-second>
        </splitter>
      </component>
    """.trimIndent())
  }

  private fun leafState(file: VirtualFile): SavedState {
    return SavedState("<component><leaf>${fileElement(file)}</leaf></component>")
  }

  private fun fileElement(file: VirtualFile): String = """<file current-in-tab="true"><entry file="${file.url}" /></file>"""

  private fun resolveFiles(vararg files: VirtualFile) {
    val adapter = FileIdAdapter.getInstance()
    ApplicationManager.getApplication().replaceService(FileIdAdapter::class.java, object : FileIdAdapter by adapter {
      override fun getFile(fileEntry: FileEntry, virtualFileManager: VirtualFileManager, project: Project): VirtualFile? {
        return files.firstOrNull { it.url == fileEntry.url } ?: adapter.getFile(fileEntry, virtualFileManager, project)
      }
    }, disposable)
  }
}
