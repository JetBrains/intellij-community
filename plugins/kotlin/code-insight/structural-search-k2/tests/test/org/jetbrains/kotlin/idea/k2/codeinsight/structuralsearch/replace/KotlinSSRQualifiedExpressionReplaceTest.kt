// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.replace

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.MatchCallSemanticsModifier
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.filters.OneStateFilter
import org.jetbrains.kotlin.idea.k2.codeinsight.structuralsearch.kotlinStructuralReplaceFixture
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test

@TestApplication
class KotlinSSRQualifiedExpressionReplaceTest {
    private val codeInsightFixture =
        kotlinLightCodeInsightFixture(projectFixture, descriptor = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    private val myFixture by codeInsightFixture
    private val ssr by kotlinStructuralReplaceFixture(codeInsightFixture)

    @Test
    fun testQualifiedExpressionReceiverWithCountFilter() {
        ssr.doTest(
            searchPattern = "'_BEFORE{0,1}.'_FUN()",
            replacePattern = "'_BEFORE.foo('_ARG)",
            match = """
                class X {
                  fun foo() { }
                  fun bar() { }
                }
                
                fun main() {
                    bar()
                }
            """.trimIndent(),
            result = """
                class X {
                  fun foo() { }
                  fun bar() { }
                }
                
                fun main() {
                    foo()
                }
            """.trimIndent()
        )
    }

    @Test
    fun testDoubleQualifiedExpression() {
        ssr.doTest(
            searchPattern = """
                '_REC.foo = '_INIT
                '_REC.bar = '_INIT
            """.trimIndent(),
            replacePattern = """
                '_REC.fooBar = '_INIT
            """.trimIndent(),
            match = """
                class X {
                  fun foo() { }
                  fun bar() { }
                  fun fooBar() { }
                }
                
                fun main() {
                    val x = X()
                    x.foo = true
                    x.bar = true
                }
            """.trimIndent(),
            result = """
                class X {
                  fun foo() { }
                  fun bar() { }
                  fun fooBar() { }
                }
                
                fun main() {
                    val x = X()
                    x.fooBar = true
                }
            """.trimIndent()
        )
    }

    @Test
    fun testMakeArgumentReceiver() {
        ssr.doTest(
            searchPattern = "'_REC{0,1}.foo('_ARG1, '_ARG2)",
            replacePattern = "'_ARG1.foo('_ARG2)",
            match = """
                class X {
                  fun foo(param1: String, param2: String) { }
                  
                  companion object {
                    const val STR = ""
                  }
                }
                
                fun String.bar(param2: String) { println(this) }
                    
                fun main() {
                    val x = X()
                    x.foo(X.STR, "")
                }
            """.trimIndent(),
            result = """
                class X {
                  fun foo(param1: String, param2: String) { }
                  
                  companion object {
                    const val STR = ""
                  }
                }
                
                fun String.bar(param2: String) { println(this) }
                    
                fun main() {
                    val x = X()
                    X.STR.foo("")
                }
            """.trimIndent()
        )
    }

    @Test
    fun testMakeArgumentReceiverWithLambda() {
        ssr.doTest(
            searchPattern = "'_REC{0,1}.'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_ARG1, '_ARG2)",
            replacePattern = "'_ARG1.foo('_ARG2)",
            match = """
                class X {
                  fun foo(param1: String, param2: (String) -> Unit) { }
                  
                  companion object {
                    const val STR = ""
                  }
                }
                
                fun String.bar(param2: (String) -> Unit) { println(this) }
                    
                fun main() {
                    val x = X()
                    x.foo(X.STR) { str -> println() }
                }
            """.trimIndent(),
            result = """
                class X {
                  fun foo(param1: String, param2: (String) -> Unit) { }
                  
                  companion object {
                    const val STR = ""
                  }
                }
                
                fun String.bar(param2: (String) -> Unit) { println(this) }
                    
                fun main() {
                    val x = X()
                    X.STR.foo({ str -> println() })
                }
            """.trimIndent()
        )
    }

    @Test
    fun testMakeArgumentReceiverWithLambdaJava() {
        myFixture.addFileToProject("X.java", """
            class X {
                public static String foo(String str, java.util.function.Predicate<Boolean> condition) { return ""; }
            }
        """.trimIndent())
        myFixture.addFileToProject("Y.java", """
            class Y {
                public String getFoo() { return ""; }
            }
        """.trimIndent())
        ssr.doTest(
            searchPattern = "'_REC{0,1}.'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_ARG1, '_ARG2)",
            replacePattern = "'_ARG1.bar('_ARG2)",
            match = """
                fun String.bar(param2: (Boolean) -> Unit) { println(this) }
                    
                fun main() {
                    val y = Y()
                    X.foo(y.foo) { boolean -> println() }
                }
            """.trimIndent(),
            result = """
                fun String.bar(param2: (Boolean) -> Unit) { println(this) }
                    
                fun main() {
                    val y = Y()
                    y.foo.bar({ boolean -> println() })
                }
            """.trimIndent()
        )
    }

    @Test
    fun testMakeArgumentReceiverWithLambdaJavaShortenFqn() {
        myFixture.addFileToProject("Condition.java", """
            public interface Condition<T> {
                boolean value(T t);
            }
        """.trimIndent() )
        myFixture.addFileToProject("ContainerUtil.java", """
            class ContainerUtil {
                public static <T> T find(T @NotNull [] array, @NotNull Condition<? super T> condition) {
                    for (T element : array) {
                        if (condition.value(element)) return element;
                    }
                    return null;
              }
            }
        """.trimIndent())
        myFixture.addFileToProject("KtExtensions.java", """
            public inline fun <T> Iterable<T>.find(predicate: (T) -> Boolean): T? = null
        """.trimIndent())
        myFixture.addFileToProject("MyClass.java", """
            class MyClass {
                public int[] getBar() {
                    return new int[5];
                }
            }
        """.trimIndent())
        ssr.doTest(
            searchPattern = "'_REC{0,1}:[exprtype(ContainerUtil)].'_:[_${MatchCallSemanticsModifier.CONSTRAINT_NAME}(${OneStateFilter.ENABLED})]('_ARG1, '_ARG2)",
            replacePattern = "'_ARG1.find('_ARG2)",
            match = """
                fun main() {
                    val myClass = MyClass()
                    ContainerUtil.find(myClass.bar) { `fun` -> null }
                }
            """.trimIndent(),
            result = """
                fun main() {
                    val myClass = MyClass()
                    myClass.bar.find({ `fun` -> null })
                }
            """.trimIndent(), shortenFqNames = false
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }
}
