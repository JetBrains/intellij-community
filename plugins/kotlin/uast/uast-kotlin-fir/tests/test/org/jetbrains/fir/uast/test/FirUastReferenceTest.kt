// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.test.common.kotlin.UastReferenceTestBase
import org.junit.jupiter.api.Test

@TestApplication
open class FirUastReferenceTest : UastReferenceTestBase {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun `test original getter is visible when reference is under renaming`() {
        `check original getter is visible when reference is under renaming`(myFixture)
    }

    @Test
    fun testConstructorCallPattern() {
        checkConstructorCallPattern(myFixture)
    }
}