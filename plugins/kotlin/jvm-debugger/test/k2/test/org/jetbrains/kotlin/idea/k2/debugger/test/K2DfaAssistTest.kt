// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.debugger.engine.dfaassist.dfaAssistFixture
import com.intellij.debugger.mockJDI.MockLocalVariable
import com.intellij.debugger.mockJDI.MockStackFrame
import com.intellij.debugger.mockJDI.MockVirtualMachine
import com.intellij.debugger.mockJDI.values.MockBooleanValue
import com.intellij.debugger.mockJDI.values.MockIntegerValue
import com.intellij.debugger.mockJDI.values.MockObjectReference
import com.intellij.debugger.mockJDI.values.MockValue
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.codegen.AsmUtil
import org.jetbrains.kotlin.idea.debugger.base.util.KotlinDebuggerConstants
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.load.java.JvmAbi
import org.junit.jupiter.api.Test
import java.lang.annotation.ElementType
import java.util.function.BiConsumer

@TestApplication
class K2DfaAssistTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources())
    }

    private val dfaAssist by dfaAssistFixture(projectFixture)

    

    @Test
    fun testSimple() {
        doTest("""fun test(x: Int) {
                    <caret>if (x > 0/*TRUE*/) {
                        
                    }
                    if (x in 1..6/*TRUE*/) {
                
                    }
                    if (1 in x..10/*FALSE*/) /*unreachable_start*/{
                
                    }/*unreachable_end*/
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testSuppression() {
        doTest("""fun test(x: Boolean, y: Boolean) {
               <caret>if(!x/*FALSE*/) /*unreachable_start*/{}/*unreachable_end*/
               if (x/*TRUE*/ /*unreachable_start*/|| y/*unreachable_end*/) {}
               if (y || x/*TRUE*/) {}
               var z: Boolean
               z = x/*TRUE*/
               var b = true
            }""") { vm, frame -> frame.addVariable("x", MockBooleanValue(vm, true)) }
    }

    @Test
    fun testWhen() {
        doTest("""fun obj(x: Any) {
                    <caret>when(x) {
                        is String/*FALSE*/ -> /*unreachable_start*/{}/*unreachable_end*/
                        is Int/*TRUE*/ -> {}
                    }
                }

                fun main() {
                    obj(5)
                }""") { vm, frame -> frame.addVariable("x", MockValue.createValue(1, Integer::class.java, vm)) }
    }

    @Test
    fun testElvis() {
        doTest("""fun obj(x: String?) {
                    <caret>x /*unreachable_start*/?: return/*unreachable_end*/
                }

                fun main() {
                    obj("x")
                }""") { vm, frame -> frame.addVariable("x", MockValue.createValue("x", String::class.java, vm)) }
    }

    @Test
    fun testLet() {
        doTest("""fun obj(x: String?) {
                    <caret>x/*unreachable_start*/?.let { println() }/*unreachable_end*/
                }

                fun main() {
                    obj(null)
                }""") { vm, frame -> frame.addVariable(MockLocalVariable(vm, "x", vm.createReferenceType(String::class.java), null)) }
    }

    @Test
    fun testUnreachableWhile() {
        doTest("""fun test(x: Int) {
                    <caret>while (x < 0/*FALSE*/) /*unreachable_start*/{
                        x--
                    }/*unreachable_end*/
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testUnreachableFor() {
        doTest("""fun test(x: Int) {
                    <caret>for (y in 10..x) /*unreachable_start*/{
                        println()
                    }/*unreachable_end*/
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testUnreachableTail() {
        doTest("""fun test(x: Int) {
                    <caret>if (x > 0/*TRUE*/) {
                      return
                    }
                    /*unreachable_start*/println()
                    println()
                    println()
                    println()/*unreachable_end*/
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testUnreachableTailContract() {
        doTest("""fun test(x: Int) {
                        <caret>check(x <= 0/*FALSE*/) { "" }
                        /*unreachable_start*/println()
                        println()
                        println()
                        println()/*unreachable_end*/
                    }
                    fun main() {
                        test(5)
                    }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testUnreachableTailInLambda() {
        doTest("""fun test(x: Int) {
                    <caret>run {
                        if (x > 0/*TRUE*/) {
                          return@run
                        }
                        /*unreachable_start*/println()
                        println()
                        println()
                        println()/*unreachable_end*/
                    }
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testUnreachableTailInLambda2() {
        doTest("""fun test(x: Int) {
                    run {
                        <caret>if (x > 0/*TRUE*/) {
                          return@run
                        }
                        /*unreachable_start*/println()
                        println()
                        println()
                        println()/*unreachable_end*/
                    }
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame -> frame.addVariable("x", MockIntegerValue(vm, 5)) }
    }

    @Test
    fun testSmartCast() {
        doTest("""fun main() {
                        test(object : ArrayList<String>(){}, -1)
                    }
                    
                    fun test(any: Any, i: Int) {
                        <caret>if (any is ArrayList<*>) {
                            println(any.size > i/*TRUE*/)
                        }
                    }
                    """) { vm, frame -> frame.addVariable("i", MockIntegerValue(vm, -1)) }
    }

    @Test
    fun testWrapped() {
        doTest("""fun test(x: Int) {
                    var y = x
                    val fn = { y++ }
                    fn()
                    <caret>if (y > 0/*TRUE*/) {
                
                    }
                    if (y == 0/*FALSE*/) /*unreachable_start*/{}/*unreachable_end*/
                    if (y < 0/*FALSE*/) /*unreachable_start*/{}/*unreachable_end*/
                }
                
                fun main() {
                    test(5)
                }""") { vm, frame ->
            val cls = Class.forName("kotlin.jvm.internal.Ref\$IntRef")
            val box = cls.getConstructor().newInstance()
            cls.getDeclaredField("element").set(box, 6)
            frame.addVariable("y", MockValue.createValue(box, cls, vm))
        }
    }

    class Nested(@Suppress("unused") val x:Int)

    @Test
    fun testThis() {
        doTest("""package org.jetbrains.kotlin.idea.k2.debugger.test
            class K2DfaAssistTest {
              class Nested(val x:Int) {
                fun test() {
                  <caret>if (x == 5/*TRUE*/) {}
                }
              }
            }
        """) { vm, frame ->
            frame.setThisValue(MockObjectReference.createObjectReference(Nested(5), Nested::class.java, vm))
        }
    }

    private interface I
    private object O: I

    @Test
    fun testObject() {
        doTest("""package org.jetbrains.kotlin.idea.k2.debugger.test
            class K2DfaAssistTest {
                interface I
                object O : I

                fun test(i: I) {
                  <caret>if (i is O/*TRUE*/) {}
                }
              }
            }
        """) { vm, frame ->
            frame.addVariable("i", MockObjectReference.createObjectReference(O, O::class.java, vm))
        }
    }

    @Test
    fun testQualified() {
        doTest("""package org.jetbrains.kotlin.idea.k2.debugger.test
            class K2DfaAssistTest {
              class Nested(val x:Int)
            }
            
            fun use(n : K2DfaAssistTest.Nested) {
                <caret>if (n.x > 5/*TRUE*/) {}
            }
        """) { vm, frame ->
            frame.addVariable("n", MockValue.createValue(Nested(6), Nested::class.java, vm))
        }
    }

    @Test
    fun testExtensionMethod() {
        doTest("""fun String.isLong(): Boolean {
                      <caret>return this.length > 5/*FALSE*/ || length > 2/*TRUE*/
                  }

                  fun main() {
                      "xyz".isLong()
                  }""") { vm, frame ->
            frame.addVariable("\$this\$isLong", MockValue.createValue("xyz", String::class.java, vm))
        }
    }

    @Test
    fun testDeconstruction() {
        doTest("""fun test(x: Pair<Int, Int>) {
                      val (a, b) = x
                      <caret>if (a > b/*FALSE*/) /*unreachable_start*/{}/*unreachable_end*/
                  }
                  
                  fun main() {
                      test(3 to 5)
                  }""") { vm, frame ->
            frame.addVariable("a", MockIntegerValue(vm, 3))
            frame.addVariable("b", MockIntegerValue(vm, 5))
        }
    }

    @Test
    fun testNPE() {
        doTest("""
            fun test(x: String?) {
              <caret>println(x/*NPE*/!!)
            }
        """.trimIndent()) { vm, frame ->
            frame.addVariable(MockLocalVariable(vm, "x", vm.createReferenceType(String::class.java), null))
        }
    }

    @Test
    fun testAsNull() {
        doTest("""
            fun test(x: Any?) {
              <caret>println(x as String?) 
              println(x as/*NPE*/ String)
            }
        """.trimIndent()) { vm, frame ->
            frame.addVariable(MockLocalVariable(vm, "x", vm.createReferenceType(String::class.java), null))
        }
    }

    @Test
    fun testAs() {
        doTest("""
            fun test(x: Any?) {
              <caret>println(x as/*CCE*/ Int) 
            }
        """.trimIndent()) { vm, frame ->
            frame.addVariable("x", MockValue.createValue("", vm))
        }
    }

    @Test
    fun testNull() {
        doTest("""
            fun main() {
                test("hello", null)
            }

            fun test(x: Any, y: String?) {
                <caret>println(x as? Int/*NULL*/)
                println(y/*NULL*/ ?: "oops")
            }
        """.trimIndent()) { vm, frame ->
            frame.addVariable("x", MockValue.createValue("xyz", vm))
            frame.addVariable(MockLocalVariable(vm, "y", vm.createReferenceType(String::class.java), null))
        }
    }

    @Test
    fun testEnum() {
        val text = """import java.lang.annotation.ElementType
                
                class Test {
                  fun test(t : ElementType) {
                    <caret>if (t == ElementType.PARAMETER/*FALSE*/) /*unreachable_start*/{}/*unreachable_end*/
                    if (t == ElementType.METHOD/*TRUE*/) {}
                  }
                }"""
        doTest(text) { vm, frame ->
            frame.addVariable("t", MockValue.createValue(ElementType.METHOD, ElementType::class.java, vm))
        }
    }

    @Test
    fun testInlineFunction() {
        val text = """
            fun main() {
                f1(12)
            }
            
            inline fun f1(x: Any) {
                <caret>when (x) {
                    is String/*FALSE*/ -> /*unreachable_start*/"String"/*unreachable_end*/
                    is Int/*TRUE*/ -> {
                        println("Int")
                        if (x > 0/*TRUE*/) println("positive")
                    }
                    else -> /*unreachable_start*/{
                        val xb = x as Boolean
                        println("Boolean")
                    }/*unreachable_end*/
                }
            }          
        """
        doTest(text) { vm, frame ->
            frame.addVariable("x${KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX}",
                              MockValue.createValue(12, Integer::class.java, vm))
        }
    }

    @Test
    fun testInlineFunctionMultiLevel() {
        val text = """
            fun main() {
                foo(::println)
            }
            
            inline fun foo(block: (String) -> Unit) {
                println("before")
                bar(block)
                println("after")
            }
            
            inline fun bar(block: (String) -> Unit) {
                val name = fetchName()
                <caret>if (name != ""/*TRUE*/) {
                    block(name)
                }
            }
            
            fun fetchName(): String = "name"          
        """
        doTest(text) { vm, frame ->
            frame.addVariable("${JvmAbi.LOCAL_VARIABLE_NAME_PREFIX_INLINE_FUNCTION}foo", MockIntegerValue(vm, 0))
            frame.addVariable("${JvmAbi.LOCAL_VARIABLE_NAME_PREFIX_INLINE_FUNCTION}bar", MockIntegerValue(vm, 0))
            frame.addVariable(
                "name${KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX}${KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX}",
                MockValue.createValue("name", String::class.java, vm)
            )
        }
    }

    @Test
    fun testInlineFunctionThis() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            
            fun main() {
                K2DfaAssistTest.Nested(-1).a()
            }
            
            class K2DfaAssistTest {
               class Nested(val x:Int) {
                  inline fun a() {
                    <caret>if (x > 0/*FALSE*/) /*unreachable_start*/{
            
                    }/*unreachable_end*/
                  }
               }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable(
                AsmUtil.INLINE_DECLARATION_SITE_THIS + KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX,
                MockValue.createValue(Nested(-1), vm))
        }
    }

    @Test
    fun testInlineFunctionMultiLevelThis() {
        val text = """
            fun main() {
                foo(::println)
            }
            
            inline fun foo(block: (String) -> Unit) {
                println("before")
                fetchName().bar(block)
                println("after")
            }
            
            inline fun String.bar(block: (String) -> Unit) {
                <caret>if(this != ""/*TRUE*/) {
                    block(this)
                }
            }
            
            fun fetchName(): String = "name" 
        """
        doTest(text) { vm, frame ->
            frame.addVariable("${JvmAbi.LOCAL_VARIABLE_NAME_PREFIX_INLINE_FUNCTION}foo", MockIntegerValue(vm, 0))
            frame.addVariable("${JvmAbi.LOCAL_VARIABLE_NAME_PREFIX_INLINE_FUNCTION}bar", MockIntegerValue(vm, 0))
            frame.addVariable(
                AsmUtil.INLINE_DECLARATION_SITE_THIS + KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX + KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX,
                MockValue.createValue("name", String::class.java, vm)
            )
        }
    }

    @Test
    fun testInlineFunctionGenericUnboxed() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            
            fun main() {
                inlineGeneric(42)
            }
            
            inline fun <T> inlineGeneric(par: T) {
                <caret>if (par is Int/*TRUE*/) println("Int")
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("par" + KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX, MockIntegerValue(vm, 42))
        }
    }

    @Test
    fun testInlineFunctionReceiverThis() {
        val text = """
            fun main() {
                "hello world".isLong()
            }
            
            inline fun String.isLong(): Boolean {
                <caret>return this.length > 5/*TRUE*/ && length > 16/*FALSE*/
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable(
                "\$this\$isLong${KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX}",
                MockValue.createValue("hello world", vm))
        }
    }

    @Test
    fun testNullableBoolean() {
        val text = """
            fun main() {
                callNullable(false, false)
            }
            
            fun callNullable(nullable: Boolean?, nonNullable: Boolean) {
                <caret>val abc = 123
                if (nullable/*FALSE*/!!) /*unreachable_start*/println("alfa")/*unreachable_end*/
                if (nullable/*FALSE*/) /*unreachable_start*/println("bravo")/*unreachable_end*/
                if (nonNullable/*FALSE*/) /*unreachable_start*/println("charlie")/*unreachable_end*/
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("nullable", MockValue.createValue(false, vm))
            frame.addVariable("nonNullable", MockBooleanValue(vm, false))
        }
    }

    @Test
    fun testInlineClass() {
        val text = """
            fun main() {
                InlineClass(true).foo(InlineClass(false))
            }
            
            @JvmInline
            value class InlineClass(val a: Boolean) {
                fun foo(other: InlineClass) {
                    <caret>if (a/*TRUE*/) println()
                    if (other.a/*FALSE*/) /*unreachable_start*/println()/*unreachable_end*/
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("arg0", MockBooleanValue(vm, true))
            frame.addVariable("other", MockBooleanValue(vm, false))
        }
    }

    @Test
    fun testInlineClassBoxing() {
        val text = """
            fun main() {
                InlineClass(12).foo(InlineClass(null))
            }
            
            @JvmInline
            value class InlineClass(val a: Int?) {
                fun foo(other: InlineClass) {
                    <caret>if (a == 12/*TRUE*/) println()
                    if (other.a == 13/*FALSE*/) /*unreachable_start*/println()/*unreachable_end*/
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("arg0", MockValue.createValue(12, Integer::class.java, vm))
            frame.addVariable(MockLocalVariable(vm, "other", vm.createReferenceType(Integer::class.java), null))
        }
    }

    @Test
    fun testInlineClassValueClassParameterNames() {
        val text = """
            fun main() {
                InlineClass(true).foo(InlineClass(false))
            }

            @JvmInline
            value class InlineClass(val a: Boolean) {
                fun foo(other: InlineClass) {
                    <caret>if (a/*TRUE*/) println()
                    if (other.a/*FALSE*/) /*unreachable_start*/println()/*unreachable_end*/
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$v\$c\$InlineClass\$\$this", MockBooleanValue(vm, true))
            frame.addVariable("\$v\$c\$InlineClass\$\$other", MockBooleanValue(vm, false))
        }
    }

    @Test
    fun testInlineClassValueClassParameterNamesWithUserArg0() {
        val text = """
            fun main() {
                InlineClass(true).foo()
            }

            @JvmInline
            value class InlineClass(val a: Boolean) {
                fun foo() {
                    val arg0 = false
                    <caret>if (a/*TRUE*/) println(arg0)
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$v\$c\$InlineClass\$\$this", MockBooleanValue(vm, true))
            frame.addVariable("arg0", MockBooleanValue(vm, false))
        }
    }

    @Test
    fun testInlineClassBoxingValueClassParameterNames() {
        val text = """
            fun main() {
                InlineClass(12).foo(InlineClass(null))
            }

            @JvmInline
            value class InlineClass(val a: Int?) {
                fun foo(other: InlineClass) {
                    <caret>if (a == 12/*TRUE*/) println()
                    if (other.a == 13/*FALSE*/) /*unreachable_start*/println()/*unreachable_end*/
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$v\$c\$InlineClass\$\$this", MockValue.createValue(12, Integer::class.java, vm))
            frame.addVariable(MockLocalVariable(vm, "\$v\$c\$InlineClass\$\$other", vm.createReferenceType(Integer::class.java), null))
        }
    }

    @Test
    fun testInlineClassExtensionReceiverValueClassParameterNames() {
        val text = """
            package pkg

            fun main() {
                InlineClass(true).foo(InlineClass(false))
            }

            @JvmInline
            value class InlineClass(val a: Boolean)

            fun InlineClass.foo(other: InlineClass) {
                <caret>if (a/*TRUE*/) println()
                if (other.a/*FALSE*/) /*unreachable_start*/println()/*unreachable_end*/
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$v\$c\$pkg\$_InlineClass\$\$\$this\$foo", MockBooleanValue(vm, true))
            frame.addVariable("\$v\$c\$pkg\$_InlineClass\$\$other", MockBooleanValue(vm, false))
        }
    }

    @Test
    fun testInlineClassInlineMemberValueClassParameterNames() {
        val text = """
            fun main() {
                InlineClass(true).foo()
            }

            @JvmInline
            value class InlineClass(val a: Boolean) {
                inline fun foo() {
                    <caret>if (a/*TRUE*/) println()
                }
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$v\$c\$InlineClass\$\$this${KotlinDebuggerConstants.INLINE_FUN_VAR_SUFFIX}", MockBooleanValue(vm, true))
        }
    }

    @Test
    fun testPlatformBooleanNull() {
        VfsTestUtil.createFile(projectFixture.get().sourceRoot, "AA.java", """
            public class AA {
                public static Boolean getBoolean() {
                    return null;
                }
            }""".trimIndent())
        val text = """
            fun main() {
                callNullable()
            }
            
            fun callNullable() {
                val nullable = AA.getBoolean()
                <caret>print("")
                if (nullable/*NPE*/) /*unreachable_start*/println("bravo")/*unreachable_end*/
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable(MockLocalVariable(vm, "nullable", vm.createReferenceType(java.lang.Boolean::class.java), null))
        }
    }

    @Test
    fun testInlineLambdaThis() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            
            class K2DfaAssistTest {
              class Nested(val x:Int)
            }
            
            fun useClazz(clazz: K2DfaAssistTest.Nested) {
                with(clazz) {
                    <caret>if (x > 3/*FALSE*/) /*unreachable_start*/println("hello")/*unreachable_end*/
                }
            }
            
            fun main() {
                useClazz(K2DfaAssistTest.Nested(1))
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$this\$useClazz_u24lambda_u240", MockValue.createValue(Nested(1), vm))
        }
    }

    @Test
    fun testInlineLambdaThisSmartCast() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            
            class K2DfaAssistTest {
              class Nested(val x:Int)
            }
            
            fun useClazz(clazz: Any) {
                with(clazz) {
                    if (this is K2DfaAssistTest.Nested) {
                        <caret>if (x > 3/*FALSE*/) /*unreachable_start*/println("hello")/*unreachable_end*/
                    }
                }
            }
            
            fun main() {
                useClazz(K2DfaAssistTest.Nested(1))
            }
        """
        doTest(text) { vm, frame ->
            frame.addVariable("\$this\$useClazz_u24lambda_u240", MockValue.createValue(Nested(1), vm))
        }
    }
    
    @Test
    fun testLambdaInsideInlineFunction() {
        val text = """
            inline fun useClazz(clazz: Any) {
                with(clazz) {
                    <caret>if (this is String/*TRUE*/) {
                        println("String")
                    }
                }
            }

            fun main() {
                useClazz("foo")
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("\$this\$useClazz_u24lambda_u240\$iv", MockValue.createValue("foo", String::class.java, vm))
        }
    }

    @Test
    fun testLambdaUsesInlineClass() {
        val text = """
            @JvmInline
            value class InlineClass(val i: Int)
            
            fun useInlineClass(ic: InlineClass) {
                with(ic) {
                    <caret>if (i > 3/*FALSE*/) /*unreachable_start*/println("hello")/*unreachable_end*/
                }
            }
            
            fun main() {
                useInlineClass(InlineClass(1))
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("\$this\$useInlineClass_yCnC9sY_u24lambda_u240", MockIntegerValue(vm, 1))
        }
    }

    @Test
    fun testJavaStaticField() {
        val text = """
            import java.io.File
            
            fun main() {
              <caret>sideEffect()
              if (File.separator == "!"/*FALSE*/) /*unreachable_start*/{
                println("unexpected")
              }/*unreachable_end*/
            }
        """.trimIndent()
        doTest(text) { _, _ -> }
    }

    @Test
    fun testSmartCastDoesNotAffectDebugging() {
        val text = """
            fun useNullable(clazz: Any?) {
                <caret>if (clazz == null/*TRUE*/) return
                /*unreachable_start*/with(clazz) {
                    if (/*unreachable_start*/this !is String/*unreachable_end*/) /*unreachable_start*/return/*unreachable_end*/
                    println(length)
                }/*unreachable_end*/
            }
            
            fun main() {
                useNullable(null)
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable(MockLocalVariable(vm, "clazz", vm.createReferenceType(Object::class.java), null))
        }
    }

    @Test
    fun testSmartCastDoesNotAffectDebugging2() {
        val text = """
            fun useNullable(clazz: Any?) {
                <caret>if (clazz == null/*FALSE*/) /*unreachable_start*/return/*unreachable_end*/
                with(clazz) {
                    if (this !is String) return
                    println(length)
                }
            }
            
            fun main() {
                useNullable("foo")
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("clazz", MockValue.createValue("foo", String::class.java, vm))
        }
    }
    
    @Test
    fun testGenericExtensionMethod() {
        val text = """
            fun <T> T.check() {
                <caret>val b = this is String/*TRUE*/
            }

            fun main() {
                "foo".check()
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("\$this\$check", MockValue.createValue("foo", String::class.java, vm))
        }
    }

    class Outer(@Suppress("unused") val outerName: String) {
        inner class `Mid$dle` {
            inner class Inner
        }
    }

    @Test
    fun testInnerClass() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            class K2DfaAssistTest {
                class Outer(val outerName: String) {
                    inner class `Mid${'$'}dle` {
                        inner class Inner {
                            fun innerFun() {
                                <caret>if (outerName == ""/*FALSE*/) /*unreachable_start*/println("outerName is empty")/*unreachable_end*/
                                if (outerName == "foo"/*TRUE*/) println("outerName is foo")
                            }
                        }
                    }
                }
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            val o = Outer("foo").`Mid$dle`().Inner()
            frame.setThisValue(MockObjectReference.createObjectReference(o, o.javaClass, vm))
        }
    }

    @Test
    fun testLambdaCapture() {
        val text = """
            fun compareUsingLambda(a: Int, b: Int) {
                val lam = { it: Int ->
                    <caret>if (it > a/*TRUE*/) println("bigger")
                }
                lam(b)
            }

            fun main() {
                compareUsingLambda(1, 2)
            }
        """.trimIndent()
        // This test is for Kotlin code compiled for K2 only
        // While K1-compiled code should also be supported, we have no test for it
        doTest(text) { vm, frame ->
            frame.addVariable("it", MockIntegerValue(vm, 2))
            frame.addVariable("\$a", MockIntegerValue(vm,  1))
        }
    }

    @Test
    fun testFunCapture() {
        val text = """
            fun main() {
                test(1)
            }
            
            fun test(i: Int) {
                block2 {
                    block(fun() {
                        <caret>if (i > 0/*TRUE*/) {
                            print("foo")
                        }
                    })
                }
            }
            
            fun block2(block: () -> Unit) {
                block()
            }
            
            inline fun block(block: () -> Unit) {
                block()
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("\$i", MockIntegerValue(vm,  1))
        }
    }

    @Test
    fun testLambdaArgCapture() {
        val text = """
            fun main() {
                test(1)
            }
            
            fun test(i: Int) {
                block2 {
                    block({
                        <caret>if (i > 0/*TRUE*/) {
                            print("foo")
                        }
                    })
                }
            }
            
            fun block2(block: () -> Unit) {
                block()
            }
            
            inline fun block(block: () -> Unit) {
                block()
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("\$i", MockIntegerValue(vm,  1))
        }
    }

    @JvmInline
    value class ValueInt(val i: Int)
    
    @Test
    fun testIsValueClass() {
        val text = """
            package org.jetbrains.kotlin.idea.k2.debugger.test
            
            class K2DfaAssistTest {
                @JvmInline
                value class ValueInt(val i: Int)
    
                fun test(boxed: Any) {
                    <caret>if (boxed is ValueInt && boxed.i > 0/*TRUE*/) println()
    
                    println("hello")
                    println("why")
                    println("i am")
                    println("grayed out")
                }
            }
        """.trimIndent()
        doTest(text) { vm, frame ->
            frame.addVariable("boxed", MockIntegerValue(vm, 42))
        }
    }

    private fun doTest(text: String, mockValues: BiConsumer<MockVirtualMachine, MockStackFrame>) {
        dfaAssist.doTest(text, mockValues, "Test.kt")
    }
}