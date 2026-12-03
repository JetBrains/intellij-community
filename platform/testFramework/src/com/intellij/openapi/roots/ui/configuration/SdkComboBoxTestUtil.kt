// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ui.configuration.SdkComboBoxModel.Companion.createJdkComboBoxModel
import com.intellij.openapi.roots.ui.configuration.SdkTestUtil.assertSdk
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import com.intellij.testFramework.roots.ui.configuration.TestSdkType
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.util.function.Predicate

/**
 * The JUnit 6 replacement of [SdkComboBoxTestCase]. Use it with [SdkTestUtil].
 *
 * The JUnit 3 base ran each test on the EDT.
 * [withOpenDropdownPopup] fails off the EDT, and the combo box is a Swing component.
 * Run the sequence from [createJdkComboBox] to the last check of the combo box in one `withContext(Dispatchers.EDT)` block.
 */
@TestOnly
object SdkComboBoxTestUtil {
  /**
   * Creates a combo box of the [TestSdkType] SDKs. Its SDK model is disposed with [parentDisposable].
   */
  @JvmStatic
  fun createJdkComboBox(project: Project, parentDisposable: Disposable): SdkComboBox {
    val sdksModel = TestProjectSdksModel()
    sdksModel.reset(project)
    Disposer.register(parentDisposable, sdksModel)
    val model = createJdkComboBoxModel(project, sdksModel, Predicate { it is TestSdkType })
    return SdkComboBox(model)
  }

  class ComboBoxChecker(val comboBox: SdkComboBox) :
    CollectionChecker<SdkListItem>(comboBox.itemSequence.iterator(), comboBox.dumpToString()) {

    inline fun <reified I : SdkListItem> item(
      isSelected: Boolean = false,
      noinline assertItem: SdkComboBox.(I) -> Unit = {}
    ): ComboBoxChecker {
      element<I> {
        assertSelection(comboBox, it, isSelected)
        comboBox.assertItem(it)
      }
      return this
    }

    fun assertSelection(comboBox: SdkComboBox, elementToCheck: SdkListItem, mustBeSelected: Boolean) {
      if (mustBeSelected) {
        val message = "'${comboBox.dumpToString(elementToCheck)}' must be selected"
        assertTrue(comboBox.selectedItem == elementToCheck, message)
      }
      else {
        val message = "'${comboBox.dumpToString(elementToCheck)}' must not be selected"
        assertFalse(comboBox.selectedItem == elementToCheck, message)
      }
    }
  }

  open class CollectionChecker<T : Any>(val iterator: Iterator<T?>, val dump: String) {

    inline fun <reified I : T> element(noinline assertItem: (I) -> Unit = {}): CollectionChecker<T> {
      assertTrue(iterator.hasNext(), dump)
      val element = iterator.next()
      val item = assertIsInstance<I>(dump, element)
      withMessageIfException { assertItem(item) }
      return this
    }

    fun nothing() {
      assertFalse(iterator.hasNext(), dump)
    }

    fun <R> withMessageIfException(action: () -> R): R {
      try {
        return action()
      }
      catch (ex: Throwable) {
        System.err.println("${ex::class.java.name}: $dump")
        throw ex
      }
    }
  }

  /**
   * Works in team with:
   *  [SdkConfigurationUtil.selectSdkHome(SdkType, Component, Consumer<in String>)],
   *  [SdkComboBox.touchAddAction]
   */
  class TestProjectSdksModel : ProjectSdksModel(), Disposable {
    override fun addSdk(type: SdkType, home: String, callback: com.intellij.util.Consumer<in Sdk>?) {
      if (home == "canary-home") {
        val sdk = TestSdkGenerator.createNextSdk()
        setupSdk(sdk, callback)
      }
      else {
        super.addSdk(type, home, callback)
      }
    }

    private fun setupSdk(newJdk: Sdk, callback: com.intellij.util.Consumer<in Sdk>?) {
      val sdkType = newJdk.sdkType as SdkType
      if (!sdkType.setupSdkPaths(newJdk, this)) return
      doAdd(newJdk, callback)
    }

    override fun reset(project: Project?) {
      disposeEditableSdks()
      super.reset(project)
    }

    override fun dispose() = disposeEditableSdks()

    private fun disposeEditableSdks() {
      for (editable in projectSdks.values) {
        if (editable is Disposable) {
          Disposer.dispose(editable)
        }
      }
    }
  }

  @JvmStatic
  fun assertSdkItem(expected: Sdk, item: SdkListItem.SdkItem) {
    assertSdk(expected, item.sdk)
  }

  @JvmStatic
  fun assertActionItem(role: SdkListItem.ActionRole, typeId: SdkType, item: SdkListItem.ActionItem) {
    assertEquals(role, item.role)
    assertEquals(typeId, item.action.sdkType)
  }

  inline fun <reified I : SdkListItem> assertComboBoxSelection(comboBox: SdkComboBox, expectedSdk: Sdk?) {
    assertEquals(expectedSdk, comboBox.getSelectedSdk(), comboBox.dumpToString())
    assertIsInstance<I>(comboBox.dumpToString(), comboBox.getSelectedItem())
  }

  @JvmStatic
  fun assertComboBoxContent(comboBox: SdkComboBox): ComboBoxChecker = ComboBoxChecker(comboBox)

  @JvmStatic
  fun assertCollectionContent(collection: Collection<*>): CollectionChecker<Any> = CollectionChecker(collection.iterator(), collection.toString())

  inline fun <reified T> assertIsInstance(message: String, o: Any?): T {
    requireNotNull(o) { message }
    assertTrue(o is T, "Expected instance of: ${T::class.java.name} actual: ${o::class.java.name}, $message")
    return o as T
  }

  fun SdkComboBox.getProjectSdk(): Sdk? = model.sdksModel.projectSdk?.let { TestSdkGenerator.findTestSdk(it) }

  val SdkComboBox.itemSequence: Sequence<SdkListItem?>
    get() = sequence {
      val model = getModel()
      for (i in 0 until model.getSize()) {
        yield(model.getElementAt(i))
      }
    }

  /**
   * Selects the download action. Returns the SDK that [com.intellij.testFramework.roots.ui.configuration.TestSdkDownloader] created.
   */
  fun SdkComboBox.touchDownloadAction(): Sdk {
    selectedItem = itemSequence
      .filterIsInstance<SdkListItem.ActionItem>()
      .first { it.role == SdkListItem.ActionRole.DOWNLOAD }
    return TestSdkGenerator.getCurrentSdk()
  }

  /**
   * Selects the add action with a registered canary SDK. Returns the SDK that [TestProjectSdksModel] created.
   */
  fun SdkComboBox.touchAddAction(): Sdk {
    val canarySdk: Sdk = ProjectJdkTable.getInstance().createSdk("canary", TestSdkType)
    val sdkModificator = canarySdk.sdkModificator
    sdkModificator.homePath = "canary-home"
    sdkModificator.versionString = "canary-version"
    ApplicationManager.getApplication().runWriteAction { sdkModificator.commitChanges() }

    invokeAndWaitIfNeeded {
      runWriteAction {
        val projectSdkTable = ProjectJdkTable.getInstance()
        projectSdkTable.addJdk(canarySdk)
        try {
          selectedItem = itemSequence
            .filterIsInstance<SdkListItem.ActionItem>()
            .first { it.role == SdkListItem.ActionRole.ADD }
        }
        finally {
          projectSdkTable.removeJdk(canarySdk)
        }
      }
    }
    return TestSdkGenerator.getCurrentSdk()
  }

  /**
   * Fires the popup event that reloads the actions and the detected items. Call it on the EDT.
   */
  fun SdkComboBox.withOpenDropdownPopup(): SdkComboBox {
    firePopupMenuWillBecomeVisible()
    return this
  }

  fun SdkComboBox.dumpToString(): String {
    val elements = itemSequence.joinToString { (if (selectedItem == it) "* " else "") + dumpToString(it) }
    return "ComboBox { $elements }"
  }

  fun SdkComboBox.dumpToString(element: SdkListItem?): String {
    return when (element) {
      is SdkListItem.NoneSdkItem -> "[none]"
      is SdkListItem.ProjectSdkItem -> "[project] ${getProjectSdk()?.name}"
      is SdkListItem.InvalidSdkItem -> "[invalid] ${element.sdkName}"
      is SdkListItem.SdkReferenceItem -> "[reference] ${element.name}"
      is SdkListItem.SdkItem -> "[sdk] ${element.sdk.name}"
      is SdkListItem.SuggestedItem -> "[suggested] ${element.homePath}"
      is SdkListItem.ActionItem -> "[action] ${element.role} ${element.action.sdkType.name}"
      is SdkListItem.GroupItem -> "[group] {${element.subItems.joinToString { dumpToString(it) }}}"
      null -> "null"
      else -> element::class.java.name
    }
  }
}
