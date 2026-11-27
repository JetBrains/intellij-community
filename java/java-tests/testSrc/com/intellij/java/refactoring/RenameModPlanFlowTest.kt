// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiMethod
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.SmartPsiFileRange
import com.intellij.refactoring.RefactoringFactory
import com.intellij.refactoring.RefactoringSettings
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi
import com.intellij.refactoring.modplan.impl.ModPlanTestFlowUi
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.refactoring.rename.naming.AutomaticVariableRenamerFactory
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.usageView.UsageInfo
import com.intellij.usages.UsageTarget
import com.intellij.util.containers.MultiMap
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * The rename of the dialog and of the inline rename on the ModPlan engine, from the [RenameProcessor] that they make: the steps that the
 * unit-test mode of the legacy rename does not cover.
 */
@TestApplication
@RegistryKey(key = "refactoring.rename.modPlan", value = "true")
class RenameModPlanFlowTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  private val project: Project
    get() = myFixture.project

  @Test
  fun testRenameOfTheDialogRunsOnModPlan() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo = new Foo(); }")

    assertEquals(ModPlanFlow.Result.DONE, runInEdtAndGet { RenameProcessor(project, findClass("Foo"), "Bar", false, false).runOnModPlan(false) })

    assertEquals("public class User { Bar foo = new Bar(); }", textOf(user))
    assertNotNull(myFixture.findFileInTempDir("Bar.java"))
  }

  /** As in the legacy rename, an element of `addElement` is renamed with the primary element. */
  @Test
  fun testElementOfAddElementIsRenamedWithThePrimaryElement() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    myFixture.addFileToProject("Other.java", "public class Other {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo; Other other; }")

    val result = runInEdtAndGet {
      val processor = RenameProcessor(project, findClass("Foo"), "Bar", false, false)
      processor.addElement(findClass("Other"), "Another")
      processor.runOnModPlan(false)
    }

    assertEquals(ModPlanFlow.Result.DONE, result)
    assertEquals("public class User { Bar foo; Another other; }", textOf(user))
    assertNotNull(myFixture.findFileInTempDir("Another.java"))
  }

  /** The rename of `RefactoringFactory` runs on the engine, with the elements of `addElement`. */
  @Test
  fun testRenameOfTheRefactoringFactoryRunsOnModPlan() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    myFixture.addFileToProject("Other.java", "public class Other {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo; Other other; }")
    val previewedOffsets = previewExcluding(excludedOffset = -1)

    runInEdtAndWait {
      val rename = RefactoringFactory.getInstance(project).createRename(findClass("Foo"), "Bar", false, false)
      rename.addElement(findClass("Other"), "Another")
      rename.setPreviewUsages(true)

      rename.run()
    }

    // Only the flow of the engine shows the preview of the test UI.
    assertThat(previewedOffsets.usageOffsets).isNotEmpty()
    assertEquals("public class User { Bar foo; Another other; }", textOf(user))
  }

  /** The dialog renames what the user chose before it: an override alone, and not its base method as a headless rename would. */
  @Test
  fun testOverrideThatTheUserChoseIsRenamedAlone() {
    myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} }")
    myFixture.addFileToProject("Sub.java", "public class Sub extends Worker { @Override public void run() {} }")

    val override = methodsOf("Sub", "run").single()

    assertEquals(ModPlanFlow.Result.DONE, runInEdtAndGet { RenameProcessor(project, override, "execute", false, false).runOnModPlan(false) })

    assertThat(methodsOf("Worker", "run")).hasSize(1)
    assertThat(methodsOf("Sub", "execute")).hasSize(1)
  }

  @Test
  fun testRenamerThatTheUserTurnedOnRenamesItsElements() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo = new Foo(); }")

    val result = runInEdtAndGet {
      val processor = RenameProcessor(project, findClass("Foo"), "Bar", false, false)
      processor.addRenamerFactory(AutomaticRenamerFactory.EP_NAME.findExtensionOrFail(AutomaticVariableRenamerFactory::class.java))
      processor.runOnModPlan(false)
    }

    assertEquals(ModPlanFlow.Result.DONE, result)
    assertEquals("public class User { Bar bar = new Bar(); }", textOf(user))
  }

  /** As in the legacy rename, the setting of the automatic renaming dialog that is off turns off every renamer. */
  @Test
  fun testRenamerThatTheUserTurnedOnRenamesNothingWhenTheAutomaticRenamingIsOff() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo = new Foo(); }")
    val settings = RefactoringSettings.getInstance()
    val oldValue = settings.RENAME_SHOW_AUTOMATIC_RENAMING_DIALOG
    settings.RENAME_SHOW_AUTOMATIC_RENAMING_DIALOG = false
    Disposer.register(myFixture.testRootDisposable) { settings.RENAME_SHOW_AUTOMATIC_RENAMING_DIALOG = oldValue }

    val result = runInEdtAndGet {
      val processor = RenameProcessor(project, findClass("Foo"), "Bar", false, false)
      processor.addRenamerFactory(AutomaticRenamerFactory.EP_NAME.findExtensionOrFail(AutomaticVariableRenamerFactory::class.java))
      processor.runOnModPlan(false)
    }

    assertEquals(ModPlanFlow.Result.DONE, result)
    assertEquals("public class User { Bar foo = new Bar(); }", textOf(user))
  }

  /** The engine searches the scope of the dialog, as the legacy rename does: a usage out of it keeps the old name. */
  @Test
  fun testRenameInALocalScopeKeepsTheUsagesOutOfTheScope() {
    val foo = myFixture.addFileToProject("Foo.java", "public class Foo { Foo self; }")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo; }")

    val result = runInEdtAndGet { RenameProcessor(project, findClass("Foo"), "Bar", LocalSearchScope(foo), false, false).runOnModPlan(false) }

    assertEquals(ModPlanFlow.Result.DONE, result)
    assertEquals("public class Bar { Bar self; }", textOf(foo))
    assertEquals("public class User { Foo foo; }", textOf(user))
  }

  /** As in the preview of the legacy rename, the user leaves an occurrence in a comment out; the others are renamed. */
  @Test
  fun testOccurrenceThatTheUserLeavesOutInThePreviewKeepsItsName() {
    val bean = myFixture.addFileToProject("Bean.java", """
      public class Bean {
        // the count of items
        private int count;
        // count again
        int get() { return count; }
      }
      """.trimIndent())
    val renamedOffset = textOf(bean).indexOf("count of")
    val excludedOffset = textOf(bean).indexOf("count again")
    val previewedOffsets = previewExcluding(excludedOffset)

    // The preview of the test UI goes on at once, but the flow returns when it shows a preview.
    assertEquals(ModPlanFlow.Result.PREVIEW_SHOWN,
                 runInEdtAndGet { RenameProcessor(project, fieldOf("Bean", "count")!!, "total", true, false).runOnModPlan(true) })

    assertThat(previewedOffsets.usageOffsets).contains(renamedOffset, excludedOffset)
    assertEquals("""
      public class Bean {
        // the total of items
        private int total;
        // count again
        int get() { return total; }
      }
      """.trimIndent(), textOf(bean))
  }

  /** As the legacy rename does, an occurrence in a comment shows the preview also if the user did not press Preview. */
  @Test
  fun testOccurrenceInACommentShowsThePreviewWithoutPreviewButton() {
    val bean = myFixture.addFileToProject("Bean.java", """
      public class Bean {
        // the count of items
        private int count;
        int get() { return count; }
      }
      """.trimIndent())
    val commentOffset = textOf(bean).indexOf("count of")
    val previewedOffsets = previewExcluding(excludedOffset = -1)

    assertEquals(ModPlanFlow.Result.PREVIEW_SHOWN,
                 runInEdtAndGet { RenameProcessor(project, fieldOf("Bean", "count")!!, "total", true, false).runOnModPlan(false) })

    assertEquals(listOf(commentOffset), previewedOffsets.nonCodeOffsets)
    assertEquals("""
      public class Bean {
        // the total of items
        private int total;
        int get() { return total; }
      }
      """.trimIndent(), textOf(bean))
  }

  /** Without an occurrence in a comment, the rename writes with no preview, as the legacy rename does. */
  @Test
  fun testRenameWithNoOccurrenceInACommentShowsNoPreview() {
    myFixture.addFileToProject("Bean.java", "public class Bean { private int count; int get() { return count; } }")
    val previewedOffsets = previewExcluding(excludedOffset = -1)

    assertEquals(ModPlanFlow.Result.DONE,
                 runInEdtAndGet { RenameProcessor(project, fieldOf("Bean", "count")!!, "total", true, false).runOnModPlan(false) })

    assertThat(previewedOffsets.usageOffsets).isEmpty()
  }

  @Test
  fun testUndoOfTheRenameRestoresEveryFileInOneStep() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", "public class User { Foo foo = new Foo(); }")
    TestDialogManager.setTestDialog(TestDialog.OK, myFixture.testRootDisposable)
    assertEquals(ModPlanFlow.Result.DONE, runInEdtAndGet { RenameProcessor(project, findClass("Foo"), "Bar", false, false).runOnModPlan(false) })

    runInEdtAndWait {
      UndoManager.getInstance(project).undo(null)
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    assertEquals("public class User { Foo foo = new Foo(); }", textOf(user))
    assertEquals("public class Foo {}", runReadActionBlocking { findClass("Foo").containingFile.text })
    assertNull(myFixture.tempDirFixture.getFile("Bar.java"))
  }

  @Test
  fun testCancelInTheConflictsDialogWritesNothing() {
    val worker = myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} public void execute() {} }")
    val shownConflicts = ArrayList<String>()
    ApplicationManager.getApplication().replaceService(ModPlanFlowUi::class.java, object : ModPlanTestFlowUi() {
      override fun confirmConflicts(project: Project, conflicts: MultiMap<PsiElement, String>): Boolean {
        shownConflicts.addAll(conflicts.values())
        return false
      }
    }, myFixture.testRootDisposable)
    val run = methodsOf("Worker", "run").single()

    assertEquals(ModPlanFlow.Result.CANCELLED, runInEdtAndGet { RenameProcessor(project, run, "execute", false, false).runOnModPlan(false) })

    assertThat(shownConflicts).isNotEmpty()
    assertEquals("public class Worker { public void run() {} public void execute() {} }", textOf(worker))
  }

  /** The offsets that the preview showed. */
  private class PreviewedOffsets {
    val usageOffsets = ArrayList<Int>()
    val nonCodeOffsets = ArrayList<Int>()
  }

  /** Replaces the UI with one whose preview goes on at once and leaves out the usage at [excludedOffset]. */
  private fun previewExcluding(excludedOffset: Int): PreviewedOffsets {
    val previewedOffsets = PreviewedOffsets()
    ApplicationManager.getApplication().replaceService(ModPlanFlowUi::class.java, object : ModPlanTestFlowUi() {
      override fun previewUsages(
        project: Project,
        refactoring: ModPlanRefactoring,
        targets: Array<out UsageTarget>,
        targetsNodeText: String,
        plan: ModPlan.AcceptedPlan,
        nonCodeUsages: Array<UsageInfo>,
        proceed: (previewAgain: Boolean, excludedUsages: Set<SmartPsiFileRange>) -> Unit,
      ): Boolean {
        previewedOffsets.usageOffsets.addAll(plan.usages.mapNotNull { it.range?.startOffset })
        previewedOffsets.nonCodeOffsets.addAll(plan.conflicts.changedNonCodeUsages().mapNotNull { it.location?.range?.startOffset })
        proceed(false, plan.usages.filter { it.range?.startOffset == excludedOffset }.toSet())
        return true
      }
    }, myFixture.testRootDisposable)
    return previewedOffsets
  }

  private fun textOf(file: PsiFile): String = runReadActionBlocking { file.text }

  private fun methodsOf(className: String, name: String): Array<PsiMethod> = runReadActionBlocking {
    findClass(className).findMethodsByName(name, false)
  }

  private fun fieldOf(className: String, name: String): PsiField? = runReadActionBlocking { findClass(className).findFieldByName(name, false) }

  private fun findClass(name: String): PsiClass = runReadActionBlocking {
    JavaPsiFacade.getInstance(project).findClass(name, GlobalSearchScope.projectScope(project))!!
  }
}
