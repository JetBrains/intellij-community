// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.quickFixes

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.QuickFixWrapper
import com.intellij.idea.TestFor
import com.intellij.modcommand.ModChooseAction
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyPep8NamingInspection
import com.jetbrains.python.inspections.PyShadowingBuiltinsInspection
import com.jetbrains.python.inspections.PyStringConversionWithoutDunderMethodInspection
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
@TestFor(issues = ["PY-94465"])
class PyInspectionOptionQuickFixTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(
    PyUnresolvedReferencesInspection::class.java,
    PyShadowingBuiltinsInspection::class.java,
    PyPep8NamingInspection::class.java,
    PyStringConversionWithoutDunderMethodInspection::class.java,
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

  @Test
  @TestFor(classes = [PyShadowingBuiltinsInspection::class])
  fun `a second ignored built-in name keeps the first`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        def f(list):
            pass
      """, PyPsiBundle.message("QFIX.ignore.shadowed.built.in.name", "list"))
      launchFix("""
        def f(dict):
            pass
      """, PyPsiBundle.message("QFIX.ignore.shadowed.built.in.name", "dict"))

      assertThat(currentTool<PyShadowingBuiltinsInspection>().ignoredNames).containsExactly("list", "dict")
    }
  }

  @Test
  @TestFor(classes = [PyPep8NamingInspection::class])
  fun `a second ignored naming error keeps the first`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        def MyFunction():
            pass
      """, PyPsiBundle.message("QFIX.NAME.ignore.errors.like.this"))
      launchFix("""
        def f():
            MyVariable = 1
            return MyVariable
      """, PyPsiBundle.message("QFIX.NAME.ignore.errors.like.this"))

      assertThat(currentTool<PyPep8NamingInspection>().ignoredErrors).containsExactly("N802", "N806")
    }
  }

  @Test
  @TestFor(classes = [PyPep8NamingInspection::class])
  fun `a second ignored base class keeps the first and the defaults`() = runInEdtAndWait {
    withInspections {
      launchChooserOption("""
        class Base:
            pass

        class A(Base):
            def MethodA(self):
                pass
      """, PyPsiBundle.message("INSP.pep8.ignore.method.names.for.descendants.of.class"), "aaa.Base")
      launchChooserOption("""
        class B:
            def MethodB(self):
                pass
      """, PyPsiBundle.message("INSP.pep8.ignore.method.names.for.descendants.of.class"), "aaa.B")

      assertThat(currentTool<PyPep8NamingInspection>().ignoredBaseClasses)
        .containsExactly("unittest.TestCase", "unittest.case.TestCase", "aaa.Base", "aaa.B")
    }
  }

  @Test
  @TestFor(classes = [PyStringConversionWithoutDunderMethodInspection::class])
  fun `a second ignored type keeps the first`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        class A:
            pass

        str(A())
      """, PyPsiBundle.message("INSP.string.conversion.add.to.ignored.types", "A"))
      launchFix("""
        class B:
            pass

        str(B())
      """, PyPsiBundle.message("INSP.string.conversion.add.to.ignored.types", "B"))

      assertThat(currentTool<PyStringConversionWithoutDunderMethodInspection>().ignoredTypes).containsExactly("aaa.A", "aaa.B")
    }
  }

  @Test
  @TestFor(classes = [PyStringConversionWithoutDunderMethodInspection::class])
  fun `a second removed reported type keeps the first removed`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        def g():
            pass

        f"{g}"
      """, PyPsiBundle.message("INSP.string.conversion.remove.from.reported.types", "FunctionType"))
      launchFix("""
        class A:
            pass

        f"{A}"
      """, PyPsiBundle.message("INSP.string.conversion.remove.from.reported.types", "type"))

      assertThat(currentTool<PyStringConversionWithoutDunderMethodInspection>().reportedTypes).containsExactly("builtins.object")
    }
  }

  @Test
  @TestFor(classes = [PyStringConversionWithoutDunderMethodInspection::class])
  fun `an ignored built-in class is stored by its qualified name and stops the warning`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        f"{zip()}"
      """, PyPsiBundle.message("INSP.string.conversion.add.to.ignored.types", "zip"))

      assertThat(currentTool<PyStringConversionWithoutDunderMethodInspection>().ignoredTypes).containsExactly("builtins.zip")
      val inspectionId = PyStringConversionWithoutDunderMethodInspection().shortName
      assertThat(myFixture.doHighlighting().filter { it.inspectionToolId == inspectionId }).isEmpty()
    }
  }

  @Test
  @TestFor(classes = [PyStringConversionWithoutDunderMethodInspection::class])
  fun `a removed reported built-in class is removed by its qualified name`() = runInEdtAndWait {
    withInspections {
      launchFix("""
        f"{object()}"
      """, PyPsiBundle.message("INSP.string.conversion.remove.from.reported.types", "object"))

      assertThat(currentTool<PyStringConversionWithoutDunderMethodInspection>().reportedTypes)
        .containsExactly("types.FunctionType", "builtins.type")
    }
  }

  private fun launchFix(code: String, fixName: String) {
    myFixture.configureByText("aaa.py", code.trimIndent())
    myFixture.launchAction(findFix(fixName))
  }

  private fun launchChooserOption(code: String, fixName: String, optionName: String) {
    myFixture.configureByText("aaa.py", code.trimIndent())
    val fix = findFix(fixName).asModCommandAction()!!
    val context = myFixture.actionContext
    val command = runReadAction {
      val chooser = fix.perform(context) as ModChooseAction
      val option = chooser.actions().single { it.getPresentation(context)?.name == optionName }
      option.perform(context)
    }
    CommandProcessor.getInstance().executeCommand(myFixture.project, {
      ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.editor)
    }, null, null)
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
