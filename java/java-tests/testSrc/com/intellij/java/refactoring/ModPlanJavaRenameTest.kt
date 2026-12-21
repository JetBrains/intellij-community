// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring

import com.intellij.JavaTestUtil
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaCodeReferenceElement
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiLabeledStatement
import com.intellij.psi.PsiLocalVariable
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiPackage
import com.intellij.psi.PsiParameter
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.impl.source.PsiJavaCodeReferenceElementImpl
import com.intellij.psi.impl.source.PsiJavaCodeReferenceElementImpl.ChangedClassForm
import com.intellij.psi.impl.source.resolve.ChangedClassView
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.scope.EditorSelectionLocalSearchScope
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.modplan.ModPlan
import com.intellij.refactoring.modplan.ModPlanAnalysisResult
import com.intellij.refactoring.modplan.ModPlanChain
import com.intellij.refactoring.modplan.ModPlanConflictKind
import com.intellij.refactoring.modplan.ModPlanExecutionResult
import com.intellij.refactoring.modplan.ModPlanExecutor
import com.intellij.refactoring.modplan.ModPlanFinalStep
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.refactoring.modplan.ModPlanRefactoring
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.refactoring.rename.HeadlessRenamePsiElementProcessor
import com.intellij.refactoring.rename.ModPlanJavaRenameOptions
import com.intellij.refactoring.rename.RenameProcessor
import com.intellij.refactoring.rename.RenamePsiDirectoryProcessor
import com.intellij.refactoring.rename.RenamePsiElementProcessorBase
import com.intellij.refactoring.rename.naming.AutomaticOverloadsRenamerFactory
import com.intellij.refactoring.rename.naming.AutomaticRenamer
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.refactoring.rename.naming.AutomaticVariableRenamerFactory
import com.intellij.refactoring.rename.naming.ConstructorParameterOnFieldRenameRenamerFactory
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.usageView.UsageInfo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable

/**
 * The rename of Java elements on the ModPlan engine. The analysis runs on a background thread, as the MCP tool runs it.
 *
 * The usages in other files matter most here: an edit writes a copy of one file, and a reference in that copy resolves into the other files
 * as they were before the rename.
 */
@TestApplication
class ModPlanJavaRenameTest {
  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  private val project: Project
    get() = myFixture.project

  @Test
  fun testLocalScopeFindsTheUsagesOfTheLegacyRename() {
    myFixture.configureByText("Main.java", SCOPE_TEXT)
    val statement = runReadActionBlocking {
      PsiTreeUtil.findChildrenOfType(myFixture.file, com.intellij.psi.PsiExpressionStatement::class.java).first()
    }

    val legacy = renamedByLegacy { LocalSearchScope(statement) }
    val modPlan = renamedByModPlan { LocalSearchScope(statement) }

    assertEquals(legacy, modPlan)
    assertEquals(2, "renamed(".toRegex(RegexOption.LITERAL).findAll(modPlan).count())
  }

  @Test
  fun testEditorSelectionScopeFindsTheUsagesOfTheLegacyRename() {
    myFixture.configureByText("Main.java", SCOPE_TEXT)
    val selectionStart = textOf(myFixture.file).indexOf("m();")
    runInEdtAndWait { myFixture.editor.selectionModel.setSelection(selectionStart, selectionStart + "m();".length) }

    val legacy = renamedByLegacy { EditorSelectionLocalSearchScope(myFixture.editor, project, "Selection") }
    val modPlan = renamedByModPlan { EditorSelectionLocalSearchScope(myFixture.editor, project, "Selection") }

    assertEquals(legacy, modPlan)
    assertEquals(2, "renamed(".toRegex(RegexOption.LITERAL).findAll(modPlan).count())
  }

  private fun renamedByLegacy(scope: () -> SearchScope): String {
    val original = textOf(myFixture.file)
    val method = methodsOf("Main", "m").single()
    runInEdtAndWait { RenameProcessor(project, method, "renamed", scope(), false, false).run() }
    val renamed = textOf(myFixture.file)
    WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.setText(original) }
    runInEdtAndWait { com.intellij.psi.PsiDocumentManager.getInstance(project).commitAllDocuments() }
    return renamed
  }

  private fun renamedByModPlan(scope: () -> SearchScope): String {
    val method = methodsOf("Main", "m").single()
    val request = runReadActionBlocking {
      val values = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.NEW_NAME, "renamed").with(ModPlanRenameOptions.SUBSTITUTE_TARGET, true)
      ModPlanRequest(project, listOf(com.intellij.model.SymbolPointer.of(method)), values, ModPlanRequest.searchScopeSupplier(scope()))
    }
    val ready = inBackground { ModPlanRenameRefactoring.getInstance().plan(request) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))
    return textOf(myFixture.file)
  }

  @Test
  fun testMethodWithUsagesInTwoFilesAndOverride() {
    myFixture.addFileToProject("Worker.java", """
      public class Worker {
        public void run() {}
      }
      """.trimIndent())
    val sub = myFixture.addFileToProject("Sub.java", """
      public class Sub extends Worker {
        @Override
        public void run() {}
      }
      """.trimIndent())
    val main = myFixture.addFileToProject("Main.java", """
      public class Main {
        void f(Worker w, Sub s) {
          w.run();
          s.run();
        }
      }
      """.trimIndent())

    rename(runMethod("Worker"), "execute")

    assertThat(methodsOf("Worker", "execute")).hasSize(1)
    assertEquals("""
      public class Sub extends Worker {
        @Override
        public void execute() {}
      }
      """.trimIndent(), textOf(sub))
    assertEquals("""
      public class Main {
        void f(Worker w, Sub s) {
          w.execute();
          s.execute();
        }
      }
      """.trimIndent(), textOf(main))
  }

  @Test
  fun testOverrideRenamesItsBaseMethodByDefault() {
    myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} }")
    myFixture.addFileToProject("Sub.java", "public class Sub extends Worker { @Override public void run() {} }")

    rename(runMethod("Sub"), "execute")

    assertThat(methodsOf("Worker", "execute")).hasSize(1)
    assertThat(methodsOf("Sub", "execute")).hasSize(1)
  }

  @Test
  fun testOverrideIsRenamedAloneWhenTheBaseMethodIsNot() {
    myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} }")
    myFixture.addFileToProject("Sub.java", "public class Sub extends Worker { @Override public void run() {} }")
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, runMethod("Sub"), "execute", substitute = true, ModPlanOptionValues.EMPTY) }

    val question = askedQuestions(request).first()
    rename(runMethod("Sub"), "execute", ModPlanOptionValues.EMPTY.with(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, false))

    assertEquals(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, (question as ModPlanQuestion.Chooser<*>).option())
    assertThat(methodsOf("Worker", "run")).hasSize(1)
    assertThat(methodsOf("Sub", "execute")).hasSize(1)
  }

  @Test
  fun testSiblingThatASubclassInheritsForAnInterfaceAsksAboutTheBaseMethod() {
    myFixture.addFileToProject("Runner.java", "public interface Runner { void run(); }")
    myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} }")
    myFixture.addFileToProject("Sub.java", "public class Sub extends Worker implements Runner {}")
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, runMethod("Worker"), "execute", substitute = true, ModPlanOptionValues.EMPTY) }

    val questions = askedQuestions(request)
    rename(runMethod("Worker"), "execute", ModPlanOptionValues.EMPTY.with(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, false))

    assertEquals(ModPlanJavaRenameOptions.RENAME_BASE_METHOD, (questions.first() as ModPlanQuestion.Chooser<*>).option())
    assertThat(methodsOf("Runner", "run")).hasSize(1)
    assertThat(methodsOf("Worker", "execute")).hasSize(1)
  }

  @Test
  fun testClassUsedInAnotherFileIsRenamedWithItsFile() {
    myFixture.addFileToProject("p/Old.java", """
      package p;

      public class Old {
        public Old() {}
      }
      """.trimIndent())
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import p.Old;

      public class User {
        Old o = new Old();
      }
      """.trimIndent())

    rename(findClass("p.Old"), "New")

    val renamed = findClass("p.New")
    assertEquals("New.java", runReadActionBlocking { renamed.containingFile.name })
    assertEquals("""
      package p;

      public class New {
        public New() {}
      }
      """.trimIndent(), runReadActionBlocking { renamed.containingFile.text })
    assertEquals("""
      package q;

      import p.New;

      public class User {
        New o = new New();
      }
      """.trimIndent(), textOf(user))
  }

  /** The legacy rename qualifies the call after the write, when the call resolves to the method of the inner class. */
  @Test
  fun testCallHiddenByAMethodOfAnInnerClassInAnotherFileIsQualified() {
    myFixture.addFileToProject("A.java", """
      public class A {
        public void run() {}
      }
      """.trimIndent())
    val outer = myFixture.addFileToProject("Outer.java", """
      public class Outer extends A {
        class Inner {
          void execute() {}
          void f() { run(); }
        }
      }
      """.trimIndent())

    rename(runMethod("A"), "execute")

    assertEquals("""
      public class Outer extends A {
        class Inner {
          void execute() {}
          void f() { Outer.this.execute(); }
        }
      }
      """.trimIndent(), textOf(outer))
  }

  /** The legacy rename keeps the referent of the references in the file of the class, which the class with the new name would take. */
  @Test
  fun testClassRenamedToTheNameOfAnotherClassQualifiesItsReferences() {
    val old = myFixture.addFileToProject("Old.java", """
      public class Old {
        String s;
        String get() { return String.valueOf(1); }
      }
      """.trimIndent())

    rename(findClass("Old"), "String")

    assertEquals("""
      public class String {
        java.lang.String s;
        java.lang.String get() { return java.lang.String.valueOf(1); }
      }
      """.trimIndent(), textOf(old))
  }

  /**
   * The legacy rename binds the references after the write, which qualifies the ones that a class of the new name takes, and deletes the
   * import that no reference uses then.
   */
  @Test
  fun testReferenceInAnotherFileThatAnInnerClassOfTheNewNameTakesIsQualified() {
    myFixture.addFileToProject("p/Old.java", """
      package p;

      public class Old {
        public Old() {}
      }
      """.trimIndent())
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import p.Old;

      public class User {
        static class New {}
        Old o = new Old();
      }
      """.trimIndent())

    rename(findClass("p.Old"), "New")

    assertEquals("""
      package q;

      public class User {
        static class New {}
        p.New o = new p.New();
      }
      """.trimIndent(), textOf(user))
  }

  /** The decision about the import is made again for the references that are left: no reference is qualified, so the import stays. */
  @Test
  fun testImportStaysWhenTheExcludedReferencesWereTheOnesToQualify() {
    myFixture.addFileToProject("p/Old.java", """
      package p;

      public class Old {
        public Old() {}
      }
      """.trimIndent())
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import p.Old;

      public class User {
        static class New {}
        Old o = new Old();
      }
      """.trimIndent())
    val excludedPlaces = Regex("Old").findAll(textOf(user)).drop(1).map { match ->
      runReadActionBlocking {
        SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(user, TextRange.from(match.range.first, "Old".length))
      }
    }.toList()

    plan(findClass("p.Old"), "New")
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(2)
    assertEquals("""
      package q;

      import p.New;

      public class User {
        static class New {}
        Old o = new Old();
      }
      """.trimIndent(), textOf(user))
  }

  /** The legacy rename qualifies a reference to a static import that the renamed variable hides, and imports the class of the member. */
  @Test
  fun testVariableHidingAStaticImportQualifiesItsUsagesWithAnImport() {
    val user = myFixture.addFileToProject("User.java", """
      import static java.io.File.separatorChar;

      public class User {
        void f() {
          int local = 0;
          int c = separatorChar;
        }
      }
      """.trimIndent())
    val local = runReadActionBlocking { PsiTreeUtil.findChildrenOfType(user, PsiLocalVariable::class.java).first { it.name == "local" } }

    rename(local, "separatorChar")

    assertEquals("""
      import java.io.File;

      public class User {
        void f() {
          int separatorChar = 0;
          int c = File.separatorChar;
        }
      }
      """.trimIndent(), textOf(user))
  }

  /** No processor claims a label, so the default processor renames it, as in the legacy rename. */
  @Test
  fun testLabelIsRenamedWithItsBreaks() {
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        void f() {
          outer: for (int i = 0; i < 10; i++) {
            if (i == 5) continue outer;
            break outer;
          }
        }
      }
      """.trimIndent())

    rename(runReadActionBlocking { PsiTreeUtil.findChildOfType(user, PsiLabeledStatement::class.java)!! }, "loop")

    assertEquals("""
      public class User {
        void f() {
          loop: for (int i = 0; i < 10; i++) {
            if (i == 5) continue loop;
            break loop;
          }
        }
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testLambdaAndCatchParametersAreRenamed() {
    val user = myFixture.addFileToProject("User.java", """
      import java.util.function.IntUnaryOperator;

      public class User {
        void f() {
          IntUnaryOperator op = x -> x + 1;
          try {
            op.applyAsInt(1);
          }
          catch (RuntimeException e) {
            throw e;
          }
        }
      }
      """.trimIndent())
    fun parameter(name: String) = runReadActionBlocking { PsiTreeUtil.findChildrenOfType(user, PsiParameter::class.java).first { it.name == name } }

    rename(parameter("x"), "value")
    rename(parameter("e"), "error")

    assertEquals("""
      import java.util.function.IntUnaryOperator;

      public class User {
        void f() {
          IntUnaryOperator op = value -> value + 1;
          try {
            op.applyAsInt(1);
          }
          catch (RuntimeException error) {
            throw error;
          }
        }
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testCommentIsRenamedWhenTheOptionSaysSo() {
    val bean = myFixture.addFileToProject("Bean.java", """
      public class Bean {
        // the count of items
        private int count;
        int get() { return count; }
      }
      """.trimIndent())

    rename(fieldOf("Bean", "count")!!, "total", ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, true))

    assertEquals("""
      public class Bean {
        // the total of items
        private int total;
        int get() { return total; }
      }
      """.trimIndent(), textOf(bean))
  }

  @Test
  fun testAnExcludedOccurrenceInCommentsKeepsItsName() {
    val bean = myFixture.addFileToProject("Bean.java", """
      public class Bean {
        // the count of items
        private int count;
        // count again
        int get() { return count; }
      }
      """.trimIndent())
    val excludedOffset = textOf(bean).indexOf("count again")
    val excludedPlace = runReadActionBlocking {
      SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(bean, TextRange.from(excludedOffset, "count".length))
    }
    val options = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, true)
    val field = fieldOf("Bean", "count")!!

    val plan = plan(field, "total", options) as ModPlan.AcceptedPlan
    val ready = inBackground { planWithout(listOf(excludedPlace)) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(plan.usages).contains(excludedPlace)
    assertThat(ready.usages).doesNotContain(excludedPlace)
    assertEquals("""
      public class Bean {
        // the total of items
        private int total;
        // count again
        int get() { return total; }
      }
      """.trimIndent(), textOf(bean))
  }

  /** A caller that asked what is renamed with its own UI gets it renamed as it is: here the override, not its base method. */
  @Test
  fun testRequestedTargetIsRenamedAsItIs() {
    myFixture.addFileToProject("Worker.java", "public class Worker { public void run() {} }")
    myFixture.addFileToProject("Sub.java", "public class Sub extends Worker { @Override public void run() {} }")
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, runMethod("Sub"), "execute", substitute = false, ModPlanOptionValues.EMPTY) }

    val questions = askedQuestions(request)
    val ready = inBackground { ModPlanRenameRefactoring.getInstance().plan(request) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(questions.filterIsInstance<ModPlanQuestion.Chooser<*>>().map { it.option() }).doesNotContain(ModPlanJavaRenameOptions.RENAME_BASE_METHOD)
    assertThat(methodsOf("Worker", "run")).hasSize(1)
    assertThat(methodsOf("Sub", "execute")).hasSize(1)
  }

  @Test
  fun testCommentIsKeptByDefault() {
    val bean = myFixture.addFileToProject("Bean.java", """
      public class Bean {
        // the count of items
        private int count;
        int get() { return count; }
      }
      """.trimIndent())

    rename(fieldOf("Bean", "count")!!, "total")

    assertEquals("""
      public class Bean {
        // the count of items
        private int total;
        int get() { return total; }
      }
      """.trimIndent(), textOf(bean))
  }

  @Test
  fun testVariableNamedAfterTheClassKeepsItsNameByDefault() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        void f() { Foo foo = new Foo(); }
      }
      """.trimIndent())

    rename(findClass("Foo"), "Bar")

    assertEquals("""
      public class User {
        void f() { Bar foo = new Bar(); }
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testVariableNamedAfterTheClassIsRenamedWhenTheSwitchIsOn() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        void f() { Foo foo = new Foo(); }
      }
      """.trimIndent())

    rename(findClass("Foo"), "Bar", variablesOn())

    assertEquals("""
      public class User {
        void f() { Bar bar = new Bar(); }
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testOnlyTheChosenRelatedRenamesAreMadeWithTheirNames() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        Foo myFoo;
        void f() { Foo foo = new Foo(); }
      }
      """.trimIndent())
    val myFoo = fieldOf("User", "myFoo")!!
    val chosen = runReadActionBlocking { ModPlanRenameOptions.formatRelatedRename(variablesId(), myFoo, "myBaz") }!!

    rename(findClass("Foo"), "Bar", variablesOn().with(ModPlanRenameOptions.RELATED_RENAMES, chosen))

    assertEquals("""
      public class User {
        Bar myBaz;
        void f() { Bar foo = new Bar(); }
      }
      """.trimIndent(), textOf(user))
  }

  /** As the legacy rename, ModPlan leaves out an automatic rename whose new name collides, with no conflict, and renames the rest. */
  @Test
  fun testRelatedRenameThatCollidesIsLeftOut() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        void f() { Foo foo = new Foo(); int bar = 0; }
      }
      """.trimIndent())

    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(findClass("Foo"), "Bar", variablesOn()))

    assertThat(ready.conflicts.conflicts).isEmpty()
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))
    assertEquals("""
      public class User {
        void f() { Bar foo = new Bar(); int bar = 0; }
      }
      """.trimIndent(), textOf(user))
  }

  /** A renamer with no option, such as the one of the constructor parameter of a field, runs with the related renames, as in the legacy rename. */
  @Test
  fun testConstructorParameterOfARenamedFieldIsRenamed() {
    val point = myFixture.addFileToProject("Point.java", """
      public class Point {
        private final int x;
        Point(int x) { this.x = x; }
      }
      """.trimIndent())

    rename(fieldOf("Point", "x")!!, "left",
           ModPlanRenameTestSupport.withRenamersOf(ConstructorParameterOnFieldRenameRenamerFactory::class.java))

    assertEquals("""
      public class Point {
        private final int left;
        Point(int left) { this.left = left; }
      }
      """.trimIndent(), textOf(point))
  }

  /** A caller with no user renames the element alone: the related renames are off by default. */
  @Test
  fun testRelatedElementsKeepTheirNamesByDefault() {
    val point = myFixture.addFileToProject("Point.java", """
      public class Point {
        private final int x;
        Point(int x) { this.x = x; }
      }
      """.trimIndent())

    rename(fieldOf("Point", "x")!!, "left")

    assertEquals("""
      public class Point {
        private final int left;
        Point(int x) { this.left = x; }
      }
      """.trimIndent(), textOf(point))
  }

  @Test
  fun testTheOptionsOfTheFactoriesAreAskedBeforeTheRelatedRenames() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    myFixture.addFileToProject("User.java", """
      public class User {
        void f() { Foo foo = new Foo(); }
      }
      """.trimIndent())
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, findClass("Foo"), "Bar", substitute = true, ModPlanOptionValues.EMPTY) }

    val asked = askedQuestions(request) { values, option ->
      if (option == ModPlanRenameOptions.RENAMERS) { ModPlanRenameOptions.withRenamers(values, listOf(variablesId())) } else { withAnswerOff(values, option) }
    }

    assertThat(asked.filterIsInstance<ModPlanQuestion.Form>().flatMap { it.options() }).contains(ModPlanRenameOptions.RENAMERS)
    assertThat(asked.filterIsInstance<ModPlanQuestion.Custom>().flatMap { it.options() }).contains(ModPlanRenameOptions.RELATED_RENAMES)
    assertTrue(asked.indexOfFirst { it is ModPlanQuestion.Custom } > asked.indexOfLast { it is ModPlanQuestion.Form })
  }

  /** A renamer that suggests only an element that the run renames already asks nothing: the answer would change nothing. */
  @Test
  fun testRelatedRenameOfAnElementThatTheRunRenamesIsNotAsked() {
    myFixture.addFileToProject("Item.java", """
      public class Item {
        private String label;
      }
      """.trimIndent())

    val asked = questionsWithTestRenamer(fieldOf("Item", "label")!!) { field -> listOf(field) }

    assertThat(asked.filterIsInstance<ModPlanQuestion.Custom>()).isEmpty()
  }

  /** Two elements of one renamer with the same key, such as two light accessors at the offset of their field, are not asked about. */
  @Test
  fun testRelatedRenamesWithTheSameKeyAreNotAsked() {
    myFixture.addFileToProject("Item.java", """
      public class Item {
        private String label;
        String getLabel() { return label; }
      }
      """.trimIndent())
    val getter = methodsOf("Item", "getLabel").single()

    val asked = questionsWithTestRenamer(fieldOf("Item", "label")!!) { field ->
      listOf(getter, ElementAtOffsetOfField(field, "setLabel"), ElementAtOffsetOfField(field, "withLabel"))
    }

    val renamerId = ModPlanRenameTestSupport.renamerIdOf(TestFieldRenamerFactory::class.java)
    val getterKey = runReadActionBlocking { ModPlanRenameOptions.formatRelatedRename(renamerId, getter, "getSome") }!!.substringBefore('\t')
    val question = asked.filterIsInstance<ModPlanQuestion.Custom>().single()
    val form = question.fallback() as ModPlanQuestion.Form
    val chosenPrefix = ModPlanRenameOptions.RELATED_RENAMES.id + "_"
    val rowKeys = form.pane().allControls().map { it.bindId() }.filter { it.startsWith(chosenPrefix) }.map { it.removePrefix(chosenPrefix) }
    assertEquals(listOf(getterKey), rowKeys)
  }

  @Test
  fun testJavaModuleIsRenamed() {
    val moduleInfo = myFixture.addFileToProject("module-info.java", "module old.name { }") as PsiJavaFile

    rename(runReadActionBlocking { moduleInfo.moduleDeclaration!! }, "other.name")

    assertEquals("module other.name { }", textOf(moduleInfo))
  }

  @Test
  fun testPackageIsRenamedWithItsDirectory() {
    myFixture.addFileToProject("pack1/Widget.java", "package pack1;\n\npublic class Widget {}")

    rename(findPackage("pack1"), "pack2")

    val (packageName, directoryName) = runReadActionBlocking {
      val widget = findClass("pack2.Widget").containingFile as PsiJavaFile
      widget.packageName to widget.containingDirectory!!.name
    }
    assertEquals("pack2", packageName)
    assertEquals("pack2", directoryName)
  }

  /** A directory of a package is renamed as the package, as DirectoryAsPackageRenameHandler does for a package of one directory. */
  @Test
  fun testPackageDirectoryIsRenamedAsItsPackage() {
    val wheel = myFixture.addFileToProject("pack6/Wheel.java", "package pack6;\n\npublic class Wheel {}")

    rename(runReadActionBlocking { wheel.containingDirectory!! }, "pack7")

    val (packageName, directoryName) = runReadActionBlocking {
      val moved = findClass("pack7.Wheel").containingFile as PsiJavaFile
      moved.packageName to moved.containingDirectory!!.name
    }
    assertEquals("pack7", packageName)
    assertEquals("pack7", directoryName)
  }

  /**
   * The provider of a directory renames it as its package with no headless processor. A processor of another language, such as the Go one,
   * may claim every directory before the Java one, so the Java processor comes first here.
   */
  @Test
  fun testDirectoryOfOnePackageIsRenamedAsThePackage() {
    ExtensionTestUtil.maskExtensions(HeadlessRenamePsiElementProcessor.EP_NAME, emptyList(), myFixture.testRootDisposable)
    val processors = RenamePsiElementProcessorBase.EP_NAME.extensionList
    val directoryProcessor = processors.first { it.javaClass == RenamePsiDirectoryProcessor::class.java }
    ExtensionTestUtil.maskExtensions(RenamePsiElementProcessorBase.EP_NAME, listOf(directoryProcessor) + (processors - directoryProcessor),
                                     myFixture.testRootDisposable)
    val a = myFixture.addFileToProject("p/A.java", "package p; public class A {}")
    val main = myFixture.addFileToProject("Main.java", "import p.A; class Main { A a; }")

    val directory = runReadActionBlocking { a.containingDirectory!! }
    runInEdtAndWait { ModPlanRenameTestSupport.renameOnModPlan(project, directory, "q", ModPlanOptionValues.EMPTY) }

    assertEquals("import q.A; class Main { A a; }", textOf(main))
    assertTrue(runReadActionBlocking { findClass("q.A").containingFile.text }.startsWith("package q;"))
  }

  @Test
  fun testInvalidPackageNameIsRefused() {
    myFixture.addFileToProject("pack3/Meter.java", "package pack3;\n\npublic class Meter {}")

    val refused = assertInstanceOf(ModPlan.RefusedPlan::class.java, plan(findPackage("pack3"), "1bad"))

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
    assertNotNull(refused.message, "a refusal must name its reason")
  }

  /** A qualified name with the parent of the package renames it to the short name, as the rename dialog does. */
  @Test
  fun testQualifiedPackageNameWithTheSameParentIsRenamed() {
    myFixture.addFileToProject("outer/inner/Gear.java", "package outer.inner;\n\npublic class Gear {}")

    rename(findPackage("outer.inner"), "outer.renamed")

    assertEquals("outer.renamed", runReadActionBlocking { (findClass("outer.renamed.Gear").containingFile as PsiJavaFile).packageName })
  }

  /** A qualified name with another parent asks for a move, which the rename does not do. */
  @Test
  fun testQualifiedPackageNameThatMovesIsAConflict() {
    myFixture.addFileToProject("pack8/Axle.java", "package pack8;\n\npublic class Axle {}")

    val accepted = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(findPackage("pack8"), "other.pack9"))

    assertTrue(accepted.conflicts.needsConfirmation(), "a move must be a conflict")
    assertThat(accepted.execution.affectedFiles).describedAs("a move must edit nothing").isEmpty()
  }

  @Test
  fun testInvalidNameIsRefused() {
    myFixture.addFileToProject("Worker.java", """
      public class Worker {
        public void run() {}
      }
      """.trimIndent())

    val refused = assertInstanceOf(ModPlan.RefusedPlan::class.java, plan(runMethod("Worker"), "1run"))

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
  }

  @Test
  fun testExistingMethodWithTheNewNameIsABrokenConflict() {
    myFixture.addFileToProject("Worker.java", """
      public class Worker {
        public void run() {}
        public void execute() {}
      }
      """.trimIndent())

    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(runMethod("Worker"), "execute"))

    assertTrue(ready.conflicts.conflicts.any { it.kind == ModPlanConflictKind.BROKEN })
  }

  /** As bindToElement in the legacy rename: a reference that the package qualifies is shortened, and the file gets one import. */
  @Test
  fun testPackageQualifiedReferencesInOneFileGetOneImport() {
    myFixture.addFileToProject("p/Old.java", "package p;\n\npublic class Old {}")
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      public class User {
        p.Old a;
        p.Old b = new p.Old();
      }
      """.trimIndent())

    rename(findClass("p.Old"), "New")

    assertEquals("""
      package q;

      import p.New;

      public class User {
        New a;
        New b = new New();
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testSingleImportStaysForAPackageQualifiedReferenceThatGetsTheShortName() {
    myFixture.addFileToProject("p/Old.java", "package p;\n\npublic class Old {}")
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import p.Old;

      public class User {
        p.Old a;
        class Inner {
          class New {}
          Old b;
        }
      }
      """.trimIndent())

    rename(findClass("p.Old"), "New")

    assertEquals("""
      package q;

      import p.New;

      public class User {
        New a;
        class Inner {
          class New {}
          p.New b;
        }
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testExcludedOnlyPackageQualifiedReferenceAddsNoImport() {
    myFixture.addFileToProject("p/Old.java", "package p;\n\npublic class Old {}")
    val userText = """
      package q;

      public class User {
        p.Old a;
      }
      """.trimIndent()
    val user = myFixture.addFileToProject("q/User.java", userText)

    val plan = plan(findClass("p.Old"), "New") as ModPlan.AcceptedPlan
    val excludedPlaces = placesAt(plan, user, textOf(user).indexOf("Old a"))
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(1)
    assertEquals(userText, textOf(user))
    assertNotNull(findClass("p.New"))
  }

  /** A reference that the package qualifies in the package of the class needs no import: it gets the short name. */
  @Test
  fun testPackageQualifiedReferenceInThePackageOfTheClassGetsTheShortName() {
    myFixture.addFileToProject("p/Old.java", "package p;\n\npublic class Old {}")
    val user = myFixture.addFileToProject("p/User.java", """
      package p;

      public class User {
        p.Old a;
      }
      """.trimIndent())

    rename(findClass("p.Old"), "New")

    assertEquals("""
      package p;

      public class User {
        New a;
      }
      """.trimIndent(), textOf(user))
  }

  /** In the file of the class the copy of the class has the new name already when the reference binds. */
  @Test
  fun testReferenceToTheClassInItsOwnFileGetsTheNewName() {
    val file = myFixture.addFileToProject("p/Loader.java", """
      package p;

      class Loader {
        Loader next;
        p.Loader other;
      }
      """.trimIndent())

    rename(findClass("p.Loader"), "Reader")

    assertEquals("""
      package p;

      class Reader {
        Reader next;
        Reader other;
      }
      """.trimIndent(), textOf(file))
  }

  /** The delete of the colliding import and the edit of another reference of the file come before the bind of the qualified reference. */
  @Test
  fun testEarlierEditsOfTheFileComeBeforeTheBind() {
    myFixture.addFileToProject("pack1/MyList.java", "package pack1;\n\npublic class MyList {}")
    val usage = myFixture.addFileToProject("pack2/Usage.java", """
      package pack2;

      import java.util.List;
      import pack1.*;

      class Usage {
        List list;
        MyList a;
        pack1.MyList b;
      }
      """.trimIndent())

    rename(findClass("pack1.MyList"), "List")

    assertEquals("""
      package pack2;

      import pack1.*;

      class Usage {
        java.util.List list;
        List a;
        List b;
      }
      """.trimIndent(), textOf(usage))
  }

  /**
   * The user excludes the colliding import and the reference that comes through it. The import stays, so the form of the reference to the
   * renamed class keeps the package, and the import on demand is unused. The form sees only the usages that the user kept.
   */
  @Test
  fun testExcludedCollidingImportStaysAndTheRenamedClassIsQualified() {
    myFixture.addFileToProject("pack1/MyList.java", "package pack1;\n\npublic class MyList {}")
    val usage = myFixture.addFileToProject("pack2/Usage.java", """
      package pack2;

      import java.util.List;
      import pack1.*;

      class Usage {
        List list;
        MyList a;
      }
      """.trimIndent())

    val plan = plan(findClass("pack1.MyList"), "List") as ModPlan.AcceptedPlan
    val excludedPlaces = placesAt(plan, usage, textOf(usage).indexOf("java.util.List")) +
                         placesAt(plan, usage, textOf(usage).indexOf("List list"))
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(2)
    assertEquals("""
      package pack2;

      import java.util.List;

      class Usage {
        List list;
        pack1.List a;
      }
      """.trimIndent(), textOf(usage))
  }

  /**
   * The plan decides the form on the code before the write, with the colliding import ignored. The write decides it again in the copy,
   * where that import is deleted. Both forms are the same in the data of [RenameClassTest.testCollision].
   */
  @Test
  fun testFormOfThePlanIsTheFormOfTheWrite() {
    myFixture.testDataPath = JavaTestUtil.getJavaTestDataPath() + "/refactoring/renameClass/collision"
    myFixture.copyDirectoryToProject("before", "")
    val aClass = findClass("pack1.MyList")
    val expectedForms = mapOf("Usage" to listOf(ChangedClassForm.KEPT),
                              "Usage2" to listOf(ChangedClassForm.KEPT),
                              "Usage3" to listOf(ChangedClassForm.IMPORTED))
    for ([className, expected] in expectedForms) {
      val writeForms = ArrayList<ChangedClassForm>()
      val planForms = runReadActionBlocking {
        val file = findClass("pack2.$className").containingFile as PsiJavaFile
        val references = PsiTreeUtil.findChildrenOfType(file, PsiJavaCodeReferenceElement::class.java).filter { it.referenceName == "MyList" }
        val collidingImports = listOfNotNull(file.importList!!.findSingleClassImportStatement("java.util.List"))
        val planView = ChangedClassView(aClass, "List", collidingImports, null)
        val planForms = references.map { PsiJavaCodeReferenceElementImpl.formAfterChange(it, planView) }
        ModCommand.psiUpdate(ActionContext.from(null, file)) { updater ->
          val copies = references.map { updater.getWritable(it) }
          collidingImports.map { updater.getWritable(it) }.forEach { it.delete() }
          copies.mapTo(writeForms) { PsiJavaCodeReferenceElementImpl.formAfterChange(it, ChangedClassView(aClass, "List", listOf(), null)) }
        }
        planForms
      }
      assertEquals(expected, planForms, className)
      assertEquals(planForms, writeForms, className)
    }
  }

  /** A reference that a field of an inner class takes under the new name is qualified; the excluded one keeps the old text. */
  @Test
  fun testExcludedReferenceHiddenByAFieldOfTheNewNameKeepsItsText() {
    val outer = myFixture.addFileToProject("Outer.java", """
      public class Outer {
        int count;
        class Inner {
          int total;
          int get() { return count; }
          int twice() { return count * 2; }
        }
      }
      """.trimIndent())

    val plan = plan(fieldOf("Outer", "count")!!, "total") as ModPlan.AcceptedPlan
    val excludedPlaces = placesAt(plan, outer, textOf(outer).indexOf("count; }"))
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(1)
    assertEquals("""
      public class Outer {
        int total;
        class Inner {
          int total;
          int get() { return count; }
          int twice() { return Outer.this.total * 2; }
        }
      }
      """.trimIndent(), textOf(outer))
  }

  /** As in the legacy rename: the static import keeps the overload that keeps its name, and the call of the renamed one is qualified. */
  @Test
  fun testStaticImportOfTwoOverloadsStaysWhenOneIsRenamed() {
    myFixture.addFileToProject("p/A.java", """
      package p;

      public class A {
        public static void m(int i) {}
        public static void m(String s) {}
      }
      """.trimIndent())
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import static p.A.m;

      class User {
        void f() {
          m(1);
          m("s");
        }
      }
      """.trimIndent())
    val intOverload = runReadActionBlocking { methodsOf("p.A", "m").first { it.parameterList.parameters[0].type.canonicalText == "int" } }

    rename(intOverload, "n")

    assertEquals("""
      package q;

      import p.A;

      import static p.A.m;

      class User {
        void f() {
          A.n(1);
          m("s");
        }
      }
      """.trimIndent(), textOf(user))
  }

  /**
   * The renamer of the overloads adds the other overload after the search of the target. The analysis sees it, so the static import gets
   * the new name, as in the legacy rename.
   */
  @Test
  fun testStaticImportOfTwoOverloadsThatTheRenamerRenamesIsRenamedAsTheLegacyRenameDoes() {
    val aText = """
      package p;

      public class A {
        public static void m(int i) {}
        public static void m(String s) {}
      }
      """.trimIndent()
    val userText = """
      package q;

      import static p.A.m;

      class User {
        void f() {
          m(1);
          m("s");
        }
      }
      """.trimIndent()
    val a = myFixture.addFileToProject("p/A.java", aText)
    val user = myFixture.addFileToProject("q/User.java", userText)
    fun intOverload(): PsiMethod = runReadActionBlocking {
      methodsOf("p.A", "m").first { it.parameterList.parameters[0].type.canonicalText == "int" }
    }
    runInEdtAndWait {
      val processor = RenameProcessor(project, intOverload(), "n", false, false)
      processor.addRenamerFactory(AutomaticOverloadsRenamerFactory())
      processor.run()
    }
    val legacy = textOf(user)
    WriteCommandAction.runWriteCommandAction(project) {
      val documents = com.intellij.psi.PsiDocumentManager.getInstance(project)
      documents.getDocument(a)!!.setText(aText)
      documents.getDocument(user)!!.setText(userText)
      documents.commitAllDocuments()
    }

    rename(intOverload(), "n", ModPlanRenameTestSupport.withRenamersOf(AutomaticOverloadsRenamerFactory::class.java))

    assertEquals(legacy, textOf(user))
    assertFalse(legacy.contains("p.A.m;"), legacy)
  }

  /**
   * A call through a static import that a method of the new name takes is a collision and a reference at one place. The exclusion of the
   * place removes both, as in the legacy preview: the call keeps its text, and the other call is qualified.
   */
  @Test
  fun testExcludedPlaceOfACollisionWithAStaticImportKeepsItsText() {
    myFixture.addFileToProject("p/A.java", "package p;\n\npublic class A {\n  public static void foo() {}\n}")
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import static p.A.foo;

      class User {
        void bar() {}
        void f() {
          foo();
          foo();
        }
      }
      """.trimIndent())

    val plan = plan(methodsOf("p.A", "foo").single(), "bar") as ModPlan.AcceptedPlan
    val excludedPlaces = placesAt(plan, user, textOf(user).indexOf("foo();"))
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(1)
    assertEquals("""
      package q;

      import p.A;

      class User {
        void bar() {}
        void f() {
          foo();
          A.bar();
        }
      }
      """.trimIndent(), textOf(user))
  }

  /** As the legacy preview: the excluded single import of the renamed class stays, and the file gets an import of the new name. */
  @Test
  fun testExcludedSingleImportOfTheRenamedClass() {
    myFixture.addFileToProject("p/Old.java", "package p;\n\npublic class Old {}")
    val user = myFixture.addFileToProject("q/User.java", """
      package q;

      import p.Old;

      public class User {
        Old o = new Old();
      }
      """.trimIndent())

    val plan = plan(findClass("p.Old"), "New") as ModPlan.AcceptedPlan
    val excludedPlaces = placesAt(plan, user, textOf(user).indexOf("Old;"))
    val ready = inBackground { planWithout(excludedPlaces) } as ModPlan.AcceptedPlan
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    assertThat(excludedPlaces).hasSize(1)
    assertEquals("""
      package q;

      import p.New;
      import p.Old;

      public class User {
        New o = new New();
      }
      """.trimIndent(), textOf(user))
  }

  /** One comment names the class and a variable that the variable renamer renames: both subjects write the comment. */
  @Test
  fun testCommentThatNamesTwoRenamedElementsGetsBothNewNames() {
    myFixture.addFileToProject("Foo.java", "public class Foo {}")
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        void f() {
          // Foo foo
          Foo foo = new Foo();
        }
      }
      """.trimIndent())

    rename(findClass("Foo"), "Bar", variablesOn().with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, true))

    assertEquals("""
      public class User {
        void f() {
          // Bar bar
          Bar bar = new Bar();
        }
      }
      """.trimIndent(), textOf(user))
  }

  /**
   * The reference to the field holds the reference to the class. The class is written first and gets a longer name, so the reference to the
   * field moves.
   */
  @Test
  fun testReferenceThatAnEarlierSubjectMakesLongerGetsItsNewName() {
    myFixture.addFileToProject("Foo.java", """
      public class Foo {
        static Foo foo;
      }
      """.trimIndent())
    val user = myFixture.addFileToProject("User.java", """
      public class User {
        Object o = Foo.foo;
      }
      """.trimIndent())

    rename(findClass("Foo"), "FooBar", variablesOn())

    assertEquals("""
      public class User {
        Object o = FooBar.fooBar;
      }
      """.trimIndent(), textOf(user))
  }

  @Test
  fun testFieldAndItsUsageAreRenamed() {
    myFixture.addFileToProject("Counter.java", """
      public class Counter {
        int hits;
      }
      """.trimIndent())
    val reader = myFixture.addFileToProject("Reader.java", """
      public class Reader {
        int read(Counter counter) {
          return counter.hits;
        }
      }
      """.trimIndent())

    rename(fieldOf("Counter", "hits")!!, "count")

    assertNotNull(fieldOf("Counter", "count"))
    assertNull(fieldOf("Counter", "hits"))
    assertEquals("""
      public class Reader {
        int read(Counter counter) {
          return counter.count;
        }
      }
      """.trimIndent(), textOf(reader))
  }

  @Test
  fun testAnalyzeWritesNothing() {
    val plain = myFixture.addFileToProject("Plain.java", """
      public class Plain {
        int hits;
      }
      """.trimIndent())
    val reader = myFixture.addFileToProject("PlainReader.java", """
      public class PlainReader {
        int read(Plain plain) {
          return plain.hits;
        }
      }
      """.trimIndent())
    val plainText = textOf(plain)
    val readerText = textOf(reader)

    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Plain", "hits")!!, "count"))

    assertThat(ready.execution.affectedFiles).contains(plain.virtualFile, reader.virtualFile)
    assertEquals(plainText, textOf(plain))
    assertEquals(readerText, textOf(reader))
    assertNotNull(fieldOf("Plain", "hits"))
  }

  @Test
  fun testUsageInAReadOnlyFileIsRefused() {
    myFixture.addFileToProject("Signal.java", """
      public class Signal {
        int hits;
      }
      """.trimIndent())
    val locked = myFixture.addFileToProject("Locked.java", """
      public class Locked {
        int read(Signal signal) {
          return signal.hits;
        }
      }
      """.trimIndent())
    val lockedFile = locked.virtualFile
    val lockedText = textOf(locked)
    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Signal", "hits")!!, "count"))

    WriteAction.runAndWait<Exception> { lockedFile.isWritable = false }
    try {
      val result = assertInstanceOf(ModPlanExecutionResult.ReadOnly::class.java, execute(ready))

      assertThat(result.files).contains(lockedFile)
    }
    finally {
      WriteAction.runAndWait<Exception> { lockedFile.isWritable = true }
    }
    assertNotNull(fieldOf("Signal", "hits"))
    assertEquals(lockedText, textOf(locked))
  }

  @Test
  fun testAReadOnlyDeclarationIsRefused() {
    val sealed = myFixture.addFileToProject("Sealed.java", """
      public class Sealed {
        int hits;
      }
      """.trimIndent())
    val sealedFile = sealed.virtualFile
    val sealedText = textOf(sealed)
    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Sealed", "hits")!!, "count"))

    WriteAction.runAndWait<Exception> { sealedFile.isWritable = false }
    try {
      val result = assertInstanceOf(ModPlanExecutionResult.ReadOnly::class.java, execute(ready))

      assertThat(result.files).contains(sealedFile)
    }
    finally {
      WriteAction.runAndWait<Exception> { sealedFile.isWritable = true }
    }
    assertNotNull(fieldOf("Sealed", "hits"))
    assertEquals(sealedText, textOf(sealed))
  }

  @Test
  fun testAUsageOutsideTheProjectIsSkippedWithTheOption() {
    myFixture.addFileToProject("Meter.java", """
      public class Meter {
        int hits;
      }
      """.trimIndent())
    // A file with no directory is outside the content of the project, as a file of a library is.
    val viewer = runReadActionBlocking {
      PsiFileFactory.getInstance(project).createFileFromText("Viewer.java", JavaFileType.INSTANCE, """
        public class Viewer {
          int read(Meter meter) {
            return meter.hits;
          }
        }
        """.trimIndent(), 0, true)
    }
    val viewerFile = viewer.virtualFile
    val viewerText = textOf(viewer)
    val field = fieldOf("Meter", "hits")!!

    // The project scope does not hold the file, so the request searches the file itself.
    fun planWithViewerScope(options: ModPlanOptionValues): ModPlan.AcceptedPlan {
      val plan = inBackground {
        val request = ModPlanRenameRefactoring.request(project, field, "count", substitute = true, options, LocalSearchScope(viewer))
        ModPlanRenameRefactoring.getInstance().plan(request)
      }
      return assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan)
    }

    val planOfEveryUsage = planWithViewerScope(ModPlanOptionValues.EMPTY)
    assertTrue(planOfEveryUsage.usages.any { it.virtualFile == viewerFile })

    val planOfProjectUsages = planWithViewerScope(ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SKIP_NON_PROJECT_USAGES, true))
    assertFalse(planOfProjectUsages.usages.any { it.virtualFile == viewerFile })
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(planOfProjectUsages))
    assertNotNull(fieldOf("Meter", "count"))
    assertEquals(viewerText, textOf(viewer))
  }

  @Test
  fun testAReadOnlyUsageRefusesTheWrite() {
    myFixture.addFileToProject("Meter.java", """
      public class Meter {
        int hits;
      }
      """.trimIndent())
    val viewer = myFixture.addFileToProject("Viewer.java", """
      public class Viewer {
        int read(Meter meter) {
          return meter.hits;
        }
      }
      """.trimIndent())
    val viewerFile = viewer.virtualFile

    WriteAction.runAndWait<Exception> { viewerFile.isWritable = false }
    try {
      val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Meter", "hits")!!, "count"))

      assertInstanceOf(ModPlanExecutionResult.ReadOnly::class.java, execute(ready))
    }
    finally {
      WriteAction.runAndWait<Exception> { viewerFile.isWritable = true }
    }
    assertNotNull(fieldOf("Meter", "hits"))
  }

  @Test
  fun testACollisionOfARelatedRenameLeavesTheVariableOut() {
    myFixture.addFileToProject("Gear.java", """
      public class Gear {
      }
      """.trimIndent())
    val box = myFixture.addFileToProject("Box.java", """
      public class Box {
        void use() {
          Gear gear = null;
          int cog = 0;
        }
      }
      """.trimIndent())

    rename(findClass("Gear"), "Cog", variablesOn())

    assertEquals("""
      public class Box {
        void use() {
          Cog gear = null;
          int cog = 0;
        }
      }
      """.trimIndent(), textOf(box))
  }

  @Test
  fun testAnInvalidNewNameIsRefused() {
    val gauge = myFixture.addFileToProject("Gauge.java", """
      public class Gauge {
        int hits;
      }
      """.trimIndent())
    val gaugeText = textOf(gauge)

    val refused = assertInstanceOf(ModPlan.RefusedPlan::class.java, plan(fieldOf("Gauge", "hits")!!, "not a name"))

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
    assertEquals(gaugeText, textOf(gauge))
    assertNotNull(fieldOf("Gauge", "hits"))
  }

  @Test
  fun testARenameOfTheCaseRenamesTheFile() {
    myFixture.addFileToProject("gauge.java", """
      public class gauge {
      }
      """.trimIndent())

    rename(findClass("gauge"), "Gauge")

    assertEquals("Gauge.java", runReadActionBlocking { findClass("Gauge").containingFile.name })
  }

  @Test
  fun testPlanRunsOnlyOnce() {
    myFixture.addFileToProject("Once.java", """
      public class Once {
        int hits;
      }
      """.trimIndent())
    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Once", "hits")!!, "count"))
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))

    val second = execute(ready)

    assertInstanceOf(ModPlanExecutionResult.Stale::class.java, second)
    assertNotNull(fieldOf("Once", "count"))
  }

  @Test
  fun testAnUncommittedChangeStopsThePlan() {
    val pulse = myFixture.addFileToProject("Pulse.java", """
      public class Pulse {
        int hits;
      }
      """.trimIndent())
    val ready = assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(fieldOf("Pulse", "hits")!!, "count"))
    val document = runReadActionBlocking { FileDocumentManager.getInstance().getDocument(pulse.virtualFile)!! }
    (com.intellij.psi.PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx).disableBackgroundCommit(myFixture.testRootDisposable)

    WriteCommandAction.runWriteCommandAction(project) { document.insertString(0, "// a note\n") }
    assertTrue(runReadActionBlocking { com.intellij.psi.PsiDocumentManager.getInstance(project).isUncommited(document) },
               "the fixture committed the change, so this test proves nothing")

    assertInstanceOf(ModPlanExecutionResult.Stale::class.java, execute(ready))
    assertTrue(runReadActionBlocking { document.text }.contains("int hits;"))
    assertNotNull(fieldOf("Pulse", "hits"))
  }

  /** @return the places of [plan] in [file] that hold [offset] */
  private fun placesAt(plan: ModPlan.AcceptedPlan, file: PsiFile, offset: Int): List<SmartPsiFileRange> = runReadActionBlocking {
    plan.usages.filter { place ->
      val range = place.range
      place.virtualFile == file.virtualFile && range != null && range.startOffset <= offset && offset < range.endOffset
    }
  }

  private fun <T> inBackground(action: () -> T): T {
    return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(Callable { runReadActionBlocking(action) }))
  }

  /**
   * Runs the chain of [request] without a user: each option of a form is answered with [answer], and an option that the request answers is
   * not asked. The run stops at the first custom question, which needs a dialog.
   *
   * @return every question that the chain asks, in its order, up to the first custom one
   */
  private fun askedQuestions(
    request: ModPlanRequest,
    answer: (ModPlanOptionValues, ModPlanOption<*>) -> ModPlanOptionValues = { values, option -> withAnswerOff(values, option) },
  ): List<ModPlanQuestion> {
    val asked = ArrayList<ModPlanQuestion>()
    val chain = ModPlanRenameRefactoring.getInstance()::chain
    inBackground {
      var result = ModPlanChain.runToQuestions(request, chain)
      while (result is ModPlanChain.ChainResult.Asked<ModPlanFinalStep<ModPlan>>) {
        val question = result.question
        asked.add(question)
        if (question !is ModPlanQuestion.Form) break
        val answers = question.options().fold(result.answers, answer)
        result = ModPlanChain.runAfterAnswers(request, chain, result, answers)
      }
    }
    return asked
  }

  /** @return [values] with [option] off: false for a boolean option, nothing chosen for a text option */
  @Suppress("UNCHECKED_CAST")
  private fun withAnswerOff(values: ModPlanOptionValues, option: ModPlanOption<*>): ModPlanOptionValues {
    if (option.type == String::class.java) {
      return values.with(option as ModPlanOption<String>, "")
    }
    return values.with(option as ModPlanOption<Boolean>, false)
  }

  private fun plan(element: PsiElement, newName: String, options: ModPlanOptionValues = ModPlanOptionValues.EMPTY): ModPlan = inBackground {
    val request = ModPlanRenameRefactoring.request(project, element, newName, substitute = true, options)
    lastRequest = request
    ModPlanRenameRefactoring.getInstance().plan(request)
  }

  /** The request of the last [plan]. */
  private var lastRequest: ModPlanRequest? = null

  /** @return the plan of the request of the last [plan] without [excludedUsages], as the flow plans after a preview; call it in [inBackground] */
  private fun planWithout(excludedUsages: List<SmartPsiFileRange>): ModPlan {
    val request = lastRequest!!
    val excluded = runReadActionBlocking { ModPlanRefactoring.excludedUsagesOf(excludedUsages) }
    return ModPlanRenameRefactoring.getInstance()
      .plan(ModPlanChain.withOptionValues(request, request.optionValues().with(ModPlanRefactoring.EXCLUDED_USAGES, excluded)))
  }

  private fun rename(element: PsiElement, newName: String, options: ModPlanOptionValues = ModPlanOptionValues.EMPTY) {
    val ready = when (val plan = plan(element, newName, options)) {
      is ModPlan.RefusedPlan -> throw AssertionError("refused: ${plan.reason} ${plan.message}")
      is ModPlan.AcceptedPlan -> plan
    }
    val messages = ready.conflicts.conflicts.map { it.messages }
    assertFalse(ready.conflicts.needsConfirmation(), "unexpected conflicts: $messages")
    assertInstanceOf(ModPlanExecutionResult.Applied::class.java, execute(ready))
  }

  private fun variablesOn(): ModPlanOptionValues = ModPlanRenameTestSupport.withRenamersOf(AutomaticVariableRenamerFactory::class.java)

  private fun variablesId(): String = ModPlanRenameTestSupport.renamerIdOf(AutomaticVariableRenamerFactory::class.java)

  /**
   * @return the questions that the rename of [field] to `some` asks, see [askedQuestions], with only the renamer of a
   * [TestFieldRenamerFactory] of [elementsOf] on
   */
  private fun questionsWithTestRenamer(field: PsiField, elementsOf: (PsiField) -> List<PsiNamedElement>): List<ModPlanQuestion> {
    ExtensionTestUtil.addExtensions(AutomaticRenamerFactory.EP_NAME, listOf(TestFieldRenamerFactory(elementsOf)), myFixture.testRootDisposable)
    val options = ModPlanRenameTestSupport.withRenamersOf(TestFieldRenamerFactory::class.java)
    val request = runReadActionBlocking { ModPlanRenameRefactoring.request(project, field, "some", substitute = true, options) }
    return askedQuestions(request)
  }

  /** Writes the files of [ready] on the EDT, as [ModPlanExecutor.execute] needs. */
  private fun execute(ready: ModPlan.AcceptedPlan): ModPlanExecutionResult = runInEdtAndGet { ModPlanExecutor.execute(ready.execution, true) }

  private fun textOf(file: PsiFile): String = runReadActionBlocking { file.text }

  private fun methodsOf(className: String, name: String): Array<PsiMethod> = runReadActionBlocking {
    findClass(className).findMethodsByName(name, false)
  }

  private fun fieldOf(className: String, name: String): PsiField? = runReadActionBlocking { findClass(className).findFieldByName(name, false) }

  private fun runMethod(className: String) = methodsOf(className, "run").single()

  private fun findClass(name: String): PsiClass = runReadActionBlocking {
    JavaPsiFacade.getInstance(project).findClass(name, GlobalSearchScope.projectScope(project))!!
  }

  private fun findPackage(name: String): PsiPackage = runReadActionBlocking { JavaPsiFacade.getInstance(project).findPackage(name)!! }

  private companion object {
    private val projectFixture = lightJavaProjectFixture()

    const val SCOPE_TEXT = """
      public class Main {
        void m() {}
        void f() {
          m();
          m();
          m();
        }
      }
      """
  }
}

/** Suggests the elements of [elementsOf] a renamed field, with the names that [AutomaticRenamer.suggestAllNames] gives. */
private class TestFieldRenamerFactory(private val elementsOf: (PsiField) -> List<PsiNamedElement>) : AutomaticRenamerFactory {
  override fun isApplicable(element: PsiElement): Boolean = element is PsiField

  override fun getOptionName(): String = "Rename test elements"

  override fun isEnabled(): Boolean = true

  override fun setEnabled(enabled: Boolean) {
  }

  override fun createRenamer(element: PsiElement, newName: String, usages: Collection<UsageInfo>): AutomaticRenamer {
    val field = element as PsiField
    return object : AutomaticRenamer() {
      init {
        myElements.addAll(elementsOf(field))
        suggestAllNames(field.name, newName)
      }

      override fun getDialogTitle(): String = "Rename Test Elements"

      override fun getDialogDescription(): String = "Rename test elements to:"

      override fun entityName(): String = "Test element"
    }
  }
}

/** A light element named [elementName] that gives the file and the text offset of [field], as a light accessor of the field may give. */
private class ElementAtOffsetOfField(private val field: PsiField, private val elementName: String) : FakePsiElement() {
  override fun getParent(): PsiElement = field

  override fun getName(): String = elementName

  override fun getTextOffset(): Int = field.textOffset
}
