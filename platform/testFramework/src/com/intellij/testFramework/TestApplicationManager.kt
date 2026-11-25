// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import _LastInSuiteTest
import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.AutoPopupController
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.execution.process.ProcessIOExecutorService
import com.intellij.ide.AppLifecycleListener
import com.intellij.ide.DataManager
import com.intellij.ide.GeneratedSourceFileChangeTracker
import com.intellij.ide.GeneratedSourceFileChangeTrackerImpl
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.ide.startup.impl.StartupManagerImpl
import com.intellij.ide.structureView.StructureViewFactory
import com.intellij.ide.structureView.StructureViewFactoryEx
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.application.Application
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.impl.ApplicationImpl
import com.intellij.openapi.application.impl.TestOnlyThreading
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.impl.UndoManagerImpl
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.history.EditorHistoryManager
import com.intellij.openapi.fileEditor.impl.FileDocumentManagerImpl
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.project.impl.ProjectManagerImpl
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.ShutDownTracker
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.templateLanguages.TemplateDataLanguageMappings
import com.intellij.testFramework.common.MockitoThreadLocalCleanup
import com.intellij.testFramework.common.TheAiSlopToPerformMockKThreadLocalCleanup
import com.intellij.testFramework.common.assertDisposerEmpty
import com.intellij.testFramework.common.assertNonDefaultProjectsAreNotLeaked
import com.intellij.testFramework.common.cleanApplicationStateCatching
import com.intellij.testFramework.common.disposeTestApplication
import com.intellij.testFramework.common.initTestApplication
import com.intellij.testFramework.common.initializeTestEnvironment
import com.intellij.testFramework.common.isApplicationInitialized
import com.intellij.testFramework.common.reduceAndThrow
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.runAllCatching
import com.intellij.testFramework.common.testWorkspaceModelLeakOnApplicationTeardown
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.AppScheduledExecutorService
import com.intellij.util.ref.GCUtil
import com.intellij.util.ref.IgnoredTraverseEntry
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import com.intellij.workspaceModel.ide.impl.legacyBridge.module.roots.ModuleRootComponentBridge
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.TimeUnit

class TestApplicationManager private constructor() {
  companion object {
    init {
      initializeTestEnvironment()
    }

    private val ourInstance = TestApplicationManager()

    private val dataManager: HeadlessDataManager
      get() = DataManager.getInstance() as HeadlessDataManager

    @JvmStatic
    fun getInstance(): TestApplicationManager {
      initTestApplication().getOrThrow()
      return ourInstance
    }

    @JvmStatic
    fun getInstanceIfCreated(): TestApplicationManager? {
      if (isApplicationInitialized) {
        return ourInstance
      }
      else {
        return null
      }
    }

    private var testCounter = 0

    @ApiStatus.Internal
    @TestOnly
    @JvmStatic
    fun tearDownProjectAndApp(project: Project) {
      if (project.isDisposed) {
        return
      }

      val app = ApplicationManager.getApplication()
      invokeAndWaitIfNeeded {
        runAll(
          { cleanUpProjectForNextTest(project) },
          { LightPlatformTestCase.checkAssertions() },
          {
            // reset the data provider before disposing the project to ensure that the disposed project is not accessed
            getInstanceIfCreated()?.setDataProvider(null)
          },
          { WriteIntentReadAction.run { ProjectManagerEx.getInstanceEx().forceCloseProject(project) } },
          { app.cleanApplicationStateCatching()?.let { throw it } }
        )
      }
    }

    /**
     * Prepares the open [project] for the next test, as [tearDownProjectAndApp] does, but does not close the project.
     *
     * It drops the temporary code style, the postponed formatting, the lookup, the editors, the uncommitted documents,
     * the undo history, and the PSI caches.
     * It does not check the logged errors and does not clean the application state. A JUnit 5 test does both with its extensions.
     * Call it from any thread. The work runs on the EDT.
     */
    @ApiStatus.Internal
    @TestOnly
    @JvmStatic
    fun cleanUpProjectForNextTest(project: Project) {
      if (project.isDisposed) {
        return
      }

      val isLightProject = ProjectManagerImpl.isLight(project)
      val app = ApplicationManager.getApplication()

      invokeAndWaitIfNeeded {
        runAll(
          {
            if (isLightProject) {
              project.serviceIfCreated<AutoPopupController>()?.cancelAllRequests()
            }
          },
          { CodeStyle.dropTemporarySettings(project) },
          { WriteIntentReadAction.runThrowable<Nothing?> { UsefulTestCase.doPostponedFormatting(project) } },
          { LookupManager.hideActiveLookup(project) },
          {
            if (isLightProject) {
              (project.serviceIfCreated<StartupManager>() as StartupManagerImpl?)?.prepareForNextTest()
            }
          },
          {
            if (isLightProject) {
              LightPlatformTestCase.tearDownSourceRoot(project)
            }
          },
          {
            // close before prepareForNextTest clears document/file mapping
            FileEditorManagerEx.getInstanceExIfCreated(project)?.closeAllFiles()
          },
          {
            app.runWriteIntentReadAction<Unit, Nothing?> {
              WriteCommandAction.runWriteCommandAction(project) {
                val fileDocumentManager = app.serviceIfCreated<FileDocumentManager, FileDocumentManagerImpl>()
                fileDocumentManager?.prepareForNextTest()
              }
            }
          },
          { project.serviceIfCreated<EditorHistoryManager>()?.removeAllFiles() },
          {
            if (project.serviceIfCreated<PsiManager>()?.isDisposed == true) {
              throw IllegalStateException("PsiManager must be not disposed")
            }
          },
          { LightPlatformTestCase.clearUncommittedDocuments(project) },
          { app.runWriteIntentReadAction<Unit, Nothing?> { (UndoManager.getInstance(project) as UndoManagerImpl).dropHistoryInTests() } },
          { project.serviceIfCreated<TemplateDataLanguageMappings>()?.cleanupForNextTest() },
          { (project.serviceIfCreated<PsiManager>() as PsiManagerEx?)?.cleanupForNextTest() },
          { (project.serviceIfCreated<StructureViewFactory>() as StructureViewFactoryEx?)?.cleanupForNextTest() },
          { waitForProjectLeakingThreads(project) },
          { dropModuleRootCaches(project) },
          {
            if (testCounter++ % 100 == 0) {
              // Some tests are written in Groovy, and running all of them may result in some 40 MiB of memory wasted on bean data,
              // so let's clear the cache occasionally to ensure it doesn't grow too big.
              GCUtil.clearBeanInfoCache()
            }
          }
        )
      }
    }

    private inline fun <reified T : Any, reified TI : Any> Application.serviceIfCreated(): TI? {
      return this.getServiceIfCreated(T::class.java) as? TI
    }

    private fun dropModuleRootCaches(project: Project) {
      WriteAction.runAndWait<RuntimeException> {
        for (module in ModuleManager.getInstance(project).modules) {
          (ModuleRootManager.getInstance(module) as ModuleRootComponentBridge).dropCaches()
        }
      }
    }

    /**
     * Call this method after the test to check whether project instances leak.
     * This is done automatically on CI inside [_LastInSuiteTest.testProjectLeak].
     * However, you may want to add this check to a particular test to make sure 
     * whether it causes the leak or not.
     */
    @JvmStatic
    fun testProjectLeak() {
      @Suppress("SpellCheckingInspection")
      if (java.lang.Boolean.getBoolean("idea.test.guimode")) {
        val application = ApplicationManager.getApplication()
        application.invokeAndWait {
          UIUtil.dispatchAllInvocationEvents()
          application.exit(true, true, false)
        }
        ShutDownTracker.getInstance().waitFor(100, TimeUnit.SECONDS)
        return
      }
      // MockK 1.14.5 leaks Project instances via `spyk(projectService)` — a self-referential
      // WeakMockHandlersMap cycle (see MockK #596/#1013). Clear MockK's per-thread recorder + the
      // ProxyMaker.handlers map once here, right before the leak scan, so LeakHunter cannot follow
      // this chain to a disposed `ProjectImpl`. Per-test cleanup breaks unrelated MockK-using tests
      // that recreate mocks between tests; suite-level cleanup is safe.
      TheAiSlopToPerformMockKThreadLocalCleanup.clearMockKCallRecorder()
      MockitoThreadLocalCleanup.clearMockitoState()
      disposeApplicationAndCheckForLeaks()
    }

    /**
     * Disposes the application (it also stops some application-related threads) and checks for project leaks.
     */
    @JvmStatic
    fun disposeApplicationAndCheckForLeaks() {
      disposeApplicationAndCheckForLeaks(emptyList())
    }

    @JvmStatic
    fun disposeApplicationAndCheckForLeaks(ignoredTraverseEntries : List<IgnoredTraverseEntry>) {
      val edtThrowable = runInEdtAndGet {
        runAllCatching(
          { LeakHunter.cleanupAllProjects() },
          { PlatformTestUtil.dispatchAllEventsInIdeEventQueue() },
          {
            println((AppExecutorUtil.getAppScheduledExecutorService() as AppScheduledExecutorService).statistics())
            println("ProcessIOExecutorService threads created: ${(ProcessIOExecutorService.INSTANCE as ProcessIOExecutorService).threadCounter}")
          },
          {
            val app = ApplicationManager.getApplication() as? ApplicationImpl
            app?.messageBus?.syncPublisher(AppLifecycleListener.TOPIC)?.appWillBeClosed(false)
          },
          { UsefulTestCase.waitForAppLeakingThreads(10, TimeUnit.SECONDS) },
          { testWorkspaceModelLeakOnApplicationTeardown() },
          {
            if (ApplicationManager.getApplication() != null) {
              assertNonDefaultProjectsAreNotLeaked(ignoredTraverseEntries)
            }
          },
          { getInstanceIfCreated()?.dispose() },
          {
            TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
              EDT.dispatchAllInvocationEvents()
            }
          },
        )
      }

      listOfNotNull(edtThrowable, runAllCatching(
        {
          assertDisposerEmpty()
        }
      )).reduceAndThrow()
    }

    @ApiStatus.Internal
    @JvmStatic
    fun waitForProjectLeakingThreads(project: Project) {
      if (project is ComponentManagerEx) {
        project.stopServicePreloading()
      }

      (project.serviceIfCreated<GeneratedSourceFileChangeTracker>() as GeneratedSourceFileChangeTrackerImpl?)
        ?.cancelAllAndWait(10, TimeUnit.SECONDS)
    }

    @ApiStatus.ScheduledForRemoval
    @Deprecated(
      message = "moved to dump.kt",
      replaceWith = ReplaceWith("com.intellij.testFramework.common.publishHeapDump(fileNamePrefix)")
    )
    @JvmStatic
    fun publishHeapDump(fileNamePrefix: String): String {
      return com.intellij.testFramework.common.publishHeapDump(fileNamePrefix)
    }
  }

  @ApiStatus.Obsolete
  @Suppress("UsagesOfObsoleteApi")
  fun setDataProvider(provider: DataProvider?) {
    dataManager.setTestDataProvider(provider)
  }

  @ApiStatus.Obsolete
  @Suppress("UsagesOfObsoleteApi")
  fun setDataProvider(provider: DataProvider?, parentDisposable: Disposable?) {
    dataManager.setTestDataProvider(provider, parentDisposable!!)
  }

  @Deprecated("See [com.intellij.openapi.actionSystem.DataContext.getData]")
  @Suppress("removal", "DEPRECATION")
  fun getData(dataId: String): Any? = dataManager.dataContext.getData(dataId)

  fun dispose() {
    disposeTestApplication()
  }
}
