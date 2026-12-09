// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.diagnostic.logger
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
import com.intellij.platform.uast.testFramework.common.PsiClassToString
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantSingleTestBase
import com.intellij.platform.uast.testFramework.common.UastMappingsAccountantTest
import com.intellij.platform.uast.testFramework.common.sourcesFromLargeProject
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import kotlin.system.measureTimeMillis

/**
 * Computes Kotlin PSI to Uast mappings over the custom large project.
 *
 * It is recommended to clone Kotlin IDE repo with Intellij under it
 * (with `git clone --depth 1`) and specify the [testProjectPath] to it.
 * Or you can run it on the very same repo you are working from,
 * but be careful -- some *.iml files may then be updated, revert them.
 */
@TestApplication
@Disabled("Very laborious task, should be invoked manually only")
class KotlinUastMappingsAccountantOverLargeProjectTest : UastMappingsAccountantSingleTestBase {
    companion object {
        private val LOG = logger<KotlinUastMappingsAccountantOverLargeProjectTest>()
    }

    private val testProjectPath: Path
        get() = throw NotImplementedError("Must be specified manually")

    private val projectFixture = largeProjectFixture(
        projectPath = { testProjectPath },
        projectLibraries = listOf(Pair("KotlinStdlibTestArtifacts", listOf(TestKotlinArtifacts.kotlinStdlib.toFile()))),
    )

    private val sourcesToProcessLimit = 50000 // will require up to 4 hours to finish

    private val delegate by lazy(LazyThreadSafetyMode.NONE) {
        UastMappingsAccountantTest(
          sources = sourcesFromLargeProject(KotlinFileType.INSTANCE, projectFixture.get(), sourcesToProcessLimit, LOG).asIterable(),
          storeResultsTo = testProjectPath,
          resultsNamePrefix = "FULL-kotlin-mappings",
          psiClassPrinter = PsiClassToString.asIs,
          doInParallel = true,
          logger = LOG
        )
    }

    @Test
    override fun `test compute all mappings and print in all variations`() {
        delegate.`test compute all mappings and print in all variations`()
    }
}

/**
 * Opens the project at [projectPath] for one test, as `com.intellij.codeInsight.LargeProjectPerformanceTest` does.
 * The fixture adds two JDKs of the internal JDK home, adds [projectLibraries] to the project, and enables the inspections.
 * It waits for the VCS initialization and the change list refresh.
 */
private fun largeProjectFixture(
    projectPath: () -> Path,
    projectLibraries: List<Pair<String, List<File>>>,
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
    logger<KotlinUastMappingsAccountantOverLargeProjectTest>().warn("Project has been opened successfully in $projectOpenTime ms")

    initialized(project) {
        ApplicationManager.getApplication().invokeAndWait {
            ProjectManager.getInstance().closeAndDispose(project)
            Disposer.dispose(jdkDisposable)
        }
        InspectionProfileImpl.INIT_INSPECTIONS = false
    }
}
