// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.searcheverywhere

import com.intellij.openapi.application.readAction
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiClass
import org.jetbrains.kotlin.analysis.api.javaInterop.asPsiMethods
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.classSymbol
import org.jetbrains.kotlin.analysis.api.symbols.symbol
import org.jetbrains.kotlin.idea.searcheverywhere.KotlinSearchEverywhereTestUtil.findPsiByPattern
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * @see org.jetbrains.kotlin.idea.searcheverywhere.KtSearchEverywhereEqualityProvider
 */
@TestApplication
class K2NativePsiAndKtLightElementEqualityProviderTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun `test only class presented`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = myFixture.configureByText("MyKotlinClassWithStrangeName.kt", "class MyKotlinClassWithStrangeName")
        val klass = readAction { file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>()!! }
        val ulc = readAction {
            analyze(klass) {
                klass.classSymbol?.asPsiClass()!!
            }
        }
        findPsiByPattern(myFixture, "MyKotlinClassWithStrangeName") { results ->
            assertTrue(klass in results)
            assertFalse(file in results)
            assertFalse(ulc in results)
        }
    }

    @Test
    fun `test class conflict`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = myFixture.configureByText(
            "MyKotlinClassWithStrangeName.kt",
            "package one.two\nclass MyKotlinClassWithStrangeName\nclass MyKotlinClassWithStrangeName<T>",
        ) as KtFile

        val (klass, klass2) = readAction { file.declarations.first() as KtClass to file.declarations.last() as KtClass }
        val (ulc, ulc2) = readAction {
            analyze(file) {
                klass.classSymbol?.asPsiClass()!! to klass2.classSymbol?.asPsiClass()!!
            }
        }
        findPsiByPattern(myFixture, "MyKotlinClassWithStrangeName") { results ->
            assertTrue(klass in results)
            //assertTrue(klass2 in results)
            assertFalse(file in results)
            assertFalse(ulc in results)
            assertFalse(ulc2 in results)
        }
    }

    @Test
    fun `test class and file presented`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = myFixture.configureByText(
            "MyKotlinClassWithStrangeName.kt",
            "class MyKotlinClassWithStrangeName\nfun t(){}",
        ) as KtFile

        val klass = readAction { file.findElementAt(myFixture.caretOffset)?.parentOfType<KtClass>()!! }
        val (ulc, syntheticClass) = readAction {
            analyze(file) {
                klass.classSymbol?.asPsiClass()!! to
                        (file.declarations.last() as KtNamedFunction).symbol.asPsiMethods().single().parent
            }
        }
        findPsiByPattern(myFixture, "MyKotlinClassWithStrangeName") { results ->
            assertTrue(results.size == 1, results.toString())
            assertTrue(klass in results)
            assertFalse(file in results)
            assertFalse(syntheticClass in results)
            assertFalse(ulc in results)
        }
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
