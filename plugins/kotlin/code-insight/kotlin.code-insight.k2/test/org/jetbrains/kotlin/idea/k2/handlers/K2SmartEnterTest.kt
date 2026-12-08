// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.handlers

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.junit.jupiter.api.Test

@TestApplication
class K2SmartEnterTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testIfCondition(): Unit = doFunTest(
        """
            if <caret>
            """,
        """
            if (<caret>) {
            }
            """
    )

    @Test
    fun testIfCondition2(): Unit = doFunTest(
        """
            if<caret>
            """,
        """
            if (<caret>) {
            }
            """
    )

    @Test
    fun testIfWithFollowingCode(): Unit = doFunTest(
        """
            if<caret>

            return true
            """,
        """
            if (<caret>) {
            }

            return true
            """
    )

    @Test
    fun testIfCondition3(): Unit = doFunTest(
        """
            if (<caret>
            """,
        """
            if (<caret>) {
            }
            """
    )

    @Test
    fun testIfCondition4(): Unit = doFunTest(
        """
            if (true<caret>) {
            }
            """,
        """
            if (true) {
                <caret>
            }
            """
    )

    @Test
    fun testIfCondition5(): Unit = doFunTest(
        """
            if (true) {<caret>
            """,
        """
            if (true) {
                <caret>
            }
            """
    )

    @Test
    fun testIfCondition6(): Unit = doFunTest(
        """
            if (true<caret>) {
                println()
            }
            """,
        """
            if (true) {
                <caret>
                println()
            }
            """
    )

    @Test
    fun testIfCondition7(): Unit = doFunTest(
        """
            if<caret>
        
            if (true && 
                false
            ) return
            """,
        """
            if (<caret>) {
            }
        
            if (true && 
                false
            ) return
            """
    )

    @Test
    fun testIfThenOneLine1(): Unit = doFunTest(
        """
            if (true) println()<caret>
            """,
        """
            if (true) println()
            <caret>
            """
    )

    @Test
    fun testIfThenOneLine2(): Unit = doFunTest(
        """
            if (true) <caret>println()
            """,
        """
            if (true) println()
            <caret>
            """
    )

    @Test
    fun testIfThenOneLine3(): Unit = doFunTest(
        """
            if (true &&
                false
            ) <caret>println()
            """,
        """
            if (true &&
                false
            ) println()
            <caret>
            """
    )

    @Test
    fun testIfThenMultiLine1(): Unit = doFunTest(
        """
            if (true)
                println()<caret>
            """,
        """
            if (true)
                println()
            <caret>
            """
    )

    @Test
    fun testIfThenMultiLine2(): Unit = doFunTest(
        """
            if (true)
                println()<caret>
            """,
        """
            if (true)
                println()
            <caret>
            """
    )

    // TODO: indent for println
    @Test
    fun testIfThenMultiLine3(): Unit = doFunTest(
        """
            if (true<caret>)
                println()
            """,
        """
            if (true) {
                <caret>
            }
                println()
            """
    )

    @Test
    fun testIfWithReformat(): Unit = doFunTest(
        """
            if     (true<caret>) {
            }
            """,
        """
            if (true) {
                <caret>
            }
            """
    )

    @Test
    fun testElse(): Unit = doFunTest(
        """
            if (true) {
            } else<caret>
            """,
        """
            if (true) {
            } else {
                <caret>
            }
            """
    )

    @Test
    fun testElseOneLine1(): Unit = doFunTest(
        """
            if (true) {
            } else println()<caret>
            """,
        """
            if (true) {
            } else println()
            <caret>
            """
    )

    @Test
    fun testElseOneLine2(): Unit = doFunTest(
        """
            if (true) {
            } else <caret>println()
            """,
        """
            if (true) {
            } else println()
            <caret>
            """
    )

    @Test
    fun testElseTwoLines1(): Unit = doFunTest(
        """
            if (true) {
            } else
                <caret>println()
            """,
        """
            if (true) {
            } else
                println()
            <caret>
            """
    )

    @Test
    fun testElseTwoLines2(): Unit = doFunTest(
        """
            if (true) {
            } else
                println()<caret>
            """,
        """
            if (true) {
            } else
                println()
            <caret>
            """
    )

    // TODO: remove space in expected data
    @Test
    fun testElseWithSpace(): Unit = doFunTest(
        """
            if (true) {
            } else <caret>
            """,
        """
            if (true) {
            } else {
                <caret>
            }${' '}
            """
    )


    @Test
    fun testWhile(): Unit = doFunTest(
        """
            while <caret>
            """,
        """
            while (<caret>) {
            }
            """
    )

    @Test
    fun testWhile2(): Unit = doFunTest(
        """
            while<caret>
            """,
        """
            while (<caret>) {
            }
            """
    )

    @Test
    fun testWhile3(): Unit = doFunTest(
        """
            while (<caret>
            """,
        """
            while (<caret>) {
            }
            """
    )

    @Test
    fun testWhile4(): Unit = doFunTest(
        """
            while (true<caret>) {
            }
            """,
        """
            while (true) {
                <caret>
            }
            """
    )

    @Test
    fun testWhile5(): Unit = doFunTest(
        """
            while (true) {<caret>
            """,
        """
            while (true) {
                <caret>
            }
            """
    )

    @Test
    fun testWhile6(): Unit = doFunTest(
        """
            while (true<caret>) {
                println()
            }
            """,
        """
            while (true) {
                <caret>
                println()
            }
            """
    )

    @Test
    fun testWhile7(): Unit = doFunTest(
        """
            while ()<caret>
            """,
        """
            while (<caret>) {
            }
            """
    )

    @Test
    fun testWhileSingle(): Unit = doFunTest(
        """
            <caret>while    (true) println()
            """,
        """
            while (true) println()
            <caret>
            """
    )

    @Test
    fun testWhileMultiLine1(): Unit = doFunTest(
        """
            while (true)
                println()<caret>
            """,
        """
            while (true)
                println()
            <caret>
            """
    )

    @Test
    fun testWhileMultiLine2(): Unit = doFunTest(
        """
            while (<caret>true)
                println()
            """,
        """
            while (true) {
                <caret>
            }
                println()
            """
    )

    @Test
    fun testForStatement(): Unit = doFunTest(
        """
            for <caret>
            """,
        """
            for (<caret>) {
            }
            """
    )

    @Test
    fun testForStatement2(): Unit = doFunTest(
        """
            for<caret>
            """,
        """
            for (<caret>) {
            }
            """
    )

    @Test
    fun testForStatement4(): Unit = doFunTest(
        """
            for (i in 1..10<caret>) {
            }
            """,
        """
            for (i in 1..10) {
                <caret>
            }
            """
    )

    @Test
    fun testForStatement5(): Unit = doFunTest(
        """
            for (i in 1..10) {<caret>
            """,
        """
            for (i in 1..10) {
                <caret>
            }
            """
    )

    @Test
    fun testForStatement6(): Unit = doFunTest(
        """
            for (i in 1..10<caret>) {
                println()
            }
            """,
        """
            for (i in 1..10) {
                <caret>
                println()
            }
            """
    )

    @Test
    fun testForStatementSingle(): Unit = doFunTest(
        """
            for (i in 1..10<caret>) println()
            """,
        """
            for (i in 1..10) println()
            <caret>
            """
    )

    @Test
    fun testForStatementSingleEmpty(): Unit = doFunTest(
        """
            for (<caret>) println()
            """,
        """
            for (<caret>) println()
            """
    )

    @Test
    fun testForStatementOnLoopParameter(): Unit = doFunTest(
        """
            for (som<caret>e)
            println()
            """,
        """
            for (some) {
                <caret>
            }
            println()
            """
    )

    @Test
    fun testForMultiLine1(): Unit = doFunTest(
        """
            for (i in 1..10<caret>)
                println()
            """,
        """
            for (i in 1..10) {
                <caret>
            }
                println()
            """
    )

    @Test
    fun testForMultiLine2(): Unit = doFunTest(
        """
            for (i in 1..10)
                println()<caret>
            """,
        """
            for (i in 1..10)
                println()
            <caret>
            """
    )

    @Test
    fun testWhen(): Unit = doFunTest(
        """
            when <caret>
            """,
        """
            when {
                <caret>
            }
            """
    )

    @Test
    fun testWhen1(): Unit = doFunTest(
        """
            when<caret>
            """,
        """
            when {
                <caret>
            }
            """
    )

    @Test
    fun testWhen2(): Unit = doFunTest(
        """
            when (true<caret>) {
            }
            """,
        """
            when (true) {
                <caret>
            }
            """
    )

    @Test
    fun testWhen3(): Unit = doFunTest(
        """
            when (true) {<caret>
            """,
        """
            when (true) {
                <caret>
            }
            """
    )

    @Test
    fun testWhen4(): Unit = doFunTest(
        """
            when (true<caret>) {
                false -> println("false")
            }
            """,
        """
            when (true) {
                <caret>
                false -> println("false")
            }
            """
    )

    @Test
    fun testWhen5(): Unit = doFunTest(
        """
            when (<caret>)
            """,
        """
            when (<caret>) {
            }
            """
    )

    @Test
    fun testWhen6(): Unit = doFunTest(
        """
            when (true<caret>)
            """,
        """
            when (true) {
                <caret>
            }
            """
    )

    // Check that no addition {} inserted
    @Test
    fun testWhenBadParsed(): Unit = doFunTest(
        """
            when ({<caret>
            }
            """,
        """
            when ({
                <caret>
            }
            """
    )

    @Test
    fun testWhenEntry(): Unit = doFunTest(
        """
            when (i) {
                1<caret>
            }
            """,
        """
            when (i) {
                1 -> {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testWhenEntryWithSomeConditions(): Unit = doFunTest(
        """
            when (i) {
                1, 2<caret>, 3
            }
            """,
        """
            when (i) {
                1, 2, 3 -> {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testWhenEntryWithSpaces(): Unit = doFunTest(
        """
            when (i) {
                1 <caret>
            }
            """,
        """
            when (i) {
                1 -> {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testWhenEntryWithArrow(): Unit = doFunTest(
        """
            when (i) {
                1 -><caret>
            }
            """,
        """
            when (i) {
                1 -> {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testWhenEntryWithArrowAndSpaces(): Unit = doFunTest(
        """
            when (i) {
                1 -> <caret>
            }
            """,
        """
            when (i) {
                1 -> {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testWhenEntryWithError(): Unit = doFunTest(
        """
            when (i) {
                1 -<caret>
            }
            """,
        """
            when (i) {
                1 -
                        <caret>
            }
            """
    )

    @Test
    fun testDoWhile(): Unit = doFunTest(
        """
            do <caret>
            """,
        """
            do {
            } while (<caret>)${' '}
            """
    )

    @Test
    fun testDoWhile2(): Unit = doFunTest(
        """
            do<caret>
            """,
        """
            do {
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile3(): Unit = doFunTest(
        """
            do<caret> {
                println(hi)
            }
            """,
        """
            do {
                println(hi)
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile5(): Unit = doFunTest(
        """
            do<caret> {
            } while ()
            """,
        """
            do {
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile6(): Unit = doFunTest(
        """
            do<caret> {
            } while (true)
            """,
        """
            do {
                <caret>
            } while (true)
            """
    )

    @Test
    fun testDoWhile7(): Unit = doFunTest(
        """
            do {
            } <caret>while (true)
            """,
        """
            do {
                <caret>
            } while (true)
            """
    )

    @Test
    fun testDoWhile8(): Unit = doFunTest(
        """
            do {
            } while (<caret>true)
            """,
        """
            do {
                <caret>
            } while (true)
            """
    )

    @Test
    fun testDoWhile9(): Unit = doFunTest(
        """
            do while<caret>
            """,
        """
            do {
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile10(): Unit = doFunTest(
        """
            do while (true<caret>)
            """,
        """
            do {
                <caret>
            } while (true)
            """
    )

    @Test
    fun testDoWhile11(): Unit = doFunTest(
        """
            do {
                println("some")
            } while<caret>
            """,
        """
            do {
                println("some")
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile12(): Unit = doFunTest(
        """
            do {
                println("some")
            } while (true<caret>
            """,
        """
            do {
                <caret>
                println("some")
            } while (true
            """
    )

    @Test
    fun testDoWhile13(): Unit = doFunTest(
        """
            do<caret>
            println("some")
            """,
        """
            do {
                println("some")
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhile14(): Unit = doFunTest(
        """
            do <caret>
            println("some")
            """,
        """
            do {
                println("some")
            } while (<caret>)
            """
    )

    @Test
    fun testDoWhileOneLine1(): Unit = doFunTest(
        """
            do println("some") while (true<caret>)
            println("hi")
            """,
        """
            do println("some") while (true)
            <caret>
            println("hi")
            """
    )

    @Test
    fun testDoWhileOneLine2(): Unit = doFunTest(
        """
            do <caret>println("some") while (true)
            println("hi")
            """,
        """
            do println("some") while (true)
            <caret>
            println("hi")
            """
    )

    @Test
    fun testDoWhileMultiLine1(): Unit = doFunTest(
        """
            do
                println()<caret>
            while (true)
            """,
        """
            do
                println()
                <caret>
            while (true)
            """
    )

    @Test
    fun testDoWhileMultiLine2(): Unit = doFunTest(
        """
            do<caret>
                println()
            while (true)
            """,
        """
            do {
                <caret>
                println()
            } while (true)
            """
    )

    @Test
    fun testDoWhileMultiLine3(): Unit = doFunTest(
        """
            do
                println()
            while <caret>(true)
            """,
        """
            do {
                <caret>
                println()
            } while (true)
            """
    )

    @Test
    fun testFunBody(): Unit = doFileTest(
        """
            fun test<caret>()
            """,
        """
            fun test() {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody1(): Unit = doFileTest(
        """
            fun test<caret>
            """,
        """
            fun test() {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody2(): Unit = doFileTest(
        """
            fun (p: Int, s: String<caret>
            """,
        """
            fun(p: Int, s: String) {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody3(): Unit = doFileTest(
        """
            interface Some {
                fun (<caret>p: Int)
            }
            """,
        """
            interface Some {
                fun(p: Int)
                <caret>
            }
            """
    )

    @Test
    fun testFunBody4(): Unit = doFileTest(
        """
            class Some {
                abstract fun (<caret>p: Int)
            }
            """,
        """
            class Some {
                abstract fun(p: Int)
                <caret>
            }
            """
    )

    @Test
    fun testFunBody5(): Unit = doFileTest(
        """
            class Some {
                fun test(<caret>p: Int) = 1
            }
            """,
        """
            class Some {
                fun test(p: Int) = 1
                <caret>
            }
            """
    )

    @Test
    fun testFunBody6(): Unit = doFileTest(
        """
            fun test(<caret>p: Int) {
            }
            """,
        """
            fun test(p: Int) {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody7(): Unit = doFileTest(
        """
            trait T

            fun <U> other() where U: T<caret>
            """,
        """
            trait T

            fun <U> other() where U : T {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody8(): Unit = doFileTest(
        """
            fun Int.other<caret>
            """,
        """
            fun Int.other() {
                <caret>
            }
            """
    )

    @Test
    fun testFunBody9(): Unit = doFileTest(
        """
            fun test(){<caret>}
            """,
        """
            fun test() {}
            <caret>
            """
    )

    @Test
    fun testInLambda1(): Unit = doFunTest(
        """
            some {
                p -><caret>
            }
            """,
        """
            some {
                p ->
                <caret>
            }
            """
    )

    @Test
    fun testInLambda2(): Unit = doFunTest(
        """
            some { p<caret> ->
            }
            """,
        """
            some { p ->
                <caret>
            }
            """
    )

    @Test
    fun testInLambda3(): Unit = doFunTest(
        """
            some { (<caret>p: Int) : Int ->
            }
            """,
        """
            some { (p: Int) : Int ->
                <caret>
            }
            """
    )

    @Test
    fun testInLambda4(): Unit = doFunTest(
        """
            some {
                (p: <caret>Int) : Int ->
            }
            """,
        """
            some {
                (p: Int) : Int ->
                <caret>
            }
            """
    )

    @Test
    fun testSetter1(): Unit = doFileTest(
        """
            var a : Int = 0
                set<caret>
            """,
        """
            var a : Int = 0
                set
            <caret>
            """
    )

    @Test
    fun testSetter2(): Unit = doFileTest(
        """
            var a : Int = 0
                set(<caret>
            """,
        """
            var a : Int = 0
                set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetter3(): Unit = doFileTest(
        """
            var a : Int = 0
                set(<caret>)
            """,
        """
            var a : Int = 0
                set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetter4(): Unit = doFileTest(
        """
            var a : Int = 0
                set(v<caret>)
            """,
        """
            var a : Int = 0
                set(v) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetter5(): Unit = doFileTest(
        """
            var a : Int = 0
                set(<caret>) {
                }
            """,
        """
            var a : Int = 0
                set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetter6(): Unit = doFileTest(
        """
            var a : Int = 0
                set(v<caret>) {
                }
            """,
        """
            var a : Int = 0
                set(v) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetter7(): Unit = doFileTest(
        """
            var a : Int = 0
                set(value){<caret>}
            """,
        """
            var a : Int = 0
                set(value) {}
            <caret>
            """
    )

    @Test
    fun testSetterPrivate1(): Unit = doFileTest(
        """
            var a : Int = 0
                private set<caret>
            """,
        """
            var a : Int = 0
                private set
            <caret>
            """
    )

    @Test
    fun testSetterPrivate2(): Unit = doFileTest(
        """
            var a : Int = 0
                private set(<caret>
            """,
        """
            var a : Int = 0
                private set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetterPrivate3(): Unit = doFileTest(
        """
            var a : Int = 0
                private set(<caret>)
            """,
        """
            var a : Int = 0
                private set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetterPrivate4(): Unit = doFileTest(
        """
            var a : Int = 0
                private set(v<caret>)
            """,
        """
            var a : Int = 0
                private set(v) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetterPrivate5(): Unit = doFileTest(
        """
            var a : Int = 0
                private set(<caret>) {
                }
            """,
        """
            var a : Int = 0
                private set(value) {
                    <caret>
                }
            """
    )

    @Test
    fun testSetterPrivate6(): Unit = doFileTest(
        """
            var a : Int = 0
                private set(v<caret>) {
                }
            """,
        """
            var a : Int = 0
                private set(v) {
                    <caret>
                }
            """
    )

    @Test
    fun testGetter1(): Unit = doFileTest(
        """
            var a: Int = 0
                get<caret>
        """
        ,
        """
            var a: Int = 0
                get
            <caret>
            """
    )

    @Test
    fun testGetter2(): Unit = doFileTest(
        """
            var a: Int = 0
                get(<caret>
            """
        ,
        """
            var a: Int = 0
                get() {
                    <caret>
                }
            """
    )

    @Test
    fun testGetter3(): Unit = doFileTest(
        """
            var a: Int = 0
                get(<caret>)
            """
        ,
        """
            var a: Int = 0
                get() {
                    <caret>
                }
            """
    )

    @Test
    fun testGetter4(): Unit = doFileTest(
        """
            var a: Int = 0
                get(<caret>) = 1
            """
        ,
        """
            var a: Int = 0
                get() = 1
            <caret>
            """
    )

    @Test
    fun testGetter5(): Unit = doFileTest(
        """
            var a: Int = 0
                get(<caret>) {
                    return 1
                }
            """
        ,
        """
            var a: Int = 0
                get() {
                    <caret>
                    return 1
                }
            """
    )

    @Test
    fun testTryBody(): Unit = doFunTest(
        """
            try<caret>
            """,
        """
            try {
                <caret>
            }
            """
    )

    @Test
    fun testCatchBody(): Unit = doFunTest(
        """
            try {
            } catch(e: Exception) <caret>
            """,
        """
            try {
            } catch (e: Exception) {
                <caret>
            }${" "}
            """
    )

    @Test
    fun testCatchParameter1(): Unit = doFunTest(
        """
            try {
            } catch<caret>
            """,
        """
            try {
            } catch (<caret>) {
            }
            """
    )

    @Test
    fun testCatchParameter2(): Unit = doFunTest(
        """
            try {
            } catch(<caret>
            """,
        """
            try {
            } catch (<caret>) {
            }
            """
    )

    @Test
    fun testCatchParameter3(): Unit = doFunTest(
        """
            try {
            } catch(<caret> {}
            """,
        """
            try {
            } catch (<caret>) {
            }
            """
    )

    @Test
    fun testCatchParameter4(): Unit = doFunTest(
        """
            try {
            } catch(e: Exception<caret>
            """,
        """
            try {
            } catch (e: Exception) {
                <caret>
            }
            """
    )

    @Test
    fun testFinallyBody(): Unit = doFunTest(
        """
            try {
            } catch(e: Exception) {
            } finally<caret>
            """,
        """
            try {
            } catch (e: Exception) {
            } finally {
                <caret>
            }
            """
    )

    @Test
    fun testClassInit(): Unit = doFileTest(
        """
            class Foo {
                init<caret>
            }
            """,
        """
            class Foo {
                init {
                    <caret>
                }
            }
            """
    )

    @Test
    fun testEmptyLine(): Unit = doFileTest(
        """fun foo() {}
<caret>""",
        """fun foo() {}

<caret>"""
    )

    @Test
    fun testValueArgumentList1(): Unit = doFileTest(
        """
        fun foo(i: Int) = 1
        fun test1() {
            foo(1<caret>
        }
        """,
        """
        fun foo(i: Int) = 1
        fun test1() {
            foo(1)<caret>
        }
        """
    )

    @Test
    fun testValueArgumentList2(): Unit = doFileTest(
        """
        fun foo(i: Int) = 1
        fun test2() {
            foo(foo(1<caret>
        }
        """,
        """
        fun foo(i: Int) = 1
        fun test2() {
            foo(foo(1))<caret>
        }
        """
    )

    @Test
    fun testValueArgumentList3(): Unit = doFileTest(
        """
        fun foo(i: Int) = 1
        fun test3() {
            foo(<caret>
        }
        """,
        """
        fun foo(i: Int) = 1
        fun test3() {
            foo(<caret>)
        }
        """
    )

    @Test
    fun testValueArgumentList4(): Unit = doFileTest(
        """
        fun foo(i: Int) = 1
        fun test4() {
            foo(1,<caret>
        }
        """,
        """
        fun foo(i: Int) = 1
        fun test4() {
            foo(1<caret>)
        }
        """
    )

    @Test
    fun testValueArgumentList5(): Unit = doFileTest(
        """
        class Foo(i: Int)
        fun test5() {
            Foo(1<caret>
        }
        """,
        """
        class Foo(i: Int)
        fun test5() {
            Foo(1)<caret>
        }
        """
    )

    @Test
    fun testValueArgumentList6(): Unit = doFileTest(
        """
        fun foo(s: String) = 1
        fun test() {
            foo(""<caret>
            val aValue = ""
        }
        """,
        """
        fun foo(s: String) = 1
        fun test() {
            foo("")<caret>
            val aValue = ""
        }
        """
    )

    @Test
    fun testValueArgumentList7(): Unit = doFileTest(
        """
        fun test() {
            String.to("123"<caret>
            val aValue = ""
        }
        """,
        """
        fun test() {
            String.to("123")
            <caret>
            val aValue = ""
        }
        """
    )

    @Test
    fun testClassBodyHasInitializedSuperType(): Unit = doFileTest(
        """
            open class A
            class B : A()<caret>
        """,
        """
            open class A
            class B : A() {
                <caret>
            }
        """
    )

    @Test
    fun testObjectExpressionBody1(): Unit = doFileTest(
        """
            interface I
            val a = object : I<caret>
            """,
        """
            interface I
            val a = object : I {
                <caret>
            }
            """
    )

    @Test
    fun testObjectExpressionBody2(): Unit = doFileTest(
        """
            interface I
            val a = object : I<caret>

            val b = ""
            """,
        """
            interface I
            val a = object : I {
                <caret>
            }

            val b = ""
            """
    )

    @Test
    fun testClassBodyHasNotInitializedJavaInterfaceSuperType(): Unit = doFileTest(
        before = """
                    class A : I<caret>
                """,
        after = """
                    class A : I {
                        <caret>
                    }
                """,
        javaFile = """
                    interface I {}
                """
    )

    @Test
    fun testClassBody1(): Unit = doFileTest(
        """
            class Foo<caret>
            """,
        """
            class Foo {
                <caret>
            }
            """
    )

    @Test
    fun testClassBody2(): Unit = doFileTest(
        """
            class <caret>Foo
            """,
        """
            class Foo {
                <caret>
            }
            """
    )

    @Test
    fun testExtensionLambdaParam(): Unit = doFileTest(
        """
            fun foo(a: Any, block: Any.() -> Unit) {
            }
            fun test() {
                foo(Any()<caret>)
            }
            """,
        """
            fun foo(a: Any, block: Any.() -> Unit) {
            }
            fun test() {
                foo(Any()) { <caret>}
            }
            """
    )

    @Test
    fun testLambdaExistingArgument(): Unit = doFileTest(
        before = """
            fun foo(bool: Boolean) {
                if (bool) <caret>
                bar {}
            }
            fun bar(a: Int = 5, d: () -> Unit) {}
        """,
        after = """
            fun foo(bool: Boolean) {
                if (bool) {
                    
                } 
                bar {}
            }
            fun bar(a: Int = 5, d: () -> Unit) {}
        """
    )

    @Test
    fun testClassBodyHasNotInitializedAbstractJavaClassSuperType(): Unit = doFileTest(
        before = """
                    class A : C<caret>
                """,
        after = """
                    class A : C() {
                        <caret>
                    }
                """,
        javaFile = """
                    abstract class C {}
                """
    )

    @Test
    fun testClassBodyHasNotInitializedSuperType(): Unit = doFileTest(
        """
            open class A
            class B : A<caret>
        """,
        """
            open class A
            class B : A() {
                <caret>
            }
        """
    )

    @Test
    fun testClassBodyHasNotInitializedJavaInterfaceAndClassSuperType(): Unit = doFileTest(
        before = """
                    class A : C, I<caret>
                """,
        after = """
                    class A : C(), I {
                        <caret>
                    }
                """,
        javaFile = """
                    interface I {}
                    class C {}
                """
    )

    @Test
    fun testClassBodyHasNotInitializedJavaClassSuperType(): Unit = doFileTest(
        before = """
                    class A : C<caret>
                """,
        after = """
                    class A : C() {
                        <caret>
                    }
                """,
        javaFile = """
                    class C {}
                """
    )

    @Test
    fun testClassBodyHasNotInitializedSuperType2(): Unit = doFileTest(
        """
            sealed class A(val s: String)
            class B : A<caret>
        """,
        """
            sealed class A(val s: String)
            class B : A() {
                <caret>
            }
        """
    )

    @Test
    fun testClassBodyHasNotInitializedSuperType3(): Unit = doFileTest(
        """
            interface I
            interface J
            abstract class A
            class B : I, A, J<caret>
        """,
        """
            interface I
            interface J
            abstract class A
            class B : I, A(), J {
                <caret>
            }
        """
    )

    @Test
    fun testLambdaParam(): Unit = doFileTest(
        """
            fun foo(a: Any, block: () -> Unit) {
            }
            fun test() {
                foo(Any()<caret>)
            }
            """,
        """
            fun foo(a: Any, block: () -> Unit) {
            }
            fun test() {
                foo(Any()) { <caret>}
            }
            """
    )

    private fun doFunTest(before: String, after: String) {
        fun String.withFunContext(): String {
            val bodyText = "//----\n${this.trimIndent()}\n//----"
            val withIndent = bodyText.prependIndent("    ")

            return "fun method() {\n$withIndent\n}"
        }

        doTest(before.withFunContext(), after.withFunContext())
    }

    private fun doFileTest(before: String, after: String, javaFile: String = "") {
        if (javaFile.isNotEmpty()) myFixture.configureByText(JavaFileType.INSTANCE, javaFile.trimIndent().removeFirstEmptyLines())
        doTest(before.trimIndent().removeFirstEmptyLines(), after.trimIndent().removeFirstEmptyLines())
    }

    private fun doTest(before: String, after: String) {
        myFixture.configureByText(KotlinFileType.INSTANCE, before)
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_COMPLETE_STATEMENT)
        myFixture.checkResult(after)
    }

    private fun String.removeFirstEmptyLines() = this.split("\n").dropWhile { it.isEmpty() }.joinToString(separator = "\n")

    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }
}