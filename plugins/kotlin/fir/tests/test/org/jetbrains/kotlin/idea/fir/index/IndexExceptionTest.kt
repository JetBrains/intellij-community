// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.index

import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class IndexExceptionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = JavaLightProjectDescriptors.JAVA_LATEST)

    @Test
    fun testRecursionInTypeParameters() {
        myFixture.configureByText("test.kt", "fun <T: T> T.some() {}")
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
