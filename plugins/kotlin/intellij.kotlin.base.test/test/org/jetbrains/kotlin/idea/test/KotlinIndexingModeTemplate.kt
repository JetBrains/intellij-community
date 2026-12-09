// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.test

import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.ClassTemplate
import org.junit.jupiter.api.extension.ClassTemplateInvocationContext
import org.junit.jupiter.api.extension.ClassTemplateInvocationContextProvider
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.platform.commons.support.AnnotationSupport
import java.lang.annotation.Inherited
import java.util.stream.Stream

/**
 * Runs all tests of the class once for each mode of [value], in every test run.
 * It is the JUnit 6 form of the `TestIndexingMode` annotation of a JUnit 3 generated Kotlin test.
 * The run in [IndexingMode.SMART] comes first, as in JUnit 3. The other modes follow in the order of [value].
 *
 * A test gets the mode of the current run from [kotlinIndexingModeFixture]. The test sets up the mode itself,
 * for example with `JavaIndexingModeCodeInsightTestFixture.wrapFixture` and [IndexingMode.setUpTest].
 *
 * Unlike `com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate`,
 * the modes do not depend on a configuration parameter.
 */
@TestOnly
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Inherited
@ClassTemplate
@ExtendWith(KotlinIndexingModeTemplateProvider::class)
annotation class KotlinIndexingModeTemplate(vararg val value: IndexingMode)

/**
 * Gives the runs of a [KotlinIndexingModeTemplate] class.
 */
@TestOnly
internal class KotlinIndexingModeTemplateProvider : ClassTemplateInvocationContextProvider {
    override fun supportsClassTemplate(context: ExtensionContext): Boolean =
        AnnotationSupport.findAnnotation(context.requiredTestClass, KotlinIndexingModeTemplate::class.java).isPresent

    override fun provideClassTemplateInvocationContexts(context: ExtensionContext): Stream<out ClassTemplateInvocationContext> {
        val annotation = AnnotationSupport.findAnnotation(context.requiredTestClass, KotlinIndexingModeTemplate::class.java).get()
        val modes = annotation.value.sortedBy { it != IndexingMode.SMART }.distinct()
        return modes.stream().map { mode -> KotlinIndexingModeInvocationContext(mode) }
    }

    private class KotlinIndexingModeInvocationContext(private val mode: IndexingMode) : ClassTemplateInvocationContext {
        override fun getDisplayName(invocationIndex: Int): String = "[${mode.name}]"

        override fun prepareInvocation(context: ExtensionContext) {
            context.getStore(NAMESPACE).put(IndexingMode::class.java, mode)
        }
    }

    companion object {
        private val NAMESPACE: ExtensionContext.Namespace = ExtensionContext.Namespace.create(KotlinIndexingModeTemplateProvider::class.java)

        fun getIndexingMode(context: ExtensionContext): IndexingMode =
            context.getStore(NAMESPACE).get(IndexingMode::class.java, IndexingMode::class.java) ?: IndexingMode.SMART
    }
}

/**
 * Gives the indexing mode of the current run of a [KotlinIndexingModeTemplate] class, or [IndexingMode.SMART] outside such a run.
 * Declare it as an instance field.
 */
@TestOnly
fun kotlinIndexingModeFixture(): TestFixture<IndexingMode> = testFixture("kotlinIndexingModeFixture") { context ->
    initialized(KotlinIndexingModeTemplateProvider.getIndexingMode(context.extensionContext)) {}
}
