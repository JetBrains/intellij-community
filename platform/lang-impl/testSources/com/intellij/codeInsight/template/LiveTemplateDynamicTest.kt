// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template

import com.intellij.codeInsight.template.impl.MacroCallNode
import com.intellij.codeInsight.template.impl.TemplateImpl
import com.intellij.codeInsight.template.impl.TemplateSettings
import com.intellij.codeInsight.template.impl.VariableNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class LiveTemplateDynamicTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @Test
  fun testRegisterMacro() {
    val template = TemplateManager.getInstance(projectFixture.get()).createTemplate("foo", "user", "\$FOO\$")
    template.addVariable("FOO", "foobar", "foobar", false)
    TemplateSettings.getInstance().addTemplate(template)
    Disposer.register(testRootDisposable, Disposable { TemplateSettings.getInstance().removeTemplate(template) })

    val variable = (template as TemplateImpl).variables.first()
    assertTrue(variable.expression is VariableNode)
    assertTrue(variable.defaultValueExpression is VariableNode)

    val disposable = Disposer.newDisposable()
    Disposer.register(testRootDisposable, disposable)
    Macro.EP_NAME.point.registerExtension(FooBarMacro(), disposable)
    assertTrue(variable.expression is MacroCallNode)
    assertTrue(variable.defaultValueExpression is MacroCallNode)

    Disposer.dispose(disposable)
    assertTrue(variable.expression is VariableNode)
    assertTrue(variable.defaultValueExpression is VariableNode)
  }

  private class FooBarMacro : Macro() {
    override fun getName(): String = "foobar"

    override fun getPresentableName(): String = "Foo Bar"


    override fun calculateResult(params: Array<out Expression>, context: ExpressionContext?): Result {
      return TextResult("Foo Bar")
    }
  }
}