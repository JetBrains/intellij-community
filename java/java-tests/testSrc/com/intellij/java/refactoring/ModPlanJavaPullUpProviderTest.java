// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanExecutionResult;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the Java pull up on the ModPlan engine does that the twins of the legacy tests do not check: the refusals, the options, and the
 * preview. The twins are {@link PullUpOnModPlanTest} and {@link PullUpMultifileOnModPlanTest}.
 */
@TestApplication
public class ModPlanJavaPullUpProviderTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testATargetThatIsNoBaseClassIsRefused() {
    addClass("class Base {}");
    addClass("class Other {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");

    ModPlan.RefusedPlan refusal = assertInstanceOf(ModPlan.RefusedPlan.class, createPlan(source, createOptionValues("Other", findMethod(source, "foo"))));

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusal.getReason());
  }

  @Test
  public void testAMemberKeyThatNamesNoMemberIsRefused() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
      .with(ModPlanPullUpOptions.MEMBERS, "bar /src/Source.java:1:1");

    ModPlan.RefusedPlan refusal = assertInstanceOf(ModPlan.RefusedPlan.class, createPlan(source, optionValues));

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusal.getReason());
  }

  /**
   * A local class has no qualified name, so the key of its place names it. Before: {@code Base} and {@code Source} are local classes,
   * and {@code Source} extends {@code Base}. After: {@code foo} is in {@code Base}.
   */
  @Test
  public void testPullUpIntoALocalClassNamedByItsPlace() {
    PsiClass outer = addClass("class Outer { void m() { class Base {} class Source extends Base { void foo() {} } } }");
    PsiClass base = findLocalClass(outer, "Base");
    PsiClass source = findLocalClass(outer, "Source");
    String targetKey = ReadAction.computeBlocking(() -> ModPlanPullUpOptions.createMemberKey(base));

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, createOptionValues(targetKey, findMethod(source, "foo")))));

    assertEquals("class Outer { void m() { class Base {\n    void foo() {}\n} class Source extends Base {\n} } }", getText("Outer"));
  }

  /** The owner check passes only a class, so the test calls {@code prepare} on the pointer of a method. */
  @Test
  public void testPrepareRefusesAPointerThatIsNoClass() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    ModPlanPullUpProvider provider = findJavaProvider();
    ModPlanRequest request = ReadAction.computeBlocking(() -> new ModPlanRequest(
      codeInsightFixture.get().getProject(), List.of(SymbolPointer.of(findMethod(source, "foo"))), ModPlanOptionValues.EMPTY));

    ModPlanPullUpProvider.Preparation preparation = runInBackground(() -> ModPlanTestUtil.runAnswering(
      request,
      chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()),
      (_, values) -> values));

    assertEquals(ModPlanPullUpProvider.Preparation.refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE), preparation);
  }

  @Test
  public void testAKeyThatNamesNoBaseClassIsRefused() {
    PsiClass outer = addClass("class Outer { void m() { class Base {} class Other {} class Source extends Base { void foo() {} } } }");
    PsiClass other = findLocalClass(outer, "Other");
    PsiClass source = findLocalClass(outer, "Source");
    String otherKey = ReadAction.computeBlocking(() -> ModPlanPullUpOptions.createMemberKey(other));

    ModPlan.RefusedPlan refusal =
      assertInstanceOf(ModPlan.RefusedPlan.class, createPlan(source, createOptionValues(otherKey, findMethod(source, "foo"))));

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusal.getReason());
  }

  @Test
  public void testNoMemberIsRefused() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY.with(ModPlanPullUpOptions.TARGET_CLASS, "Base");

    ModPlan.RefusedPlan refusal = assertInstanceOf(ModPlan.RefusedPlan.class, createPlan(source, optionValues));

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusal.getReason());
  }

  /** The legacy handler is not dumb aware, so the engine does not offer the pull up while the indexes are built. */
  @Test
  public void testThePullUpIsNotSupportedInDumbMode() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    ModPlanRequest request = createRequest(source, createOptionValues("Base", findMethod(source, "foo")));

    assertTrue(isSupported(request));
    DumbModeTestUtils.runInDumbModeSynchronously(codeInsightFixture.get().getProject(), () -> assertFalse(isSupported(request)));
  }

  /**
   * A usage that the user excluded in the preview keeps its text, and the other usage changes. Before: {@code Source.bar()} in two files.
   * After: {@code Base.bar()} in the first, and {@code Source.bar()} in the second.
   */
  @Test
  public void testAnExcludedUsageOfAStaticMethodStaysAsItIs() {
    addClass("interface Base {}");
    PsiClass source = addClass("class Source implements Base { static void bar() {} }");
    addClass("class First { void m() { Source.bar(); } }");
    addClass("class Second { void m() { Source.bar(); } }");
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "bar"));
    ModPlan.AcceptedPlan first = assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues));
    assertEquals(2, first.getUsages().size());
    SmartPsiFileRange secondUsage = first.getUsages().stream()
      .filter(usage -> "Second.java".equals(usage.getVirtualFile().getName()))
      .findFirst().orElseThrow();
    String excluded = ModPlanRefactoring.excludedUsagesOf(List.of(secondUsage));

    ModPlan.AcceptedPlan second =
      assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues.with(ModPlanRefactoring.EXCLUDED_USAGES, excluded)));
    execute(second);

    assertEquals(2, second.getUsages().size());
    assertEquals("interface Base {\n    static void bar() {}\n}", getText("Base"));
    assertEquals("class Source implements Base {\n}", getText("Source"));
    assertEquals("class First { void m() { Base.bar(); } }", getText("First"));
    assertEquals("class Second { void m() { Source.bar(); } }", getText("Second"));
  }

  /** The Javadoc of the method that becomes abstract stays in the source class only: the policy is as is. */
  @Test
  public void testTheJavadocOfAnAbstractMethodStaysInTheSourceClassAsIs() {
    pullUpDocumentedMethodAsAbstract(ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS,
                                     "abstract class Base {\n    abstract void foo();\n}",
                                     "class Source extends Base { /** Doc. */\n@Override\nvoid foo() {} }");
  }

  @Test
  public void testTheJavadocOfAnAbstractMethodIsInBothClassesWhenCopied() {
    pullUpDocumentedMethodAsAbstract(ModPlanJavaPullUpOptions.DocCommentChoice.COPY,
                                     "abstract class Base {\n    /** Doc. */\n    abstract void foo();\n}",
                                     "class Source extends Base { /** Doc. */\n@Override\nvoid foo() {} }");
  }

  @Test
  public void testTheJavadocOfAnAbstractMethodGoesToTheBaseClassWhenMoved() {
    pullUpDocumentedMethodAsAbstract(ModPlanJavaPullUpOptions.DocCommentChoice.MOVE,
                                     "abstract class Base {\n    /** Doc. */\n    abstract void foo();\n}",
                                     "class Source extends Base { @Override\nvoid foo() {} }");
  }

  /**
   * Before: {@code /** Doc. *}{@code /} on {@code Source.foo()}. The method goes to {@code Base} as an abstract method, and the policy
   * decides which of the two classes keeps the Javadoc.
   */
  private void pullUpDocumentedMethodAsAbstract(@NotNull ModPlanJavaPullUpOptions.DocCommentChoice choice,
                                                @NotNull String expectedBase,
                                                @NotNull String expectedSource) {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { /** Doc. */ void foo() {} }");
    String key = ReadAction.computeBlocking(() -> ModPlanPullUpOptions.createMemberKey(findMethod(source, "foo")));
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
      .with(ModPlanPullUpOptions.MEMBERS, key)
      .with(ModPlanPullUpOptions.ABSTRACT_MEMBERS, key)
      .with(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY, choice);

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues)));

    assertEquals(expectedBase, getText("Base"));
    assertEquals(expectedSource, getText("Source"));
  }

  /**
   * Legacy fails on this input: it moves the statement for each field and deletes it twice. The plan moves the statement once, with the
   * first field. Before: {@code if (c) { f = "1"; g = "2"; } else { f = "3"; g = "4"; }} in {@code Source(boolean c)}.
   * After: the same statement in {@code Base(boolean c)}, and {@code Source(boolean c)} calls {@code super(c)}.
   */
  @Test
  public void testMoveStatementThatAssignsTwoFieldsOnce() {
    addClass("class Base {}");
    PsiClass source = addClass("""
      class Source extends Base {
        String f;
        String g;

        Source(boolean c) {
          if (c) {
            f = "1";
            g = "2";
          }
          else {
            f = "3";
            g = "4";
          }
        }
      }""");

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, createOptionValues("Base", findField(source, "f"), findField(source, "g")))));

    assertEquals("""
                   class Base {
                       String f;
                       String g;

                       Base(boolean c) {
                           if (c) {
                             f = "1";
                             g = "2";
                           }
                           else {
                             f = "3";
                             g = "4";
                           }
                       }
                   }""", getText("Base"));
    assertEquals("""
                   class Source extends Base {

                       Source(boolean c) {
                           super(c);
                       }
                   }""", getText("Source"));
  }


  private static final String DUPLICATE_BODY =
    "System.out.println(\"hello\"); System.out.println(\"hello\"); System.out.println(\"hello\"); System.out.println(\"hello\");";
  private static final @Language("JAVA") String SOURCE_BEFORE = "class Source extends Base { void foo() { " + DUPLICATE_BODY + " } }";
  private static final @Language("JAVA") String FIRST_BEFORE = "class First extends Base { void bar() { " + DUPLICATE_BODY + " } }";
  private static final @Language("JAVA") String SECOND_BEFORE = "class Second extends Base { void baz() { " + DUPLICATE_BODY + " } }";
  private static final String BASE_AFTER = "class Base {\n    void foo() { " + DUPLICATE_BODY + " }\n}";
  private static final String FIRST_REPLACED = "class First extends Base { void bar() {\n    foo();\n} }";
  private static final String SECOND_REPLACED = "class Second extends Base { void baz() {\n    foo();\n} }";

  /** The option is off by default, so the pull up leaves the code that equals the moved body as it is. */
  @Test
  public void testTheDuplicatesStayWhenTheOptionIsOff() {
    PsiClass source = addClassesWithDuplicates();

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, createOptionValues("Base", findMethod(source, "foo")))));

    assertEquals(BASE_AFTER, getText("Base"));
    assertEquals(FIRST_BEFORE, getText("First"));
    assertEquals(SECOND_BEFORE, getText("Second"));
  }

  /**
   * Before: {@code Source.foo()} has four statements, and {@code First.bar()} and {@code Second.baz()} have the same four. The answer
   * chooses the match in {@code First}. After: {@code First.bar()} calls {@code foo()}, and {@code Second.baz()} is as before.
   */
  @Test
  public void testOnlyTheChosenDuplicateIsReplaced() {
    PsiClass source = addClassesWithDuplicates();
    String firstKey = createDuplicateKey("First", "bar");
    String secondKey = createDuplicateKey("Second", "baz");
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo"))
      .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true)
      .withChosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, List.of(firstKey, secondKey), List.of(firstKey));

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues)));

    assertEquals(BASE_AFTER, getText("Base"));
    assertEquals(FIRST_REPLACED, getText("First"));
    assertEquals(SECOND_BEFORE, getText("Second"));
  }

  /** The user was asked and chose no match: no match is replaced, although the option is on. */
  @Test
  public void testNoDuplicateIsReplacedWhenTheAnswerChoosesNone() {
    PsiClass source = addClassesWithDuplicates();
    String firstKey = createDuplicateKey("First", "bar");
    String secondKey = createDuplicateKey("Second", "baz");
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo"))
      .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true)
      .withChosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, List.of(firstKey, secondKey), List.of());

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues)));

    assertEquals(BASE_AFTER, getText("Base"));
    assertEquals(FIRST_BEFORE, getText("First"));
    assertEquals(SECOND_BEFORE, getText("Second"));
  }

  /**
   * The engine refuses to write a plan after a file of it changed: the plan is stale. So a change of {@code First.bar()} after the analysis
   * stops the whole pull up, and no text changes.
   */
  @Test
  public void testAChangeAfterTheAnalysisMakesThePlanStaleAndWritesNothing() {
    PsiClass source = addClassesWithDuplicates();
    String firstKey = createDuplicateKey("First", "bar");
    String secondKey = createDuplicateKey("Second", "baz");
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo"))
      .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true)
      .withChosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, List.of(firstKey, secondKey), List.of(firstKey, secondKey));
    ModPlan.AcceptedPlan plan = assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues));
    PsiClass first = ReadAction.computeBlocking(() -> codeInsightFixture.get().findClass("First"));
    WriteCommandAction.runWriteCommandAction(codeInsightFixture.get().getProject(), () -> {
      PsiStatement[] statements = findMethod(first, "bar").getBody().getStatements();
      statements[2].replace(JavaPsiFacade.getElementFactory(first.getProject()).createStatementFromText("System.out.println(\"bye\");", first));
    });

    ModPlanExecutionResult result = EdtTestUtil.runInEdtAndGet(() -> ModPlanExecutor.execute(plan.getExecution(), false, plan.getWriteEvents()));

    assertInstanceOf(ModPlanExecutionResult.Stale.class, result);
    assertEquals(SOURCE_BEFORE, getText("Source"));
    assertEquals("class Base {}", getText("Base"));
  }

  /**
   * The strict check of the edit: the recorded match of {@code First} ends at the third statement, but the finder on the copy finds a
   * match that ends at the fourth. The ends differ, so the edit does not replace it. The match of {@code Second} is as recorded, and it
   * is replaced.
   */
  @Test
  public void testAMatchWithAnotherEndThanTheRecordedOneIsNotReplaced() {
    PsiClass source = addClassesWithDuplicates();
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo")).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanPullUpProvider provider = findJavaProvider();
    ModPlanRequest request = createRequest(source, optionValues);
    ModPlanPullUpProvider.Preparation.Ready ready = assertInstanceOf(ModPlanPullUpProvider.Preparation.Ready.class, runInBackground(
      () -> ModPlanTestUtil.runAnswering(request, chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()), (question, values) -> chooseAll(question, values))));
    List<ModPlanPullUpProvider.Duplicate> shortened = ReadAction.computeBlocking(() -> ContainerUtil.map(ready.duplicates(), duplicate -> {
      PsiElement start = Objects.requireNonNull(duplicate.start().getElement());
      if (!"First.java".equals(start.getContainingFile().getName())) return duplicate;
      PsiStatement[] statements = PsiTreeUtil.getParentOfType(start, PsiMethod.class).getBody().getStatements();
      return new ModPlanPullUpProvider.Duplicate(duplicate.memberKey(), duplicate.methodName(), duplicate.matchKey(), duplicate.start(),
                                                 SmartPointerManager.createPointer(statements[2]), null);
    }));

    ModPlanPullUpProvider.Analysis analysis = runInBackground(
      () -> provider.analyze(request.subjects().getFirst(), request, ModPlanPullUpProvider.Preparation.ready(shortened)));
    ModPlanAnalysisResult.Found found = assertInstanceOf(ModPlanAnalysisResult.Found.class, analysis.result());
    ModPlan.AcceptedPlan plan = assertInstanceOf(ModPlan.AcceptedPlan.class, runInBackground(() -> ModPlan.createPlan(
      found.edits(), found.conflicts(), "Pull Up", "refactoring.pull.up", Objects.requireNonNull(source.getContainingFile()), false)));
    execute(plan);

    assertEquals(BASE_AFTER, getText("Base"));
    assertEquals(FIRST_BEFORE, getText("First"));
    assertEquals(SECOND_REPLACED, getText("Second"));
  }

  /**
   * The preparation holds the duplicates that the user chose, and the analysis gives one edit for the whole change: the replacement is no
   * second edit.
   */
  @Test
  public void testThePreparationHoldsTheChosenDuplicatesAndTheAnalysisHasOneEdit() {
    PsiClass source = addClassesWithDuplicates();
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo")).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanPullUpProvider provider = findJavaProvider();
    ModPlanRequest request = createRequest(source, optionValues);

    ModPlanPullUpProvider.Preparation preparation = runInBackground(() -> ModPlanTestUtil.runAnswering(
      request, chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()), (question, values) -> chooseAll(question, values)));

    ModPlanPullUpProvider.Preparation.Ready ready = assertInstanceOf(ModPlanPullUpProvider.Preparation.Ready.class, preparation);
    assertEquals(2, ready.duplicates().size());
    assertEquals(Set.of(createDuplicateKey("First", "bar"), createDuplicateKey("Second", "baz")),
                 ready.duplicates().stream().map(ModPlanPullUpProvider.Duplicate::matchKey).collect(Collectors.toSet()));
    ModPlanPullUpProvider.Analysis analysis = runInBackground(() -> provider.analyze(request.subjects().getFirst(), request, ready));
    assertEquals(1, assertInstanceOf(ModPlanAnalysisResult.Found.class, analysis.result()).edits().size());
  }

  /**
   * Java 7 has no default methods, so the method goes to the interface as abstract and has no body to call. Before: {@code Source} and
   * {@code First} implement {@code Base} and have the same statements. After the preparation: no match to ask about.
   */
  @Test
  public void testNoDuplicateIsFoundForAnInterfaceWithNoDefaultMethods() {
    IdeaTestUtil.withLevel(codeInsightFixture.get().getModule(), LanguageLevel.JDK_1_7, () -> {
      addClass("interface Base {}");
      PsiClass source = addClass("class Source implements Base { public void foo() { " + DUPLICATE_BODY + " } }");
      addClass("class First implements Base { void bar() { " + DUPLICATE_BODY + " } }");
      ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo"))
        .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
      ModPlanPullUpProvider provider = findJavaProvider();
      ModPlanRequest request = createRequest(source, optionValues);

      ModPlanPullUpProvider.Preparation preparation = runInBackground(() -> ModPlanTestUtil.runAnswering(
        request, chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()), (question, values) -> chooseAll(question, values)));

      assertEquals(List.of(), assertInstanceOf(ModPlanPullUpProvider.Preparation.Ready.class, preparation).duplicates());
    });
  }

  /** An unanswered match is not replaced, also in a unit test: the answer must name it. */
  @Test
  public void testAMatchThatTheAnswerDoesNotNameIsNotReplaced() {
    PsiClass source = addClassesWithDuplicates();
    ModPlanOptionValues optionValues = createOptionValues("Base", findMethod(source, "foo")).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, optionValues)));

    assertEquals(BASE_AFTER, getText("Base"));
    assertEquals(FIRST_BEFORE, getText("First"));
    assertEquals(SECOND_BEFORE, getText("Second"));
  }

  /**
   * D3, a neighbour class. Before: {@code AImpl2.bar} has the code of {@code AImpl1.foo} and returns a {@code String}, and {@code AImpl4}
   * is no heir of {@code AImpl1}, but has {@code Object foo()}. After the move, {@code AImpl4.foo} overrides {@code A.foo}. The
   * replacement would change {@code A.foo} to {@code String}, and {@code AImpl4.foo} would not compile. So the match is not offered.
   */
  @Test
  public void testAMatchThatChangesTheReturnTypeIsNotOfferedWhenANeighbourClassWillOverrideTheMethod() {
    addClass("class A {}");
    PsiClass source = addClass("class AImpl1 extends A { Object foo() { return \"x\"; } }");
    addClass("class AImpl2 extends A { String bar() { String s = \"x\"; return s; } }");
    addClass("class AImpl4 extends A { Object foo() { return \"z\"; } }");
    ModPlanOptionValues optionValues = createOptionValues("A", findMethod(source, "foo")).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanPullUpProvider provider = findJavaProvider();
    ModPlanRequest request = createRequest(source, optionValues);

    ModPlanPullUpProvider.Preparation preparation = runInBackground(() -> ModPlanTestUtil.runAnswering(
      request, chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()), (question, values) -> chooseAll(question, values)));

    assertEquals(List.of(), assertInstanceOf(ModPlanPullUpProvider.Preparation.Ready.class, preparation).duplicates());
  }

  /** Without a neighbour class that has a method with the signature, the same match is offered, with the new return type. */
  @Test
  public void testAMatchThatChangesTheReturnTypeIsOfferedWhenNoClassWillOverrideTheMethod() {
    addClass("class A {}");
    PsiClass source = addClass("class AImpl1 extends A { Object foo() { return \"x\"; } }");
    addClass("class AImpl2 extends A { String bar() { String s = \"x\"; return s; } }");
    ModPlanOptionValues optionValues = createOptionValues("A", findMethod(source, "foo")).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanPullUpProvider provider = findJavaProvider();
    ModPlanRequest request = createRequest(source, optionValues);

    ModPlanPullUpProvider.Preparation preparation = runInBackground(() -> ModPlanTestUtil.runAnswering(
      request, chainBuilder -> provider.prepare(chainBuilder, request.subjects().getFirst()), (question, values) -> chooseAll(question, values)));

    List<ModPlanPullUpProvider.Duplicate> duplicates = assertInstanceOf(ModPlanPullUpProvider.Preparation.Ready.class, preparation).duplicates();
    assertEquals(1, duplicates.size());
    assertEquals("java.lang.String", duplicates.getFirst().changedReturnType());
    assertEquals("foo", duplicates.getFirst().methodName());
  }

  @Test
  public void testTheKeyOfAMethodHasTheNameAndThePlace() {
    @Language("JAVA") String text = "class Source { void a() {} void b() {} }";
    PsiClass source = addClass(text);
    PsiMethod methodB = findMethod(source, "b");

    String key = ReadAction.computeBlocking(() -> ModPlanPullUpOptions.createMemberKey(methodB));

    assertEquals("b " + getPathOf(source) + ":1:" + (text.indexOf("b()") + 1), key);
  }

  /** A super interface entry takes the name from its text, and the text has a line break and a tab. */
  @Test
  public void testTheKeyOfASuperInterfaceEntryHasNoWhiteSpaceInTheName() {
    @Language("JAVA") String text = "abstract class Source implements Comparable<\n\tString> {}";
    PsiClass source = addClass(text);

    String key = ReadAction.computeBlocking(() -> {
      PsiJavaCodeReferenceElement entry = source.getImplementsList().getReferenceElements()[0];
      return ModPlanPullUpOptions.createMemberKey(entry);
    });

    assertEquals("Comparable<String> " + getPathOf(source) + ":1:" + (text.indexOf("Comparable") + 1), key);
  }

  /**
   * The implicit field and the implicit accessor of a record component have the place of the component. Only the accessor gets a key:
   * the field cannot go to an interface, the only kind of base of a record.
   */
  @Test
  public void testOnlyTheImplicitAccessorOfARecordComponentHasAKey() {
    @Language("JAVA") String text = "record Source(String label) {}";
    PsiClass source = addClass(text);

    List<String> keys = ReadAction.computeBlocking(() -> List.of(
      String.valueOf(ModPlanJavaPullUpOptions.createMemberInfoKey(new MemberInfo(source.findMethodsByName("label", false)[0]))),
      String.valueOf(ModPlanJavaPullUpOptions.createMemberInfoKey(new MemberInfo(source.findFieldByName("label", false))))));

    assertEquals(List.of("label " + getPathOf(source) + ":1:" + (text.indexOf("label") + 1), "null"), keys);
  }

  /** The implicit accessor of a record has no copy of its own, so the write finds it by the copy of the record component. */
  @Test
  public void testTheImplicitAccessorOfARecordGoesUpAsAbstract() {
    addClass("interface Base {}");
    PsiClass source = addClass("record Source(String label) implements Base {}");

    execute(assertInstanceOf(ModPlan.AcceptedPlan.class, createPlan(source, createOptionValues("Base", findMethod(source, "label")))));

    assertEquals("interface Base {\n    String label();\n}", getText("Base"));
    assertEquals("record Source(String label) implements Base {}", getText("Source"));
  }

  /** Answers the question of the duplicates as the start values of its form do: every match chosen. */
  private static @NotNull ModPlanOptionValues chooseAll(@NotNull ModPlanQuestion question, @NotNull ModPlanOptionValues values) {
    ModPlanQuestion.Form form =
      question instanceof ModPlanQuestion.Custom custom && custom.fallback() instanceof ModPlanQuestion.Form fallback ? fallback : null;
    ModPlanQuestion.Storage storage = form == null ? null : form.storage();
    return storage == null ? values : storage.load(values);
  }

  private @NotNull PsiClass addClassesWithDuplicates() {
    addClass("class Base {}");
    PsiClass source = addClass(SOURCE_BEFORE);
    addClass(FIRST_BEFORE);
    addClass(SECOND_BEFORE);
    return source;
  }

  /** @return the key of the match of {@code foo} in the method {@code methodName} of {@code className}: the place of its first statement */
  private @NotNull String createDuplicateKey(@NotNull String className, @NotNull String methodName) {
    return ReadAction.computeBlocking(() -> {
      PsiMethod method = findMethod(codeInsightFixture.get().findClass(className), methodName);
      return Objects.requireNonNull(ModPlanPullUpOptions.createPlaceKey("foo", method.getBody().getStatements()[0]));
    });
  }

  private static @NotNull ModPlanPullUpProvider findJavaProvider() {
    return ModPlanPullUpProvider.EP_NAME.getExtensionList().stream()
      .filter(candidate -> candidate.getClass().getSimpleName().equals("ModPlanJavaPullUpProvider"))
      .findFirst().orElseThrow();
  }

  private @NotNull PsiClass addClass(@Language("JAVA") @NotNull String text) {
    return codeInsightFixture.get().addClass(text);
  }

  private static @NotNull PsiClass findLocalClass(@NotNull PsiClass outer, @NotNull String name) {
    return ReadAction.computeBlocking(() -> PsiTreeUtil.findChildrenOfType(outer, PsiClass.class).stream()
      .filter(aClass -> name.equals(aClass.getName()))
      .findFirst().orElseThrow());
  }

  private static @NotNull String getPathOf(@NotNull PsiClass aClass) {
    return aClass.getContainingFile().getVirtualFile().getPath();
  }

  private static @NotNull PsiField findField(@NotNull PsiClass aClass, @NotNull String name) {
    return ReadAction.computeBlocking(() -> aClass.findFieldByName(name, false));
  }

  private static @NotNull PsiMethod findMethod(@NotNull PsiClass aClass, @NotNull String name) {
    return ReadAction.computeBlocking(() -> aClass.findMethodsByName(name, false)[0]);
  }

  private static @NotNull ModPlanOptionValues createOptionValues(@NotNull String targetName, @NotNull PsiMember @NotNull ... members) {
    String keys = ReadAction.computeBlocking(() -> Arrays.stream(members).map(ModPlanPullUpOptions::createMemberKey).collect(Collectors.joining("\n")));
    return ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, targetName)
      .with(ModPlanPullUpOptions.MEMBERS, keys);
  }

  private @NotNull ModPlanRequest createRequest(@NotNull PsiClass source, @NotNull ModPlanOptionValues optionValues) {
    return ReadAction.computeBlocking(
      () -> new ModPlanRequest(codeInsightFixture.get().getProject(), List.of(SymbolPointer.of(source)), optionValues));
  }

  private static boolean isSupported(@NotNull ModPlanRequest request) {
    return ReadAction.computeBlocking(() -> ModPlanPullUpRefactoring.getInstance().isSupported(request));
  }

  private @NotNull ModPlan createPlan(@NotNull PsiClass source, @NotNull ModPlanOptionValues optionValues) {
    ModPlanRequest request = createRequest(source, optionValues);
    return runInBackground(() -> ModPlanPullUpRefactoring.getInstance().plan(request));
  }

  private static void execute(@NotNull ModPlan.AcceptedPlan plan) {
    EdtTestUtil.runInEdtAndWait(
      () -> assertEquals(ModPlanExecutionResult.Applied.INSTANCE, ModPlanExecutor.execute(plan.getExecution(), false, plan.getWriteEvents())));
  }

  private @NotNull String getText(@NotNull String className) {
    return ReadAction.computeBlocking(() -> codeInsightFixture.get().findClass(className).getContainingFile().getText());
  }

  private static <T> T runInBackground(@NotNull Callable<T> computation) {
    return PlatformTestUtil.waitForFuture(
      ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.computeBlocking(computation::call)));
  }
}
