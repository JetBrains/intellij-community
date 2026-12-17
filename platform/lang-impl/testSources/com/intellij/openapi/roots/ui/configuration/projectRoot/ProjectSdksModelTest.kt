// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.projectRoot

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.ProjectBundle
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel.downloadSdk
import com.intellij.openapi.util.Disposer
import com.intellij.platform.workspace.jps.entities.SdkEntity
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.ui.UIUtil
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.legacyBridge.sdk.SdkBridgeImpl.Companion.findSdkEntity
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.io.path.absolute
import kotlin.io.path.createTempDirectory

@TestApplication
class ProjectSdksModelTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  private val model = ProjectSdksModel()
  private val sdkType = SimpleJavaSdkType()

  private lateinit var testRootDisposable: Disposable
  private val suppressedExceptions = mutableListOf<Throwable>()

  @BeforeEach
  fun setUp() {
    testRootDisposable = Disposer.newDisposable()
  }

  @AfterEach
  fun tearDown() {
    if (::testRootDisposable.isInitialized) {
      timeoutRunBlocking(context = Dispatchers.EDT) {
        Disposer.dispose(testRootDisposable)
      }
    }
    val first = suppressedExceptions.firstOrNull() ?: return
    suppressedExceptions.drop(1).forEach { first.addSuppressed(it) }
    throw first
  }

  @Test
  fun testAddedSdkIsClonedModifiable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = model.createSdk(sdkType, "testJdskd123", "mock")
    model.addSdk(sdk)

    //we fix current behaviour of the code - the added Sdk is cloned
    //to be edited

    assertNotSame(sdk, model.findSdk(sdk.name))
    assertFalse(model.projectSdks.values.contains(sdk))
    assertTrue(model.projectSdks.keys.contains(sdk))
  }

  @Test
  fun testEditableSdkIsAddedToJdkTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val sdk = model.createSdk(sdkType, "testJdskd123", "mock")
    model.addSdk(sdk)
    model.apply()

    Disposer.register(testRootDisposable, Disposable { runWriteAction { ProjectJdkTable.getInstance(project).removeJdk(sdk) } })

    val foundSdk = ProjectJdkTable.getInstance(project).allJdks.find { it.name == sdk.name }

    //we assume that the added Sdk is added to the ProjectJdkTable
    assertNotNull(foundSdk)
    assertSame(foundSdk, sdk)

    val sdkModificator = sdk.sdkModificator
    sdkModificator.name = "newName"
    ApplicationManager.getApplication().runWriteAction {
      sdkModificator.commitChanges()
    }

    model.apply()

    val foundSdk2 = ProjectJdkTable.getInstance(project).allJdks.find { it.name == sdk.name }
    assertNotNull(foundSdk2)

    //the ProjectJdkTable should keep the same element as it was
    assertSame(foundSdk2, sdk)
  }

  @Test
  fun testUnchangedSdkIsNotUpdated(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val jdkTable = ProjectJdkTable.getInstance(project)
    val sdk = model.createSdk(sdkType, "unchangedSdk123", "mock")
    runWriteAction { jdkTable.addJdk(sdk) }
    Disposer.register(testRootDisposable, Disposable { runWriteAction { jdkTable.removeJdk(sdk) } })

    model.reset(project)
    val original = jdkTable.allJdks.single { it.name == sdk.name }
    val editable = model.projectSdks[original]!!
    var rootSetChanged = false
    original.rootProvider.addRootSetChangedListener({ rootSetChanged = true }, testRootDisposable)

    model.apply()

    assertFalse(rootSetChanged)

    val sdkModificator = editable.sdkModificator
    sdkModificator.name = "updatedSdk123"
    runWriteAction { sdkModificator.commitChanges() }

    model.apply()

    assertTrue(rootSetChanged)
    assertEquals("updatedSdk123", original.name)
  }

  @Test
  @TestFor(issues = ["IJPL-265065", "IJPL-262507"])
  fun testSdkWithOtherBridgeNameIsUpdated(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val jdkTable = ProjectJdkTable.getInstance(project)
    val sdk = model.createSdk(sdkType, "entityName123", "mock")
    runWriteAction { jdkTable.addJdk(sdk) }
    Disposer.register(testRootDisposable, Disposable { runWriteAction { jdkTable.removeJdk(sdk) } })

    val sdkModificator = sdk.sdkModificator
    sdkModificator.name = "bridgeName123"
    val loggedError = LoggedErrorProcessor.executeAndReturnLoggedError { sdkModificator.applyChangesWithoutWriteAction() }
    assertThat(loggedError).hasMessageContaining("is registered in the SDK table")
    assertEquals("entityName123", findSdkEntity(sdk).name)

    model.reset(project)
    model.apply()

    assertEquals("bridgeName123", sdk.name)
    assertEquals("bridgeName123", findSdkEntity(sdk).name)
  }

  @Test
  @TestFor(issues = ["IJPL-265065"])
  fun testModelStaysModifiedAfterRefusedApply(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val jdkTable = ProjectJdkTable.getInstance(project)
    val first = model.createSdk(sdkType, "firstSdk123", "mock")
    val second = model.createSdk(sdkType, "secondSdk123", "mock")
    runWriteAction {
      jdkTable.addJdk(first)
      jdkTable.addJdk(second)
    }
    Disposer.register(testRootDisposable, Disposable {
      runWriteAction {
        jdkTable.removeJdk(first)
        jdkTable.removeJdk(second)
      }
    })

    model.reset(project)
    val sdkModificator = model.projectSdks.getValue(second).sdkModificator
    sdkModificator.name = "firstSdk123"
    runWriteAction { sdkModificator.commitChanges() }
    assertFalse(model.isModified)

    val exception = assertThrows<ConfigurationException> { model.apply() }

    assertEquals(ProjectBundle.message("sdk.list.unique.name.required.error"), exception.message)
    assertTrue(model.isModified)
  }

  private fun findSdkEntity(sdk: Sdk): SdkEntity {
    return GlobalWorkspaceModel.getInstancesBlocking().firstNotNullOf { it.currentSnapshot.findSdkEntity(sdk) }
  }

  private fun doDownloadTest(action: DownloadSdkTest.() -> Unit) {
    val test = DownloadSdkTest()
    test.action()
  }

  private inner class DownloadSdkTest {
    val type = SimpleJavaSdkType.getInstance()
    val plannedDir = createTempDirectory("planned-dir-").absolute()
    val sdkName = "test-name"

    fun task(action: () -> Unit) {
      runCatching(action).exceptionOrNull()?.let { synchronized(suppressedExceptions) { suppressedExceptions.add(it) } }
    }

    init {
      Disposer.register(testRootDisposable, Disposable {
        runWriteAction {
          val jdkTable = ProjectJdkTable.getInstance(project)
          jdkTable.allJdks.filter { it.name == sdkName }.forEach { jdkTable.removeJdk(it) }
        }
      })
    }

    fun doDownload(onSdk: (Sdk) -> Unit = {},
                   actualDownload: (ProgressIndicator) -> Unit) {
      val isDownloadCompleted = CountDownLatch(1)

      val incompleteSdk = model.createIncompleteSdk(type, MyDownloadTask(
        homeDir = plannedDir,
        sdkName = sdkName,
        onDownload = { indicator ->
          ThreadingAssertions.assertBackgroundThread()
          actualDownload(indicator)
        }
      ))
      onSdk(incompleteSdk)
      downloadSdk(project, incompleteSdk)

      // wait for background download completion
      assertTrue(SdkDownloadTracker.getInstance().tryRegisterDownloadingListener(
                   incompleteSdk, testRootDisposable, null) { isDownloadCompleted.countDown() },
                 "The download is expected to be running for $incompleteSdk")

      PlatformTestUtil.waitWithEventsDispatching("The SDK download is not completed", { isDownloadCompleted.count == 0L }, 60)
      UIUtil.dispatchAllInvocationEvents()
    }
  }

  @Test
  @TestFor(issues = ["IDEA-229737"])
  fun testCancelDownloadingTaskBeforeCommit(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doDownloadTest {
      doDownload { indicator ->
        task {
          //the callback is expected to be called here
          assertThat(model.sdks).withFailMessage("SDK should be added to the model").anyMatch { it.name == sdkName }
        }

        //cancel it
        indicator.cancel()
        indicator.checkCanceled()
      }
      assertThat(model.sdks).withFailMessage("SDK should NOT added to the model after cancellation").noneMatch { it.name == sdkName }
    }
  }

  @Test
  @TestFor(issues = ["IDEA-229737"])
  fun testCrashDownloadingTaskBeforeCommit(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doDownloadTest {
      try {
        doDownload {
          task {
            //the callback is expected to be called here
            assertThat(model.sdks).withFailMessage("SDK should be added to the model").anyMatch { it.name == sdkName }
          }

          throw IOException("Download task has to fail")
        }
      }
      catch (t: Throwable) {
        //we do not care if an exception is thrown here
      }
      UIUtil.dispatchAllInvocationEvents()
      assertThat(model.sdks).withFailMessage("SDK should NOT added to the model after cancellation").noneMatch { it.name == sdkName }
    }
  }

  @Test
  @TestFor(issues = ["IDEA-229737"])
  fun testCancelDownloadingTaskAfterCommitInJdkTable(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    doDownloadTest {
      doDownload { indicator ->
        //the callback is expected to be called here
        assertThat(model.sdks).withFailMessage("SDK should be added to the model").anyMatch { it.name == sdkName }

        task {
          invokeAndWaitIfNeeded {
            model.apply()
          }

          runReadAction {
            assertThat(ProjectJdkTable.getInstance(project).allJdks).withFailMessage(
              "Downloading SDK should be visible").anyMatch { it.name == sdkName }
          }
        }

        //cancel it
        indicator.cancel()
        indicator.checkCanceled()
      }

      assertThat(model.sdks).withFailMessage("SDK should NOT added to the model after cancellation").noneMatch { it.name == sdkName }
      assertThat(ProjectJdkTable.getInstance(project).allJdks).withFailMessage(
        "Downloading SDK should NOT be visible").noneMatch { it.name == sdkName }
    }
  }
}
