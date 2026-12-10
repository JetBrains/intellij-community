// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.test.invalidateLibraryCache

/**
 * Creates a [CodeInsightTestFixture] for one test, with a new Java module in the opened project of [projectFixture].
 * It sets up the project as the heavy fixture of a JUnit 3 script test did.
 * Declare [projectFixture] with `projectFixture(openAfterCreation = true)` in a companion object.
 *
 * The temporary directory of the fixture is the content root of the module. It is not a source root,
 * so the scripts of the test are outside the source roots.
 * The module and the project get the mock JDK 1.7.
 */
@TestOnly
fun scriptCodeInsightFixture(projectFixture: TestFixture<Project>): TestFixture<CodeInsightTestFixture> =
    testFixture("scriptCodeInsightFixture") {
        val pathFixture = vfsDeletedTempPathFixture()
        val moduleFixture = projectFixture.moduleFixture(pathFixture, moduleTypeId = JavaModuleType.getModuleType().id)
        val module = moduleFixture.init()
        // The editors of the test must close before the module is disposed.
        val fixture = codeInsightFixture(projectFixture, pathFixture).dependsOn(moduleFixture).init()
        val project = fixture.project
        val contentRoot = withContext(Dispatchers.IO) {
            requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(pathFixture.init())) { "No temporary directory" }
        }

        val jdkDisposable = Disposer.newDisposable("scriptCodeInsightFixture JDK")
        val moduleJdk = IdeaTestUtil.getMockJdk17()
        edtWriteAction {
            ProjectJdkTable.getInstance().addJdk(moduleJdk, jdkDisposable)
        }
        ModuleRootModificationUtil.updateModel(module) { model ->
            model.addContentEntry(contentRoot)
            model.sdk = moduleJdk
        }

        VfsRootAccess.allowRootAccess(fixture.testRootDisposable, KotlinRoot.DIR.path)
        invalidateLibraryCache(project)
        edtWriteAction {
            ProjectRootManager.getInstance(project).projectSdk = IdeaTestUtil.getMockJdk17()
        }
        IndexingTestUtil.suspendUntilIndexesAreReady(project)

        initialized(fixture) {
            edtWriteAction {
                ProjectRootManager.getInstance(project).projectSdk = null
                Disposer.dispose(jdkDisposable)
            }
        }
    }
