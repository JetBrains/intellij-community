// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.findUsages

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import de.plushnikov.intellij.plugin.LombokTestUtil
import org.junit.jupiter.api.Assertions.assertTrue
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinLombokFindUsagesTest {
    companion object {
        private val DESCRIPTOR = LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @Test
    fun testFindUsagesForSetter() {
        val aClass = myFixture.addClass(
            """import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class SomeJavaClass {

    private int someValue;
}"""
        )
        myFixture.addFileToProject("usage.kt", """
            fun main(val a: SomeJavaClass) {
                a.someValue = 10
            }
        """.trimIndent())
        val field = runReadActionBlocking { aClass.fields[0] }

        val usages = (myFixture as CodeInsightTestFixtureImpl).findUsages(field)

        assertTrue(usages.isNotEmpty())
    }
}
