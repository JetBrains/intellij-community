// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.uast.testFramework.env

import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.io.File
import java.nio.file.Path
import kotlin.system.measureTimeMillis

private val LOG = Logger.getInstance("#com.intellij.platform.uast.testFramework.env.LargeProjectFixture")

/**
 * Opens the project at [projectPath] for one test, as `com.intellij.codeInsight.LargeProjectPerformanceTest` does.
 * The fixture adds two JDKs of the internal JDK home, adds [projectLibraries] to the project, and enables the inspections.
 * It waits for the VCS initialization and the change list refresh.
 * A project with a Kotlin facet needs Kotlin in [projectLibraries].
 */
@TestOnly
fun largeProjectFixture(
  projectPath: () -> Path,
  projectLibraries: List<Pair<String, List<File>>> = emptyList(),
): TestFixture<Project> = testFixture("largeProjectFixture") {
  val jdkDisposable = Disposer.newDisposable("largeProjectFixture JDKs")
  runWriteActionAndWait {
    // should we replace this with mock-JDK1.8 ?
    val j8 = JavaSdk.getInstance().createJdk(
      "1.8",
      JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk.homePath!!, false)
    ProjectJdkTable.getInstance().addJdk(j8, jdkDisposable)

    val internal = JavaSdk.getInstance().createJdk(
      "IDEA jdk",
      JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk.homePath!!, false)
    ProjectJdkTable.getInstance().addJdk(internal, jdkDisposable)
  }
  InspectionProfileImpl.INIT_INSPECTIONS = true

  val project: Project
  val projectOpenTime = measureTimeMillis {
    project = ProjectManagerEx.getInstanceEx().openProject(projectPath(), OpenProjectTask())!!

    runWriteActionAndWait {
      val tableModel = LibraryTablesRegistrar.getInstance().getLibraryTable(project).modifiableModel
      try {
        for ((libName, libRoots) in projectLibraries) {
          val libModel = tableModel.createLibrary(libName, null).modifiableModel
          try {
            for (libRoot in libRoots) {
              libModel.addRoot(VfsUtil.getUrlForLibraryRoot(libRoot), OrderRootType.CLASSES)
            }
          }
          finally {
            libModel.commit()
          }
        }
      }
      finally {
        tableModel.commit()
      }
    }

    ApplicationManager.getApplication().invokeAndWait {
      // empty - the project opens not in EDT, so, invokeAndWait just forces
      // processing of all events that were queued during project opening
    }

    (ProjectLevelVcsManager.getInstance(project) as ProjectLevelVcsManagerImpl).waitForInitialized()
    (ChangeListManager.getInstance(project) as ChangeListManagerImpl).waitUntilRefreshed()
  }
  LOG.warn("Project has been opened successfully in $projectOpenTime ms")

  initialized(project) {
    ApplicationManager.getApplication().invokeAndWait {
      ProjectManager.getInstance().closeAndDispose(project)
      Disposer.dispose(jdkDisposable)
    }
    InspectionProfileImpl.INIT_INSPECTIONS = false
  }
}
