// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.resolve

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSymbolOnAirResolveTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testResolveInJavaContext() {
        myFixture.addFileToProject("A.kt", """
            interface A {
               fun <S: String> foo(s: S)
            }
        """.trimIndent())
        val clazz = runReadAction {
            val method = myFixture.javaFacade.findClass("A").methods[0]
            myFixture.javaFacade.resolveHelper.resolveReferencedClass("S", method)
        }
        assertNotNull(clazz)
    }

    @AfterEach
    fun tearDown() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
