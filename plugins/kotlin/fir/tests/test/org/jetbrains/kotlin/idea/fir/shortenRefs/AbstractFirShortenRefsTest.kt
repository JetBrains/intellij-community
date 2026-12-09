// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.shortenRefs

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import org.jetbrains.kotlin.ImportsTestResult
import org.jetbrains.kotlin.doImportsTest
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.components.ShortenStrategy
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.idea.base.analysis.api.utils.collectPossibleReferenceShorteningsForIde
import org.jetbrains.kotlin.idea.base.analysis.api.utils.defaultCallableShortenStrategyForIde
import org.jetbrains.kotlin.idea.base.analysis.api.utils.defaultClassShortenStrategyForIde
import org.jetbrains.kotlin.idea.base.analysis.api.utils.invokeShortening
import org.jetbrains.kotlin.idea.base.analysis.api.utils.shortenReferences
import org.jetbrains.kotlin.idea.base.codeInsight.ShortenOptionsForIde
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.executeOnPooledThreadInReadAction
import org.jetbrains.kotlin.idea.base.util.projectScope
import org.jetbrains.kotlin.idea.stubindex.KotlinFullClassNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelFunctionFqnNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTopLevelPropertyFqnNameIndex
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.test.utils.withExtension
import java.io.File

/**
 * Runs the import tests of [doImportsTest] with the reference shortening.
 * With the `// BULK` directive, the test shortens the references to the declarations of the `// SHORTEN:` directive.
 * Else it shortens the references in the selection, and compares the shortened elements with the `.txt` file.
 * The `// STRATEGY:` and `// SHORTEN_COMPANION_REFERENCES:` directives set the shortening options.
 */
abstract class AbstractFirShortenRefsTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        doImportsTest(myFixture, path, nameCountToUseStarImportDefault = Integer.MAX_VALUE, runInWriteCommand = false) { file ->
            shorten(file, File(path))
        }
    }

    @OptIn(KaAllowAnalysisOnEdt::class)
    private fun shorten(file: KtFile, testFile: File): ImportsTestResult = allowAnalysisOnEdt {
        val strategyName = InTextDirectivesUtils.findStringWithPrefixes(file.text, STRATEGY_DIRECTIVE)
        val (classShortenStrategy, callableShortenStrategy) = if (strategyName == null) {
            ShortenStrategy.defaultClassShortenStrategyForIde(file) to ShortenStrategy.defaultCallableShortenStrategyForIde(file)
        } else {
            { _: KaClassLikeSymbol -> ShortenStrategy.valueOf(strategyName) } to { _: KaCallableSymbol -> ShortenStrategy.valueOf(strategyName) }
        }

        val shortenCompanionReferences =
            InTextDirectivesUtils.findStringWithPrefixes(file.text, SHORTEN_COMPANION_REFERENCES)?.toBoolean() ?: true
        val shortenOptions = ShortenOptionsForIde.ALL_ENABLED.copy(removeExplicitCompanionReferences = shortenCompanionReferences)

        if (InTextDirectivesUtils.isDirectiveDefined(file.text, BULK_DIRECTIVE)) {
            val declarations = findDeclarationsToShorten(file)
            val references = declarations.flatMap { declaration ->
                ReferencesSearch.search(declaration, myFixture.project.projectScope())
                    .asIterable()
                    .mapNotNull { it.element as? KtElement }
                    .toSet()
            }
            myFixture.project.executeWriteCommand("") {
                shortenReferences(references, shortenOptions, classShortenStrategy, callableShortenStrategy)
            }
        } else {
            val selectionModel = myFixture.editor.selectionModel
            if (!selectionModel.hasSelection()) error("No selection in input file")
            val shortenings = executeOnPooledThreadInReadAction {
                val selection = TextRange(selectionModel.selectionStart, selectionModel.selectionEnd)
                if (!selectionModel.hasSelection()) error("No selection in input file")
                analyze(file) {
                    collectPossibleReferenceShorteningsForIde(
                        file,
                        selection,
                        shortenOptions,
                        classShortenStrategy,
                        callableShortenStrategy
                    )
                }
            }

            myFixture.project.executeWriteCommand("") {
                val shorteningResultAsString = mutableListOf<SmartPsiElementPointer<KtElement>>().apply {
                    shortenings.invokeShortening(this)
                }.mapNotNull { it.element?.text }.joinToString(System.lineSeparator())

                KotlinTestUtils.assertEqualsToFile(testFile.withExtension("txt"), shorteningResultAsString)
            }

            selectionModel.removeSelection()
        }

        ImportsTestResult()
    }

    private fun findDeclarationsToShorten(file: PsiFile): List<KtNamedDeclaration> {
        val namesToShorten = InTextDirectivesUtils.findStringWithPrefixes(file.text, SHORTEN_DIRECTIVE) ?: error("No declaration found")
        return namesToShorten.split(" ").map { nameToShorten ->
            val projectScope = GlobalSearchScope.allScope(myFixture.project)
            (KotlinFullClassNameIndex[nameToShorten, myFixture.project, projectScope].firstOrNull()
                ?: KotlinTopLevelFunctionFqnNameIndex[nameToShorten, myFixture.project, projectScope].firstOrNull()
                ?: KotlinTopLevelPropertyFqnNameIndex[nameToShorten, myFixture.project, projectScope].firstOrNull())
                    as? KtNamedDeclaration  ?: error("No declaration found")
        }
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)

        const val STRATEGY_DIRECTIVE = "STRATEGY:"
        const val SHORTEN_COMPANION_REFERENCES = "SHORTEN_COMPANION_REFERENCES:"
        const val BULK_DIRECTIVE = "BULK"
        const val SHORTEN_DIRECTIVE = "SHORTEN:"
    }
}
