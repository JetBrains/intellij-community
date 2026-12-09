// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.test.navigation

import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.addDependency
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File

/**
 * Creates the modules `moduleA` and `moduleB` from the `src` directory of [testDataDirectory] in [fixture].
 * Each module depends on its own library of [createProjectLib]: `libA` and `libB`, with sources when [withSources] is `true`.
 * Then the test compares the library code at the targets of the references in each module with the file [expectedFileName],
 * see [checkReferencesInModule].
 */
@TestOnly
suspend fun doNavigationToSourceOrDecompiledTest(
    fixture: KotlinMultiModuleTestFixture,
    testDataDirectory: File,
    withSources: Boolean,
    expectedFileName: String,
    createProjectLib: suspend (libraryName: String, withSources: Boolean) -> Library,
) {
    val srcPath = testDataDirectory.resolve("src").absolutePath
    val moduleA = fixture.createModuleFromTestData(srcPath, "moduleA")
    val moduleB = fixture.createModuleFromTestData(srcPath, "moduleB")

    moduleA.addDependency(createProjectLib("libA", withSources))
    moduleB.addDependency(createProjectLib("libB", withSources))

    checkReferencesInModule(moduleA, "libA", File(testDataDirectory, expectedFileName))
    checkReferencesInModule(moduleB, "libB", File(testDataDirectory, expectedFileName))
}

/**
 * Compares the library code at the targets of the references in the source file of [module] with [expectedFile],
 * see [NavigationChecker]. Each target in a library must be in the library [libraryName].
 */
@TestOnly
suspend fun checkReferencesInModule(module: Module, libraryName: String, expectedFile: File) {
    val sourceFile = findSourceFile(module)
    readActionBlocking {
        NavigationChecker.checkAnnotatedCode(sourceFile, expectedFile) {
            checkLibraryName(it, libraryName)
        }
    }
}

/**
 * Returns the first file in the module directory of [module].
 */
@TestOnly
suspend fun findSourceFile(module: Module): PsiFile {
    val moduleDirPath = ModuleUtilCore.getModuleDirPath(module)
    val ioFile = File(moduleDirPath).listFiles().orEmpty().first()
    val vFile = StandardFileSystems.local().findFileByPath(ioFile.absolutePath)!!
    return readActionBlocking { PsiManager.getInstance(module.project).findFile(vFile)!! }
}

private fun checkLibraryName(referenceTarget: PsiElement, expectedName: String) {
    val navigationElement = referenceTarget.navigationElement
    val navigationFile = navigationElement.containingFile?.virtualFile ?: return
    val project = referenceTarget.project
    val fileIndex = ProjectFileIndex.getInstance(project)
    val orderEntries = fileIndex.getOrderEntriesForFile(navigationFile)
    val libraryName = orderEntries
        .filterIsInstance<LibraryOrderEntry>()
        .firstOrNull()
        ?.libraryName

    if (libraryName != null) {
        assertEquals(
            expectedName,
            libraryName,
            "Referenced code from unrelated library: ${(referenceTarget as? PsiNamedElement)?.name ?: referenceTarget.text}",
        )
    }
}
