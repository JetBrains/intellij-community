// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.injection

import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.annotations.NonNls
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

/**
 * @author Bas Leijdekkers
 */
@TestApplication
class KotlinRegExpHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testUnescapedDollarSign(): Unit = doTest("\\\\\$<error descr=\"[UNRESOLVED_REFERENCE]\">A</error>")

    private fun doTest(@NonNls code: String) {
        // we need this allow call here because KotlinLanguageInjectionContributor does some resolve that loads the AST
        // of kotlin/text/StringsKt.class,
        myFixture.allowTreeAccessForAllFiles()

        myFixture.configureByText("Test.kt", "fun x() = \"$code\".toRegex()")
        myFixture.testHighlighting()
    }

    companion object {
        private val descriptor: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
