// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.inheritorsSearch

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.psi.search.searches.OverridingMethodsSearch
import org.jetbrains.kotlin.idea.searching.inheritors.DirectKotlinClassInheritorsSearch
import org.jetbrains.kotlin.idea.searching.inheritors.DirectKotlinOverridingCallableSearch
import org.jetbrains.kotlin.idea.searching.inheritors.findAllOverridings
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.test.InTextDirectivesUtils

abstract class AbstractDirectKotlinInheritorsSearcherTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DESCRIPTOR)

    private val tester
        get() = KotlinSearchersTester(
            fixture,
            searchClass = { DirectKotlinClassInheritorsSearch.search(it) },
            searchCallable = { DirectKotlinOverridingCallableSearch.search(it) },
            searchJavaClass = { ClassInheritorsSearch.search(it, false).mapping { it as PsiElement } },
            //with only direct inheritance, the results are unstable:
            //KotlinOverridingMethodsWithFlexibleTypesSearcher does the search in addition to the normal JavaOverridingMethodsSearcher
            //thus it happens that sometimes it founds another inheritor first,
            // and then 2 results are found in one run and in another run we find only one
            searchJavaMethod = { OverridingMethodsSearch.search(it).mapping { it as PsiElement } },
        )

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with one of the `doTest*` methods.
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doTestKotlinClass(testFilePath: String): Unit = tester.doTestKotlinClass(testFilePath)

    protected fun doTestCallable(testFilePath: String): Unit = tester.doTestCallable(testFilePath)

    protected fun doTestJavaClass(testFilePath: String): Unit = tester.doTestJavaClass(testFilePath)

    protected fun doTestJavaMethod(testFilePath: String): Unit = tester.doTestJavaMethod(testFilePath)

    /**
     * Use LOCAL_SCOPE directive to create LocalSearchScope from provided files.
     * This avoids caching in java searchers and makes failures more predictable.
     */
    protected fun doTestFindAllOverridings(testFilePath: String) {
        val file = fixture.configureByFile(testFilePath)

        val ktFunction = declarationAtCaret<KtCallableDeclaration>(fixture)

        val javaFile = if (testFilePath.contains("withJava")) {
            fixture.configureByFile(testFilePath.replace("kt", "java"))
        }
        else {
            null
        }

        val scope = runReadActionBlocking {
            if (InTextDirectivesUtils.isDirectiveDefined(file.text, "LOCAL_SCOPE") && javaFile != null) LocalSearchScope(
                arrayOf(
                    file, javaFile
                )
            ) else ktFunction.useScope
        }

        checkSearchResults(testFilePath, ktFunction.findAllOverridings(scope).toList())
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
