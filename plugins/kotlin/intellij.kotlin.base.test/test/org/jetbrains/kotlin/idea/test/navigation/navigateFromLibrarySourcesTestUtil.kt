// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.test.navigation

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.LibraryOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.MockLibraryFacility

/**
 * Finds the file [filePath] in the sources of the mock library of [module], resolves the reference at the first [referenceText]
 * in it, and returns the navigation element of the result. Call it without a read action. The PSI reads run in a read action.
 */
@TestOnly
fun navigationElementForReferenceInLibrarySource(module: Module, filePath: String, referenceText: String): PsiElement {
    val libraryOrderEntry = runReadAction {
        ModuleRootManager.getInstance(module).orderEntries
            .first { it is LibraryOrderEntry && it.libraryName == MockLibraryFacility.MOCK_LIBRARY_NAME } as LibraryOrderEntry
    }

    val libSourcesRoot = libraryOrderEntry.getRootUrls(OrderRootType.SOURCES)[0]
    val libUrl = "$libSourcesRoot/$filePath"
    val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByUrl(libUrl) ?: error("Can't find library: $libUrl")
    return runReadAction {
        val psiFile = PsiManager.getInstance(module.project).findFile(virtualFile) ?: error("Can't find PSI file for $virtualFile")
        val indexOf = psiFile.text.indexOf(referenceText)
        val reference = psiFile.findReferenceAt(indexOf) ?: error("Can't find reference at index $indexOf")
        val resolvedElement = reference.resolve() ?: error("Can't resolve reference")
        resolvedElement.navigationElement ?: error("Can't get navigation element")
    }
}
