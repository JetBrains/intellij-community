// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.dsl

import com.intellij.gradle.java.groovy.service.resolve.GradleGroovyProperty
import com.intellij.gradle.testFramework.GradleCodeInsightTestCase
import com.intellij.gradle.testFramework.GradleTestFixtureBuilder
import com.intellij.gradle.testFramework.annotations.AllGradleVersionsSource
import com.intellij.gradle.testFramework.util.withBuildFile
import com.intellij.gradle.testFramework.util.withSettingsFile
import com.intellij.psi.CommonClassNames.JAVA_LANG_INTEGER
import com.intellij.testFramework.assertInstanceOf
import org.gradle.util.GradleVersion
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrReferenceExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.path.GrMethodCallExpression
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.members.GrMethod
import org.jetbrains.plugins.groovy.lang.resolve.api.GroovyProperty
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.params.ParameterizedTest

private const val EXTRA_PROPERTIES_EXTENSION_FQN = "org.gradle.internal.extensibility.DefaultExtraPropertiesExtension"

class GradleExtensionsTest : GradleCodeInsightTestCase() {

  @ParameterizedTest
  @AllGradleVersionsSource
  fun `test project level extension property`(gradleVersion: GradleVersion) {
    test(gradleVersion, FIXTURE_BUILDER) {
      testBuildscript("<caret>ext") {
        val ref = elementUnderCaret(GrReferenceExpression::class.java)
        assertInstanceOf<GroovyProperty>(ref.resolve())
        assertTrue(ref.type!!.equalsToText(EXTRA_PROPERTIES_EXTENSION_FQN))
      }
    }
  }

  @ParameterizedTest
  @AllGradleVersionsSource
  fun `test project level extension call type`(gradleVersion: GradleVersion) {
    test(gradleVersion, FIXTURE_BUILDER) {
      testBuildscript("<caret>ext {}") {
        val call = elementUnderCaret(GrMethodCallExpression::class.java)
        assertInstanceOf<GrMethod>(call.resolveMethod())
        assertTrue(call.type!!.equalsToText(EXTRA_PROPERTIES_EXTENSION_FQN))
      }
    }
  }

  @ParameterizedTest
  @AllGradleVersionsSource
  fun `test project level extension closure delegate type`(gradleVersion: GradleVersion) {
    test(gradleVersion, FIXTURE_BUILDER) {
      testBuildscript("ext { <caret> }") {
        closureDelegateTest(EXTRA_PROPERTIES_EXTENSION_FQN, 1)
      }
    }
  }

  @ParameterizedTest
  @AllGradleVersionsSource("""
      "<caret>prop",
      "project.<caret>prop",
      "project.ext.<caret>prop"
  """)
  fun `test property reference`(gradleVersion: GradleVersion, expression: String) {
    test(gradleVersion, FIXTURE_BUILDER) {
      testBuildscript(expression) {
        referenceExpressionTest(GradleGroovyProperty::class.java, JAVA_LANG_INTEGER)
      }
    }
  }

  companion object {

    private val FIXTURE_BUILDER = GradleTestFixtureBuilder.create("GradleExtensionsTest") { gradleVersion ->
      withSettingsFile(gradleVersion) {
        setProjectName("GradleExtensionsTest")
      }
      withBuildFile(gradleVersion) {
        withPrefix {
          call("ext") {
            assign("prop", 1)
          }
        }
      }
    }
  }
}
