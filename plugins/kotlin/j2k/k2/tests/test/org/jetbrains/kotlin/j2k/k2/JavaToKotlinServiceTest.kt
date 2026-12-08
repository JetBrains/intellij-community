// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.j2k.k2

import com.intellij.openapi.components.service
import com.intellij.psi.PsiJavaFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.j2k.JavaToKotlinService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class JavaToKotlinServiceTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testConvertReportsTheFilesTheExternalUsagePassRewrote() {
        // A Kotlin caller of a Java getter is rewritten to property access when the getter becomes a property, so
        // the call edits a file the caller never named. Reporting only a boolean would hide it.
        myFixture.addFileToProject("Caller.kt", "fun use(m: Model) = m.getName()")
        val javaFile = myFixture.addFileToProject("Model.java", """
            public class Model {
                private String name = "x";
                public String getName() { return name; }
            }
        """.trimIndent()) as PsiJavaFile

        (val failed, val externalUsageFiles) = timeoutRunBlocking(1.minutes) {
            myFixture.project.service<JavaToKotlinService>().convert(listOf(javaFile), myFixture.module)
        }

        assertThat(failed).isEmpty()
        val rewritten = externalUsageFiles.map { it.name }
        assertThat(rewritten).contains("Caller.kt")
        assertFalse(rewritten.contains("Model.kt"), "Converted files must not be reported as external")
    }

    @Test
    fun testConvertReportsNoExternalFilesWhenNothingReferencesTheConvertedCode() {
        val javaFile = myFixture.addFileToProject("Lonely.java", "public class Lonely {}") as PsiJavaFile

        (val failed, val externalUsageFiles) = timeoutRunBlocking(1.minutes) {
            myFixture.project.service<JavaToKotlinService>().convert(listOf(javaFile), myFixture.module)
        }

        assertThat(failed).isEmpty()
        assertThat(externalUsageFiles).isEmpty()
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
