// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.caches.resolve

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.DumbService
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.cache.CacheManager
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.testFramework.ExpectedHighlightingData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Checks the highlighting of each file of [findFiles] in the project of [fixture] with the markup in the file.
 * By default, the files are the Kotlin files of the project without the `// !CHECK_HIGHLIGHTING` directive.
 * The check includes the warnings, not the infos and not the line markers. At least one file must be found.
 */
@TestOnly
suspend fun checkMultiModuleHighlighting(
    fixture: KotlinMultiModuleTestFixture,
    findFiles: () -> List<PsiFile> = { fixture.project.allKotlinFiles().filter { !it.text.contains("// !CHECK_HIGHLIGHTING") } },
) {
    var atLeastOneFile = false
    for (file in readAction { findFiles() }) {
        fixture.configureByExistingFile(file.virtualFile!!)
        atLeastOneFile = true
        checkHighlighting(fixture)
    }
    assertTrue(atLeastOneFile)
}

private suspend fun checkHighlighting(fixture: KotlinMultiModuleTestFixture) {
    val project = fixture.project
    val editor = fixture.editor!!
    val file = fixture.file!!
    val data = ExpectedHighlightingData(editor.document, true, false, false)
    data.init()
    withContext(Dispatchers.EDT) {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    //to load text
    edtWriteAction { TreeUtil.clearCaches(file.node as TreeElement) }

    //to initialize caches
    readAction {
        if (!DumbService.isDumb(project)) {
            CacheManager.getInstance(project)
                .getFilesWithWord("XXX", UsageSearchContext.IN_COMMENTS, GlobalSearchScope.allScope(project), true)
        }
    }

    val infos = fixture.doHighlighting()

    withContext(Dispatchers.EDT) {
        data.checkResult(file, infos, editor.document.text)
    }
}
