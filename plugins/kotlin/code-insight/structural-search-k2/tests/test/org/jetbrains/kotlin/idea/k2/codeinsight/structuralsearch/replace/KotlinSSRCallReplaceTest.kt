// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRCallReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun `test replace simple call name`() {
        ssr.doTest(
            searchPattern = "foo()",
            replacePattern = "bar()",
            match = """
                fun foo() { }
                
                fun bar() { }
                
                fun main() {
                    foo()
                }
            """.trimIndent(),
            result = """
                fun foo() { }
                
                fun bar() { }
                
                fun main() {
                    bar()
                }
            """.trimIndent()
        )
    }

    @Test
    fun `test remove all params from a call`() {
        ssr.doTest(
            searchPattern = "foo('_PARAMS*)",
            replacePattern = "foo()",
            match = """
                fun foo(x: Int, y: Int) { }
                
                fun foo() { }
                
                fun main() {
                    foo(0, 0)
                }
            """.trimIndent(),
            result = """
                fun foo(x: Int, y: Int) { }
                
                fun foo() { }
                
                fun main() {
                    foo()
                }
            """.trimIndent()
        )
    }

    @Test
    fun `test remove single argument from a call`() {
        ssr.doTest(
            searchPattern = "foo('_BEFORE*, 2, '_AFTER*)",
            replacePattern = "foo('_BEFORE, '_AFTER)",
            match = """
                fun foo(x: Int, y: Int, z: Int) { }
                
                fun foo(x: Int, z: Int) { }
                
                fun main() {
                    foo(1, 2, 3)
                }
            """.trimIndent(),
            result = """
                fun foo(x: Int, y: Int, z: Int) { }
                
                fun foo(x: Int, z: Int) { }
                
                fun main() {
                    foo(1, 3)
                }
            """.trimIndent()
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
