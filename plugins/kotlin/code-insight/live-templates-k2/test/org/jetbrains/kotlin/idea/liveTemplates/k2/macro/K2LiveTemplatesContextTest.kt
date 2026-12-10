// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.liveTemplates.k2.macro

import com.intellij.codeInsight.template.impl.TemplateContextTypes
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.Comment
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.Expression
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.Generic
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.ObjectDeclaration
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.Statement
import org.jetbrains.kotlin.idea.liveTemplates.KotlinTemplateContextType.TopLevel
import org.jetbrains.kotlin.idea.test.kotlinTestDataFixture
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Test

@TestApplication
@TestRoot("code-insight/live-templates-k2")
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/code-insight/live-templates-k2")
@TestMetadata("testData/context")
class K2LiveTemplatesContextTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture()
    }

    private val testData by kotlinTestDataFixture(projectFixture)

    @Test
    @TestMetadata("InDocComment.kt")
    fun testInDocComment() {
        assertInContexts(Generic::class.java, Comment::class.java)
    }

    @Test
    @TestMetadata("TopLevel.kt")
    fun testTopLevel() {
        assertInContexts(Generic::class.java, TopLevel::class.java)
    }

    @Test
    @TestMetadata("InExpression.kt")
    fun testInExpression() {
        assertInContexts(Generic::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("AnonymousObject.kt")
    fun testAnonymousObject() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java)
    }

    @Test
    @TestMetadata("CompanionObject.kt")
    fun testCompanionObject() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java, ObjectDeclaration::class.java)
    }

    @Test
    @TestMetadata("LocalObject.kt")
    fun testLocalObject() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java, ObjectDeclaration::class.java)
    }

    @Test
    @TestMetadata("ObjectInClass.kt")
    fun testObjectInClass() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java, ObjectDeclaration::class.java)
    }

    @Test
    @TestMetadata("ObjectInObject.kt")
    fun testObjectInObject() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java, ObjectDeclaration::class.java)
    }

    @Test
    @TestMetadata("TopLevelObject.kt")
    fun testTopLevelObject() {
        assertInContexts(Generic::class.java, KotlinTemplateContextType.Class::class.java, ObjectDeclaration::class.java)
    }

    @Test
    @TestMetadata("StatementInBlock.kt")
    fun testStatementInBlock() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInDoWhile.kt")
    fun testStatementInDoWhile() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInFor.kt")
    fun testStatementInFor() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInIfElse.kt")
    fun testStatementInIfElse() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInIfThen.kt")
    fun testStatementInIfThen() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInWhile.kt")
    fun testStatementInWhile() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    @Test
    @TestMetadata("StatementInWhen.kt")
    fun testStatementInWhen() {
        assertInContexts(Generic::class.java, Statement::class.java, Expression::class.java)
    }

    private fun assertInContexts(vararg expectedContexts: Class<out KotlinTemplateContextType>) {
        val myFixture = testData.fixture
        testData.configureByDefaultFile()
        val allContexts = TemplateContextTypes.getAllContextTypes().filterIsInstance<KotlinTemplateContextType>()
        val enabledContexts = runReadActionBlocking {
            allContexts.filter { it.isInContext(myFixture.file, myFixture.caretOffset) }.map { it::class.java }
        }
        assertThat(enabledContexts).containsExactlyInAnyOrder(*expectedContexts)
    }
}
