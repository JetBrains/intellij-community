// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.injection

import com.intellij.lang.html.HTMLLanguage
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.intellij.lang.regexp.RegExpLanguage
import org.jetbrains.kotlin.idea.base.injection.kotlinInjectionTester
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class K2KotlinLibInjectionTest {
    private val injection by kotlinInjectionTester(kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR))

    private val mockLibraryFacility = MockLibraryFacility(
        source = IDEA_TEST_DATA_DIR.resolve("injection/lib"),
        attachSources = false
    )

    @BeforeEach
    fun setUpLibrary() {
        mockLibraryFacility.setUp(injection.fixture.module)
    }

    @AfterEach
    fun tearDownLibrary() {
        runAll(
            { injection.fixture.project.invalidateCaches() },
            { mockLibraryFacility.tearDown(injection.fixture.module) },
        )
    }

    @Test
    fun testFunInjection(): Unit = assertInjectionPresent(
        """
            import injection.html
            fun test() {
                12.html("<caret><html></html>")
            }
            """,
        HTMLLanguage.INSTANCE.id
    )

    @Test
    fun testFunInjectionWithImportedAnnotation(): Unit = assertInjectionPresent(
        """
            import injection.regexp
            fun test() {
                12.regexp("<caret>test")
            }
            """,
        RegExpLanguage.INSTANCE.id
    )

    private fun assertInjectionPresent(@Language("kotlin") text: String, languageId: String) {
        injection.doInjectionPresentTest(text, languageId = languageId, unInjectShouldBePresent = false)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}