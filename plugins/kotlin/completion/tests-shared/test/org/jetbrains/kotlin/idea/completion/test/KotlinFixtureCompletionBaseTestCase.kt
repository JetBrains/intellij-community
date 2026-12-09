// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.completion.test

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElement
import org.jetbrains.kotlin.idea.test.KotlinLightCodeInsightFixtureTestCase
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.platform.TargetPlatform

/**
 * The JUnit 3 base of [org.jetbrains.kotlin.idea.completion.test.handlers.AbstractCompletionMultiFileHandlerTest].
 * A JUnit 6 completion test uses [KotlinCompletionTester].
 */
abstract class KotlinFixtureCompletionBaseTestCase : KotlinLightCodeInsightFixtureTestCase() {
    abstract fun getPlatform(): TargetPlatform

    override fun setUp() {
        super.setUp()
        CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = COMPLETION_TEST_EXCLUDED_PACKAGES
    }

    override fun tearDown() {
        runAll(
            { CodeInsightSettings.getInstance().EXCLUDED_PACKAGES = emptyArray() },
            { super.tearDown() }
        )
    }

    protected open fun complete(completionType: CompletionType, invocationCount: Int): Array<LookupElement>? =
        myFixture.complete(completionType, invocationCount)?.also { result ->
            result.forEach { lookupElement -> extraLookupElementCheck(lookupElement) }
        }

    protected open fun extraLookupElementCheck(lookupElement: LookupElement) {}

    protected abstract fun defaultCompletionType(): CompletionType
}
