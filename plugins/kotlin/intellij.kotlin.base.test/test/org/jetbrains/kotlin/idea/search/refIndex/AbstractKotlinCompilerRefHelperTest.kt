// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.search.refIndex

import com.intellij.compiler.CompilerReferenceService
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.psi.CommonClassNames
import com.intellij.psi.util.descendantsOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.compilerAwareCodeInsightFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Each test gets a new heavy project from [compilerAwareCodeInsightFixture], because the JPS build of a test writes the output
 * and the index that the test checks. Put `@TestApplication` on each concrete subclass.
 */
abstract class AbstractKotlinCompilerRefHelperTest {
    private val compilerFixture = compilerAwareCodeInsightFixture(PathManager.getHomePath())

    protected val compiler: CompilerAwareCodeInsightFixture get() = compilerFixture.get()
    protected val myFixture: JavaCodeInsightTestFixture get() = compiler.fixture
    protected val project: Project get() = myFixture.project
    protected val module: Module get() = myFixture.module

    val isCompatibleVersions: Boolean = true

    @BeforeEach
    fun setUpKotlinCompilerRefHelperTest() {
        CompilerReferenceService.getInstance(project)
    }

    @Test
    fun `test dirty scope`(): Unit = timeoutRunBlocking(timeout = 10.minutes) {
        if (!isCompatibleVersions) return@timeoutRunBlocking
        compiler.installCompiler()
        val javaFile = myFixture.addFileToProject(
            "JavaClass.java", """
            package one;
            import java.util.ArrayList;
            class A {
            public static void main(String[] args){
              new ArrayList<String>();
            }
            }
        """.trimIndent()
        )

        val secondJavaFile = myFixture.addFileToProject("JavaClass2.java", "")
        val kotlinFile = myFixture.addFileToProject("KotlinClass.kt", "")
        val textFile = myFixture.addFileToProject("text.txt", "")
        compiler.rebuildProject()

        suspend fun assertFullCompilerProject() = readAction {
            val scope = findScope()
            assertFalse(secondJavaFile.virtualFile in scope, "file without references shouldn't be in scope") // without reference
            assertTrue(javaFile.virtualFile in scope, "file with references must be in scope ") // with reference
            assertTrue(kotlinFile.virtualFile in scope, "non-java files must be presented in scope") // not java
            assertTrue(textFile.virtualFile in scope, "non-java files must be presented in scope") // not java
        }

        assertFullCompilerProject()
        withContext(Dispatchers.EDT) {
            myFixture.renameElement(textFile, "text2.txt")
        }
        assertFullCompilerProject()

        withContext(Dispatchers.EDT) {
            myFixture.renameElement(kotlinFile, "KotlinClass1.kt")
        }
        assertNull(
            readAction {
                CompilerReferenceService.getInstance(project).getScopeWithCodeReferences(myFixture.findClass(CommonClassNames.JAVA_UTIL_ARRAY_LIST))
            },
            "the only module is dirty, so the index does not restrict the search",
        )
    }

    @Test
    fun `test enum scope`(): Unit = timeoutRunBlocking(timeout = 10.minutes) {
        if (!isCompatibleVersions) return@timeoutRunBlocking
        compiler.installCompiler()
        val javaFile = myFixture.addFileToProject(
            "Main.java", """
            public class Main {
    public static void main(String[] args) {
        JustKotlinEnum justKotlinEnum = JustKotlinEnum.JustFirstValue;
    }
}
        """.trimIndent()
        )

        val kotlinFile = myFixture.addFileToProject(
            "JustKotlinEnum.kt", """
                enum class JustKotlinEnum {
    JustFirstValue
}""".trimIndent()
        )
        val ktClass = readAction { kotlinFile.descendantsOfType<KtClass>().firstOrNull() } ?: error("ktClass not found")
        assertTrue(readAction { ktClass.isEnum() })
        val ktEnumEntry = readAction { ktClass.descendantsOfType<KtEnumEntry>().firstOrNull() } ?: error("ktEnumEntry not found")
        compiler.rebuildProject()

        readAction {
            val scope = CompilerReferenceService.getInstance(project)
                .getScopeWithCodeReferences(ktEnumEntry)
                ?: error("Scope not found")
            assertTrue(javaFile.virtualFile in scope, "file with references must be in scope ") // with reference
            assertTrue(kotlinFile.virtualFile in scope, "non-java files must be presented in scope") // not java
        }


        val newName = "JustFirstValue1"
        withContext(Dispatchers.EDT) {
            myFixture.renameElement(ktEnumEntry, newName)
        }

        assertNull(
            readAction {
                CompilerReferenceService.getInstance(project)
                    .getScopeWithCodeReferences(kotlinFile)
            },
            "Dirty scope",
        )
    }

    private fun findScope() = CompilerReferenceService.getInstance(project)
        .getScopeWithCodeReferences(myFixture.findClass(CommonClassNames.JAVA_UTIL_ARRAY_LIST))
        ?: error("Scope not found")
}