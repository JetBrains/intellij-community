// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.IndexingTestUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEventKind
import org.jetbrains.kotlin.analysis.api.platform.modification.isGlobalLevel
import org.jetbrains.kotlin.analysis.api.platform.modification.isModuleLevel
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.IOException

/**
 * Creates the modification event trackers and the test files of a modification event test on [fixture].
 *
 * Each `createTracker` function tracks [expectedEventKind]. Set it to `null` when the test gives the event kind to each tracker.
 * Each tracker allows [defaultAllowedEventKinds] in addition to the event kinds of the call.
 * The fixture disposes each tracker after the test.
 */
class KotlinModificationEventTester(
    private val fixture: KotlinMultiModuleTestFixture,
    private val expectedEventKind: KotlinModificationEventKind? = null,
    private val defaultAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
) {
    private val project: Project
        get() = fixture.project

    suspend fun createProjectLibrary(name: String): Library = withContext(Dispatchers.EDT) {
        ConfigLibraryUtil.addProjectLibraryWithClassesRoot(project, name)
    }

    fun createScript(name: String, text: String = ""): KtFile =
        fixture.createKtFileUnderNewContentRoot(FileWithText("$name.kts", text))

    fun createNotUnderContentRootFile(name: String, text: String = ""): KtFile =
        // While the not-under-content-root module is named as it is, it is still decidedly under the project's content root, just not a
        // part of any other kind of `KaModule`.
        fixture.createKtFileUnderNewContentRoot(FileWithText("$name.kt", text))

    /**
     * Creates and initializes a tracker to track global modification events. The tracker will be disposed with the test root disposable and
     * does not need to be disposed manually.
     */
    fun createGlobalTracker(
        label: String,
        expectedEventKind: KotlinModificationEventKind,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModificationEventTracker {
        require(expectedEventKind.isGlobalLevel)

        waitForSmartModeOfSetup()

        return ModificationEventTracker(
            project,
            label,
            expectedEventKind,
            additionalAllowedEventKinds + defaultAllowedEventKinds,
            fixture.testRootDisposable,
        )
    }

    /**
     * Creates and initializes a tracker to track module modification events. The tracker will be disposed with the test root disposable and
     * does not need to be disposed manually.
     */
    fun createModuleTracker(
        module: KaModule,
        label: String,
        expectedEventKind: KotlinModificationEventKind,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModuleModificationEventTracker {
        require(expectedEventKind.isModuleLevel)

        waitForSmartModeOfSetup()

        return ModuleModificationEventTracker(
            module,
            label,
            expectedEventKind,
            additionalAllowedEventKinds + defaultAllowedEventKinds,
            fixture.testRootDisposable,
        )
    }

    fun createTracker(
        label: String,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModificationEventTracker =
        createGlobalTracker(label, requiredExpectedEventKind(), additionalAllowedEventKinds)

    fun createTracker(
        label: String,
        additionalAllowedEventKind: KotlinModificationEventKind,
    ): ModificationEventTracker =
        createGlobalTracker(label, requiredExpectedEventKind(), setOf(additionalAllowedEventKind))

    fun createTracker(
        module: KaModule,
        label: String,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModuleModificationEventTracker =
        createModuleTracker(module, label, requiredExpectedEventKind(), additionalAllowedEventKinds)

    fun createTracker(
        module: Module,
        label: String,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModuleModificationEventTracker =
        createTracker(
            runReadAction { module.toKaSourceModuleForProduction()!! },
            label,
            additionalAllowedEventKinds,
        )

    fun createTracker(
        library: Library,
        label: String,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModuleModificationEventTracker =
        createTracker(
            runReadAction { library.toKaLibraryModules(project).single() },
            label,
            additionalAllowedEventKinds,
        )

    fun createTracker(
        file: KtFile,
        label: String,
        additionalAllowedEventKinds: Set<KotlinModificationEventKind> = emptySet(),
    ): ModuleModificationEventTracker =
        createTracker(
            runReadAction { KotlinProjectStructureProvider.getModule(project, file, useSiteModule = null) },
            label,
            additionalAllowedEventKinds,
        )

    /**
     * Moves the caret of the fixture editor to [targetOffset], runs [edit] and commits the documents on the EDT.
     * Then it checks that the text of [file] is [textAfterModification].
     */
    suspend fun modify(file: KtFile, textAfterModification: String, targetOffset: Int? = null, edit: () -> Unit) {
        withContext(Dispatchers.EDT) {
            targetOffset?.let(fixture.editor!!.caretModel::moveToOffset)
            edit()
            PsiDocumentManager.getInstance(project).commitAllDocuments()
            assertEquals(textAfterModification, file.text)
        }
    }

    /**
     * Deletes [file] in a write command. It is `delete` of [com.intellij.testFramework.HeavyPlatformTestCase].
     */
    fun delete(file: VirtualFile) {
        WriteCommandAction.writeCommandAction(null).run<IOException> { file.delete(this) }
    }

    /**
     * An exit from the dumb mode of the setup publishes a global module state modification event in a write action.
     * The test runs off the EDT, so that write action can run during the test. The read action waits for the end of that write action.
     */
    private fun waitForSmartModeOfSetup() {
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        runReadAction { }
    }

    private fun requiredExpectedEventKind(): KotlinModificationEventKind =
        checkNotNull(expectedEventKind) { "The tester has no expected event kind. Give the event kind to the tracker." }
}
