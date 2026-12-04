// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.projectRoot

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SimpleJavaSdkType
import com.intellij.openapi.roots.ui.configuration.projectRoot.ProjectSdksModel.downloadSdk
import com.intellij.testFramework.LightPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.ui.UIUtil
import org.junit.Assert
import java.io.IOException
import java.util.concurrent.CountDownLatch
import kotlin.io.path.absolute
import kotlin.io.path.createTempDirectory

class ProjectSdksModelTest : LightPlatformTestCase() {
  private val model = ProjectSdksModel()
  private val sdkType = SimpleJavaSdkType()

  fun testAddedSdkIsClonedModifiable() {
    val sdk = model.createSdk(sdkType, "testJdskd123", "mock")
    model.addSdk(sdk)

    //we fix current behaviour of the code - the added Sdk is cloned
    //to be edited

    Assert.assertNotSame(sdk, model.findSdk(sdk.name))
    Assert.assertFalse(model.projectSdks.values.contains(sdk))
    Assert.assertTrue(model.projectSdks.keys.contains(sdk))
  }

  fun testEditableSdkIsAddedToJdkTable() {
    val sdk = model.createSdk(sdkType, "testJdskd123", "mock")
    model.addSdk(sdk)
    model.apply()

    disposeOnTearDown(Disposable { runWriteAction { ProjectJdkTable.getInstance(project).removeJdk(sdk) } })

    val foundSdk = ProjectJdkTable.getInstance(project).allJdks.find { it.name == sdk.name }

    //we assume that the added Sdk is added to the ProjectJdkTable
    Assert.assertNotNull(foundSdk)
    Assert.assertSame(foundSdk, sdk)

    val sdkModificator = sdk.sdkModificator
    sdkModificator.name = "newName"
    ApplicationManager.getApplication().runWriteAction {
      sdkModificator.commitChanges()
    }

    model.apply()

    val foundSdk2 = ProjectJdkTable.getInstance(project).allJdks.find { it.name == sdk.name }
    Assert.assertNotNull(foundSdk2)

    //the ProjectJdkTable should keep the same element as it was
    Assert.assertSame(foundSdk2, sdk)
  }

  fun testUnchangedSdkIsNotUpdated() {
    val jdkTable = ProjectJdkTable.getInstance(project)
    val sdk = model.createSdk(sdkType, "unchangedSdk123", "mock")
    runWriteAction { jdkTable.addJdk(sdk) }
    disposeOnTearDown(Disposable { runWriteAction { jdkTable.removeJdk(sdk) } })

    model.reset(project)
    val original = jdkTable.allJdks.single { it.name == sdk.name }
    val editable = model.projectSdks[original]!!
    var rootSetChanged = false
    original.rootProvider.addRootSetChangedListener({ rootSetChanged = true }, testRootDisposable)

    model.apply()

    Assert.assertFalse(rootSetChanged)

    val sdkModificator = editable.sdkModificator
    sdkModificator.name = "updatedSdk123"
    runWriteAction { sdkModificator.commitChanges() }

    model.apply()

    Assert.assertTrue(rootSetChanged)
    Assert.assertEquals("updatedSdk123", original.name)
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
      runCatching(action).exceptionOrNull()?.let { addSuppressedException(it) }
    }

    init {
      disposeOnTearDown(Disposable {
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
      Assert.assertTrue("The download is expected to be running for $incompleteSdk",
                        SdkDownloadTracker.getInstance().tryRegisterDownloadingListener(
                          incompleteSdk, testRootDisposable, null) { isDownloadCompleted.countDown() })

      PlatformTestUtil.waitWithEventsDispatching("The SDK download is not completed", { isDownloadCompleted.count == 0L }, 60)
      UIUtil.dispatchAllInvocationEvents()
    }
  }

  @TestFor(issues = ["IDEA-229737"])
  fun testCancelDownloadingTaskBeforeCommit() = doDownloadTest {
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

  @TestFor(issues = ["IDEA-229737"])
  fun testCrashDownloadingTaskBeforeCommit() = doDownloadTest {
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

  @TestFor(issues = ["IDEA-229737"])
  fun testCancelDownloadingTaskAfterCommitInJdkTable() = doDownloadTest {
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
