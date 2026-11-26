// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.QuickFixWrapper
import com.intellij.idea.TestFor
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.quickfix.AddIgnoredIdentifierQuickFix
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

/**
 * The quick-fixes that add a value to an option list of their inspection, or remove one from it.
 * Each test applies a fix twice, for two different values, and checks that the list keeps both changes.
 */
@Subsystems.QuickFixes
@Layers.Functional
class PyInspectionOptionQuickFixTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(
    PyUnresolvedReferencesInspection::class.java,
  )

  @Test
  @TestFor(classes = [AddIgnoredIdentifierQuickFix::class], issues = ["PY-65562"])
  fun `a second ignored unresolved reference keeps the first`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        def fn1():
            return foo
      """, PyBundle.message("QFIX.ignore.unresolved.reference.0", "aaa.foo"))
      launchFix("""
        def fn2():
            return bar
      """, PyBundle.message("QFIX.ignore.unresolved.reference.0", "aaa.bar"))

      assertThat(currentTool<PyUnresolvedReferencesInspection>().ignoredIdentifiers).containsExactly("aaa.foo", "aaa.bar")
    }
  }

  @Test
  @TestFor(classes = [AddIgnoredIdentifierQuickFix::class], issues = ["PY-65562"])
  fun `ignoring all attributes of a second class keeps the first`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        class A:
            pass

        A().foo
      """, PyBundle.message("QFIX.mark.all.unresolved.attributes.of.0.as.ignored", "aaa.A"))
      launchFix("""
        class B:
            pass

        B().bar
      """, PyBundle.message("QFIX.mark.all.unresolved.attributes.of.0.as.ignored", "aaa.B"))

      assertThat(currentTool<PyUnresolvedReferencesInspection>().ignoredIdentifiers).containsExactly("aaa.A.*", "aaa.B.*")
    }
  }

  private fun launchFix(code: String, fixName: String) {
    myFixture.configureByText("aaa.py", code.trimIndent())
    myFixture.launchAction(findFix(fixName))
  }

  private fun findFix(fixName: String): IntentionAction {
    val fixes = myFixture.getAllQuickFixes()
    val fix = fixes.singleOrNull { it.text == fixName } ?: fail("Expected one fix '$fixName', got ${fixes.map { it.text }}")
    // A batch run cannot change options, so the fix must not offer itself there.
    assertThat(QuickFixWrapper.unwrap(fix)!!.availableInBatchMode()).isFalse()
    return fix
  }

  private inline fun <reified T : InspectionProfileEntry> currentTool(): T {
    val profile = InspectionProfileManager.getInstance(myFixture.project).currentProfile
    return profile.getUnwrappedTool(T::class.java.getDeclaredConstructor().newInstance().shortName, myFixture.file) as T
  }
}
