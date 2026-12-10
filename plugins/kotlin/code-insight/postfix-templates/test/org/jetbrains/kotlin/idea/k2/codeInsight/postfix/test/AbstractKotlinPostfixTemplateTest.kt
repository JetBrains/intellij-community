// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.postfix.test

import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinIndexingModeTemplate

/**
 * The base of the generated postfix template tests. The generated `@Test` methods call [performTest].
 * Each class runs in the smart mode and in the dumb mode with an empty index.
 */
@KotlinIndexingModeTemplate(IndexingMode.SMART, IndexingMode.DUMB_EMPTY_INDEX)
abstract class AbstractK2PostfixTemplateTest {
    private val postfixTemplate by kotlinPostfixTemplateFixture(projectFixture)

    protected fun performTest() {
        postfixTemplate.performTest()
    }

    private companion object {
        val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}