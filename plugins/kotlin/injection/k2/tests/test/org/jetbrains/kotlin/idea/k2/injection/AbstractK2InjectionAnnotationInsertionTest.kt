// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiManager
import com.intellij.psi.createSmartPointer
import com.intellij.psi.injection.Injectable
import com.intellij.psi.util.PsiTreeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.intelliLang.Configuration
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.intellij.plugins.intelliLang.inject.InjectorUtils
import org.intellij.plugins.intelliLang.inject.TemporaryPlacesRegistry
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

abstract class AbstractK2InjectionAnnotationInsertionTest : AbstractK2AnnotationInjectionTest() {
    override suspend fun prepareFile(testDataFile: File) {
        val text = testDataFile.readText()
        val languageId = requireNotNull(InTextDirectivesUtils.findStringWithPrefixes(text, "// INJECT_LANGUAGE:"))
        val language = requireNotNull(InjectorUtils.getLanguageByString(languageId))
        val configuration = Configuration.getProjectInstance(myFixture.project).advancedConfiguration
        val sourceModificationAllowed = configuration.isSourceModificationAllowed
        configuration.isSourceModificationAllowed = InTextDirectivesUtils.isDirectiveDefined(text, "// ALLOW_SOURCE_MODIFICATION")
        try {
            withContext(Dispatchers.EDT) {
                val host = requireNotNull(
                    PsiTreeUtil.getParentOfType(
                        myFixture.file.findElementAt(myFixture.editor.caretModel.offset),
                        PsiLanguageInjectionHost::class.java, false
                    )
                ).createSmartPointer()
                InjectLanguageAction.invokeImpl(
                    myFixture.project, myFixture.editor, myFixture.file, Injectable.fromLanguage(language),
                    InjectLanguageAction.FixPresenter { _, _, pointer, _, fixer ->
                        assertTrue(fixer.process(requireNotNull(pointer.element)))
                    }
                )
                TemporaryPlacesRegistry.getInstance(myFixture.project)
                    .removeHostWithUndo(myFixture.project, requireNotNull(host.element))
            }
        } finally {
            configuration.isSourceModificationAllowed = sourceModificationAllowed
        }

        myFixture.checkResultByFile(testDataFile.name + ".after")
        for (dependency in InTextDirectivesUtils.findListWithPrefixes(text, "// DEPENDENCY:")) {
            val afterFile = File(testDataFile.parentFile, "$dependency.after")
            if (afterFile.exists()) {
                val actual = readAction {
                    requireNotNull(PsiManager.getInstance(myFixture.project).findFile(myFixture.findFileInTempDir(dependency))).text
                }
                KotlinTestUtils.assertEqualsToFile(afterFile, actual)
            }
        }
    }

    override fun checkHighlighting(testDataFile: File) {
        val expectedErrors = InTextDirectivesUtils.findListWithPrefixes(testDataFile.readText(), "// EXPECTED_ERROR:")
        if (expectedErrors.isEmpty()) {
            super.checkHighlighting(testDataFile)
        } else {
            val actualErrors = myFixture.doHighlighting().filter { it.severity == HighlightSeverity.ERROR }.map { it.description }
            assertEquals(expectedErrors.sorted(), actualErrors.sorted())
        }
    }
}
