// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.completion.test

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.javaSharedModuleProjectFixture
import com.intellij.testFramework.javaSourceRootCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.application
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.symbols.findClass
import org.jetbrains.kotlin.analysis.api.types.defaultType
import org.jetbrains.kotlin.idea.base.analysis.api.utils.KtSymbolFromIndexProvider
import org.jetbrains.kotlin.name.ClassId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class KtSymbolFromIndexProviderTest {
    private val myFixture by javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath())

    @Test
    fun testExtensionFunctionFromJavaFile() {
        application.invokeAndWait {
            myFixture.addFileToProject("com/example/app/util.kt", """
            package com.example.app
            
            class User
            
            fun User.doSomething() {}
            
            """.trimIndent())

            val javaFile = myFixture.addFileToProject("com/example/app/Worker.java", """
            package com.example.app;
            
            public class Worker {
                public void foo() {
                    User user = new User();
                }
            }
            """.trimIndent())

            myFixture.openFileInEditor(javaFile.virtualFile)
        }

        val fqname = ReadAction.compute<String, Exception> {
            val kaModule = myFixture.file.kaModule(useSiteModule = null)
            analyze(kaModule) {
                val user = findClass(ClassId.fromString("com/example/app/User"))!!
                val index = KtSymbolFromIndexProvider(null)

                val callables = index.getExtensionCallableSymbolsByNameFilter(
                    nameFilter = { it.asString() == "doSomething" },
                    receiverTypes = listOf(user.defaultType),
                ).toList()

                assertThat(callables).hasSize(1)

                callables[0].callableId!!.asSingleFqName().toString()
            }
        }

        assertEquals("com.example.app.doSomething", fqname)
    }

    companion object {
        private val projectFixture = javaSharedModuleProjectFixture()
    }
}
