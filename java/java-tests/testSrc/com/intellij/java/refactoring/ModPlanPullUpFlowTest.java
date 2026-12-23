// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.CommonBundle;
import com.intellij.codeInsight.daemon.impl.quickfix.PullAsAbstractUpFix;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.options.CustomComponentExtension;
import com.intellij.codeInspection.options.OptCheckbox;
import com.intellij.codeInspection.options.OptCheckboxList;
import com.intellij.codeInspection.options.OptControl;
import com.intellij.codeInspection.options.OptGroup;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.find.findUsages.PsiElement2UsageTargetAdapter;
import com.intellij.java.JavaBundle;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModEditOptions;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.refactoring.listeners.JavaRefactoringListenerManager;
import com.intellij.refactoring.listeners.MoveMemberListener;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.RefactoringEventListener;
import com.intellij.refactoring.memberPullUp.JavaPullUpHandler;
import com.intellij.refactoring.memberPullUp.ModPlanJavaPullUpOptions;
import com.intellij.refactoring.memberPullUp.PullUpProcessor;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanExecutionResult;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi;
import com.intellij.refactoring.modplan.impl.ModPlanTestFlowUi;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.UsageTarget;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.messages.MessageBusConnection;
import kotlin.Unit;
import kotlin.jvm.functions.Function2;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The interactive Java pull up on the ModPlan engine: the question, its fallback form, the flow, and the quick fix.
 * The twins {@link PullUpOnModPlanTest} and {@link PullUpMultifileOnModPlanTest} check the written text of the legacy tests.
 */
@TestApplication
public class ModPlanPullUpFlowTest {
  private static final String REGISTRY_KEY = "refactoring.pullUp.modPlan";

  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  /** The members at the caret start the dialog, so they do not answer the question. */
  @Test
  public void testPreselectedMembersAloneDoNotAnswerTheQuestion() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    ModPlanOptionValues optionValues =
      ModPlanOptionValues.EMPTY.with(ModPlanPullUpOptions.PRESELECTED_MEMBERS, createKey(findMethod(source, "foo")));

    List<ModPlanQuestion> askedQuestions = findAskedQuestions(source, optionValues);

    ModPlanQuestion.Custom question = assertInstanceOf(ModPlanQuestion.Custom.class, askedQuestions.getFirst());
    assertEquals(1, askedQuestions.size());
    assertTrue(question.options().containsAll(List.of(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS,
                                                      ModPlanRefactoring.PREVIEW)));
  }

  /** The form starts as the dialog does: the nearest base class, and the members at the caret chosen. */
  @Test
  public void testTheFallbackFormStartsAsTheDialogDoes() {
    addClass("class Base {}");
    addClass("class Middle extends Base {}");
    PsiClass source = addClass("class Source extends Middle { void foo() {} void bar() {} }");
    String barKey = createKey(findMethod(source, "bar"));
    ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY.with(ModPlanPullUpOptions.PRESELECTED_MEMBERS, barKey);

    ModPlanQuestion.Custom question = findQuestion(source, optionValues);
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, ReadAction.computeBlocking(question::fallback));
    ModPlanOptionValues start = ReadAction.computeBlocking(() -> Objects.requireNonNull(form.storage()).load(optionValues));

    assertEquals("Middle", start.get(ModPlanPullUpOptions.TARGET_CLASS));
    assertEquals(Set.of(barKey), start.chosenKeys(ModPlanPullUpOptions.MEMBERS));
    assertEquals(ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS, start.get(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY));
    assertEquals(List.of(ModPlanPullUpOptions.TARGET_CLASS, ModPlanPullUpOptions.MEMBERS, ModPlanPullUpOptions.ABSTRACT_MEMBERS,
                         ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY), form.options());
  }

  /**
   * The form has a checkbox for each member. The checkbox of a method that can become abstract holds the checkbox "Make abstract", and the
   * checkboxes of a static method and of a field hold none.
   */
  @Test
  public void testTheFallbackFormHoldsMakeAbstractUnderTheMember() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} static void bar() {} int x; }");

    ModPlanQuestion.Custom question = findQuestion(source, ModPlanOptionValues.EMPTY);
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, ReadAction.computeBlocking(question::fallback));

    assertEquals("""
                   members_foo foo(): void > abstractMembers_foo Make Abstract
                   members_bar bar(): void
                   members_x x: int""", describeMembers(form));
  }

  /**
   * With one target class, the form lists only the members that it takes. The interface {@code Base} cannot take the field {@code x}, and
   * {@code implements Base} cannot go to {@code Base} itself.
   */
  @Test
  public void testTheFallbackFormOfOneInterfaceTargetHidesTheMembersThatItCannotTake() {
    addClass("interface Base {}");
    PsiClass source = addClass("class Source implements Base { void foo() {} int x; static int Y = 1; }");

    ModPlanQuestion.Custom question = findQuestion(source, ModPlanOptionValues.EMPTY);
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, ReadAction.computeBlocking(question::fallback));

    assertEquals("""
                   members_foo foo(): void > abstractMembers_foo Make Abstract
                   members_Y Y: int""", describeMembers(form));
  }

  /**
   * With several target classes, the form lists each member that one of them takes. The validator explains why the chosen target class
   * cannot take a chosen member, and gives no message for a target class that takes them all.
   */
  @Test
  public void testTheFallbackFormOfSeveralTargetsExplainsWhyTheChosenTargetCannotTakeAMember() {
    addClass("class Base {}");
    addClass("interface Shape {}");
    PsiClass source = addClass("class Source extends Base implements Shape { int x; }");
    String xKey = createKey(ReadAction.computeBlocking(() -> source.findFieldByName("x", false)));

    ModPlanQuestion.Custom question = findQuestion(source, ModPlanOptionValues.EMPTY);
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, ReadAction.computeBlocking(question::fallback));
    ModPlanQuestion.Validator validator = Objects.requireNonNull(form.validator());
    String memberPrefix = ModPlanPullUpOptions.MEMBERS.getId() + "_";
    List<String> memberKeys = ContainerUtil.mapNotNull(form.pane().allControls(), control -> control.bindId().startsWith(memberPrefix)
                                                                                         ? control.bindId().substring(memberPrefix.length())
                                                                                         : null);
    ModPlanOptionValues chosenX = ModPlanOptionValues.EMPTY.withChosenKeys(ModPlanPullUpOptions.MEMBERS, memberKeys, List.of(xKey));
    ModPlanOptionValues chosenAll = ModPlanOptionValues.EMPTY.withChosenKeys(ModPlanPullUpOptions.MEMBERS, memberKeys, memberKeys);

    assertEquals("""
                   members_Shape implements Shape
                   members_x x: int""", describeMembers(form));
    assertEquals(ModPlanPullUpOptions.TARGET_CLASS.getId(), validator.bindId());
    assertEquals("'x: int' is not static. Interface Shape can hold only static fields.",
                 validator.errorMessage().apply(chosenX.with(ModPlanPullUpOptions.TARGET_CLASS, "Shape")));
    assertEquals("'implements Shape' cannot move to Shape. Then Shape would extend itself. " +
                 "'x: int' is not static. Interface Shape can hold only static fields.",
                 validator.errorMessage().apply(chosenAll.with(ModPlanPullUpOptions.TARGET_CLASS, "Shape")));
    assertNull(validator.errorMessage().apply(chosenAll.with(ModPlanPullUpOptions.TARGET_CLASS, "Base")));
  }

  /**
   * @return the checkboxes of the members, one per line: the bindId and the label, and the checkbox "Make abstract" under it after
   * {@code >}. The bindId ends with the member key; the place of the member after the name is left out, such as
   * {@code members_foo} for the key {@code foo /src/Source.java:1:34}
   */
  private static @NotNull String describeMembers(@NotNull ModPlanQuestion.Form form) {
    OptGroup group = assertInstanceOf(OptGroup.class, form.pane().components().get(1));
    assertEquals(1, group.children().size());
    OptCheckboxList members = assertInstanceOf(OptCheckboxList.class, group.children().getFirst());
    return StringUtil.join(members.children(), checkbox ->
      describeCheckbox(checkbox) + StringUtil.join(checkbox.children(), child -> " > " + describeCheckbox((OptCheckbox)child), ""), "\n");
  }

  private static @NotNull String describeCheckbox(@NotNull OptCheckbox checkbox) {
    return checkbox.bindId().split(" ", 2)[0] + " " + checkbox.label().label();
  }

  /** Each control of the form sets its option: the target class, the members, the members to make abstract and the Javadoc choice. */
  @Test
  public void testTheFallbackFormAnswersTheOptions() {
    addClass("class Base {}");
    addClass("class Middle extends Base {}");
    PsiClass source = addClass("class Source extends Middle { void foo() {} void bar() {} }");
    String fooKey = createKey(findMethod(source, "foo"));
    String barKey = createKey(findMethod(source, "bar"));
    ModPlanQuestion.Custom question = findQuestion(source, ModPlanOptionValues.EMPTY);
    ExtensionTestUtil.maskExtensions(CustomComponentExtension.EP_NAME, List.of(), codeInsightFixture.get().getTestRootDisposable());
    AtomicReference<ModPlanOptionValues> answers = new AtomicReference<>();
    ModEditOptions<?> command = assertInstanceOf(ModEditOptions.class, ReadAction.computeBlocking(
      () -> ModPlanQuestion.askCommand("Pull Up", question, ModPlanOptionValues.EMPTY, values -> {
        answers.set(values);
        return ModCommand.nop();
      })));

    answerForm(command, question, Set.of(fooKey, barKey), Set.of(fooKey));

    assertEquals("Base", answers.get().get(ModPlanPullUpOptions.TARGET_CLASS));
    assertEquals(Set.of(fooKey, barKey), answers.get().chosenKeys(ModPlanPullUpOptions.MEMBERS));
    assertEquals(Set.of(fooKey), answers.get().chosenKeys(ModPlanPullUpOptions.ABSTRACT_MEMBERS));
    assertEquals(ModPlanJavaPullUpOptions.DocCommentChoice.COPY, answers.get().get(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY));

    ModPlan.AcceptedPlan plan = assertInstanceOf(ModPlan.AcceptedPlan.class, runInBackground(() -> ModPlanPullUpRefactoring.getInstance().plan(
      createRequest(source, answers.get()))));
    execute(plan);
    String baseText = getText("Base");
    assertTrue(baseText.contains("abstract void foo()"), baseText);
    assertTrue(baseText.contains("void bar()") && !baseText.contains("abstract void bar()"), baseText);
    assertEquals(1, ReadAction.computeBlocking(() -> codeInsightFixture.get().findClass("Source").getMethods().length));
  }

  /** The flow asks the question with the members at the caret as the start selection, and writes the answers. */
  @Test
  public void testTheFlowAsksTheQuestionAndPullsUpTheAnswers() {
    PsiClass base = addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    String fooKey = createKey(foo);
    List<ModPlanOptionValues> askedValues = new ArrayList<>();
    replaceFlowUi(new ModPlanTestFlowUi() {
      @Override
      public @NotNull ModPlanOptionValues ask(@NotNull Project project,
                                              @NotNull String title,
                                              @NotNull ModPlanQuestion question,
                                              @NotNull ModPlanOptionValues initialValues) {
        askedValues.add(initialValues);
        return initialValues.with(ModPlanPullUpOptions.TARGET_CLASS, "Base").with(ModPlanPullUpOptions.MEMBERS, fooKey);
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> assertTrue(ModPlanPullUpFlow.start(codeInsightFixture.get().getProject(), source, List.of(foo), true)));

    assertEquals(1, askedValues.size());
    assertEquals(fooKey, askedValues.getFirst().get(ModPlanPullUpOptions.PRESELECTED_MEMBERS));
    assertEquals(1, ReadAction.computeBlocking(() -> base.findMethodsByName("foo", false).length));
    assertEquals(0, ReadAction.computeBlocking(() -> source.findMethodsByName("foo", false).length));
  }

  /** The preview of the flow shows the moved members under the text of the legacy preview. */
  @Test
  public void testThePreviewShowsTheMovedMembersUnderTheTextOfTheLegacyPreview() {
    addClass("interface Base {}");
    PsiClass source = addClass("class Source implements Base { static void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    String fooKey = createKey(foo);
    List<String> nodeTexts = new ArrayList<>();
    List<PsiElement> previewedElements = new ArrayList<>();
    replaceFlowUi(new ModPlanTestFlowUi() {
      @Override
      public @NotNull ModPlanOptionValues ask(@NotNull Project project,
                                              @NotNull String title,
                                              @NotNull ModPlanQuestion question,
                                              @NotNull ModPlanOptionValues initialValues) {
        return initialValues.with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
          .with(ModPlanPullUpOptions.MEMBERS, fooKey)
          .with(ModPlanRefactoring.PREVIEW, true);
      }

      @Override
      public boolean previewUsages(@NotNull Project project,
                                   @NotNull ModPlanRefactoring refactoring,
                                   UsageTarget @NotNull [] targets,
                                   @NotNull String targetsNodeText,
                                   ModPlan.@NotNull AcceptedPlan plan,
                                   UsageInfo @NotNull [] nonCodeUsages,
                                   @NotNull Function2<? super Boolean, ? super Set<? extends SmartPsiFileRange>, Unit> proceed) {
        nodeTexts.add(targetsNodeText);
        previewedElements.addAll(Arrays.stream(targets).map(target -> ((PsiElement2UsageTargetAdapter)target).getElement()).toList());
        return false;
      }
    });

    EdtTestUtil.runInEdtAndWait(() -> assertTrue(ModPlanPullUpFlow.start(codeInsightFixture.get().getProject(), source, List.of(foo), true)));

    assertEquals(List.of("Pull up members from class Source"), nodeTexts);
    assertEquals(List.of("foo"), ReadAction.computeBlocking(() -> ContainerUtil.map(previewedElements, element -> ((PsiMember)element).getName())));
  }

  @Test
  public void testTheFlowIsOffWhenTheRegistryKeyIsOff() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");

    EdtTestUtil.runInEdtAndWait(() -> assertFalse(ModPlanPullUpFlow.run(codeInsightFixture.get().getProject(), source, List.of(foo))));

    assertEquals(1, ReadAction.computeBlocking(() -> source.findMethodsByName("foo", false).length));
  }

  /** With the key on, the handler of the Java pull up runs the flow where it opened the dialog. */
  @Test
  public void testTheHandlerRunsTheFlowWhenTheRegistryKeyIsOn() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    Registry.get(REGISTRY_KEY).setValue(true, fixture.getTestRootDisposable());
    ModPlanPullUpFlow.failOnLegacyInTests(fixture.getTestRootDisposable());
    PsiClass base = addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    String fooKey = createKey(foo);
    ModPlanPullUpFlow.answerInTests(values -> values
      .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
      .with(ModPlanPullUpOptions.MEMBERS, fooKey), fixture.getTestRootDisposable());

    EdtTestUtil.runInEdtAndWait(() -> new JavaPullUpHandler().invoke(fixture.getProject(), new PsiElement[]{foo}, null));

    assertEquals(1, ReadAction.computeBlocking(() -> base.findMethodsByName("foo", false).length));
  }

  /**
   * The flow and the legacy processor tell the listeners the same: the id, the source class and the members before the write, the target
   * class after it, the moved members, and the undo and the redo. Before: {@code Source} has {@code foo} and {@code bar}; {@code Base} is
   * its base class.
   */
  @Test
  public void testTheEventsOfTheFlowAreTheEventsOfTheLegacyProcessor() {
    List<String> legacyJournal = writeAndRecordEvents("1", true);
    List<String> flowJournal = writeAndRecordEvents("2", false);

    assertEquals(legacyJournal, flowJournal);
    assertEquals(List.of("started refactoring.pull.up Source [foo, bar]", "done refactoring.pull.up Base",
                         "undo refactoring.pull.up", "redo refactoring.pull.up"),
                 flowJournal.stream().filter(line -> !line.startsWith("moved")).toList());
  }

  /**
   * The key of a method holds its line, and the fix builds it when it runs. Before: the fix is made, then a line goes above {@code foo}, as
   * when the user types before the next highlighting. After: {@code foo} is in {@code Int}.
   */
  @Test
  public void testTheFixWorksAfterALineIsAddedAboveTheMethod() {
    PsiClass target = addClass("interface Int {}");
    PsiClass source = addClass("class Impl implements Int {\n  public void foo() {}\n}");
    PsiMethod foo = findMethod(source, "foo");
    ModCommandAction fix = createFix(foo, target);
    ActionContext context = createContext(foo);
    Project project = codeInsightFixture.get().getProject();
    EdtTestUtil.runInEdtAndWait(() -> WriteCommandAction.runWriteCommandAction(project, () -> {
      PsiFile file = source.getContainingFile();
      Document document = Objects.requireNonNull(PsiDocumentManager.getInstance(project).getDocument(file));
      document.insertString(document.getText().indexOf('{') + 1, "\n  int x;");
      PsiDocumentManager.getInstance(project).commitDocument(document);
    }));

    executeCommand(performInBackground(fix, context), context);

    assertTrue(getText("Int").contains("void foo();"), getText("Int"));
  }

  /** One base class: the fix is the action of the engine, with the text of the legacy fix. */
  @Test
  public void testOneBaseClassRegistersTheActionOfTheEngine() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    List<IntentionAction> registrar = new ArrayList<>();

    ReadAction.runBlocking(() -> PullAsAbstractUpFix.registerQuickFix(foo, registrar));

    ModCommandAction action = Objects.requireNonNull(registrar.getFirst().asModCommandAction());
    ActionContext context = createContext(foo);
    assertEquals("Pull method 'foo' to 'Base' and make it abstract",
                 ReadAction.computeBlocking(() -> Objects.requireNonNull(action.getPresentation(context)).name()));
    assertEquals(CommonBundle.message("title.pull.up"), action.getFamilyName());
  }

  /** Several base classes: the action asks which one, with one action for each, and the chosen one writes. */
  @Test
  public void testSeveralBaseClassesAskForTheBaseClass() {
    addClass("class Base {}");
    addClass("interface Int {}");
    PsiClass source = addClass("class Source extends Base implements Int { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    List<IntentionAction> registrar = new ArrayList<>();
    ReadAction.runBlocking(() -> PullAsAbstractUpFix.registerQuickFix(foo, registrar));
    ActionContext context = createContext(foo);

    ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, performInBackground(
      Objects.requireNonNull(registrar.getFirst().asModCommandAction()), context));

    assertEquals(JavaBundle.message("choose.super.class.popup.title"), chooser.title());
    assertEquals(List.of("Base", "Int"), ReadAction.computeBlocking(() -> ContainerUtil.map(
      chooser.actions(), action -> Objects.requireNonNull(action.getPresentation(context)).name())));
    executeCommand(performInBackground(chooser.actions().get(1), context), context);
    assertTrue(getText("Int").contains("void foo();"), getText("Int"));
    assertFalse(getText("Base").contains("foo"), getText("Base"));
  }

  /** No base class: the fix is the legacy one, and it extracts an interface. */
  @Test
  public void testNoBaseClassRegistersTheLegacyFix() {
    PsiClass source = addClass("class Source { void foo() {} }");
    List<IntentionAction> registrar = new ArrayList<>();

    ReadAction.runBlocking(() -> PullAsAbstractUpFix.registerQuickFix(findMethod(source, "foo"), registrar));

    assertInstanceOf(PullAsAbstractUpFix.class, registrar.getFirst());
  }

  /**
   * The fix shows the conflicts, where the legacy fix showed none, and a plan with conflicts is written after the user goes on. Before:
   * {@code Base} is in another package than {@code Source}, and the abstract method {@code foo} of {@code Source} is package-private.
   */
  @Test
  public void testTheFixShowsTheConflictsAndWritesThePlanWhenTheUserGoesOn() {
    PsiClass base = addClass("package b; public class Base {}");
    PsiClass source = addClass("package a; import b.Base; public class Source extends Base { void foo() {} }");
    PsiMethod foo = findMethod(source, "foo");
    ActionContext context = createContext(foo);

    ModCommand command = performInBackground(createFix(foo, base), context);

    ModShowConflicts conflicts = assertInstanceOf(ModShowConflicts.class, command.unpack().getFirst());
    assertFalse(conflicts.isEmpty());
    executeCommand(command, context);
    assertEquals(1, ReadAction.computeBlocking(() -> base.findMethodsByName("foo", false).length));
  }

  /**
   * @param suffix the suffix of the names of the classes, so that two runs have their own classes
   * @param legacy whether the legacy processor writes; else the flow does
   * @return what the listeners hear, with no digits in the names, and what the writes, the undo and the redo leave
   */
  private @NotNull List<String> writeAndRecordEvents(@NotNull String suffix, boolean legacy) {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    Project project = fixture.getProject();
    PsiClass base = addClass("class Base" + suffix + " {}");
    PsiClass source = addClass("class Source" + suffix + " extends Base" + suffix + " { void foo() {} void bar() {} }");
    MemberInfo[] infos = {createCheckedInfo(findMethod(source, "foo")), createCheckedInfo(findMethod(source, "bar"))};
    List<String> journal = new ArrayList<>();
    if (!legacy) {
      ModPlanOptionValues answers = ReadAction.computeBlocking(() -> ModPlanJavaPullUpOptions.createAnswers(
        ModPlanOptionValues.EMPTY, base, Arrays.asList(infos), ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS));
      ModPlanPullUpFlow.answerInTests(_ -> Objects.requireNonNull(answers), fixture.getTestRootDisposable());
    }
    // The undo of a global command asks the user to confirm.
    TestDialogManager.setTestDialog(TestDialog.OK, fixture.getTestRootDisposable());
    MessageBusConnection connection = project.getMessageBus().connect(fixture.getTestRootDisposable());
    connection.subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
      @Override
      public void refactoringStarted(@NotNull String refactoringId, RefactoringEventData beforeData) {
        PsiElement sourceElement = beforeData == null ? null : beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY);
        PsiElement[] members = beforeData == null ? null : beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_ARRAY_KEY);
        journal.add("started " + refactoringId + " " + nameOf(sourceElement) + " " + (members == null ? null : Arrays.stream(members).map(ModPlanPullUpFlowTest::nameOf).toList()));
      }

      @Override
      public void refactoringDone(@NotNull String refactoringId, RefactoringEventData afterData) {
        journal.add("done " + refactoringId + " " + nameOf(afterData == null ? null : afterData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY)));
      }

      @Override
      public void undoRefactoring(@NotNull String refactoringId) {
        journal.add("undo " + refactoringId);
      }

      @Override
      public void redoRefactoring(@NotNull String refactoringId) {
        journal.add("redo " + refactoringId);
      }
    });
    MoveMemberListener listener = (aClass, member) -> journal.add("moved " + aClass.getName() + " -> " + member.getContainingClass().getName() + "." + member.getName());
    JavaRefactoringListenerManager.getInstance(project).addMoveMembersListener(listener);
    try {
      EdtTestUtil.runInEdtAndWait(() -> {
        if (legacy) {
          new PullUpProcessor(source, base, infos, new DocCommentPolicy(DocCommentPolicy.ASIS)).run();
        }
        else {
          assertTrue(ModPlanPullUpFlow.start(project, source, List.of(), false));
        }
        UndoManager undoManager = UndoManager.getInstance(project);
        undoManager.undo(null);
        undoManager.redo(null);
      });
    }
    finally {
      JavaRefactoringListenerManager.getInstance(project).removeMoveMembersListener(listener);
    }
    return ContainerUtil.map(journal, line -> line.replaceAll("\\d", ""));
  }

  private static String nameOf(PsiElement element) {
    return ReadAction.computeBlocking(() -> element instanceof PsiClass aClass ? aClass.getName() : element instanceof PsiMember member ? member.getName() : null);
  }

  private static @NotNull MemberInfo createCheckedInfo(@NotNull PsiMember member) {
    return ReadAction.computeBlocking(() -> {
      MemberInfo info = new MemberInfo(member);
      info.setChecked(true);
      return info;
    });
  }

  /** Sets the controls of the fallback form of {@code question}, then finishes the dialog of {@code command}. */
  private static <T extends OptionContainer> void answerForm(@NotNull ModEditOptions<T> command,
                                                                                                  @NotNull ModPlanQuestion.Custom question,
                                                                                                  @NotNull Set<String> memberKeys,
                                                                                                  @NotNull Set<String> abstractKeys) {
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, ReadAction.computeBlocking(question::fallback));
    T container = ReadAction.computeBlocking(() -> command.containerSupplier().get());
    OptionController controller = container.getOptionController();
    controller.setOption(ModPlanPullUpOptions.TARGET_CLASS.getId(), "Base");
    String memberPrefix = ModPlanPullUpOptions.MEMBERS.getId() + "_";
    String abstractPrefix = ModPlanPullUpOptions.ABSTRACT_MEMBERS.getId() + "_";
    for (OptControl control : form.pane().allControls()) {
      String bindId = control.bindId();
      if (bindId.startsWith(memberPrefix)) {
        controller.setOption(bindId, memberKeys.contains(bindId.substring(memberPrefix.length())));
      }
      else if (bindId.startsWith(abstractPrefix)) {
        controller.setOption(bindId, abstractKeys.contains(bindId.substring(abstractPrefix.length())));
      }
    }
    controller.setOption(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY.getId(), ModPlanJavaPullUpOptions.DocCommentChoice.COPY);
    command.nextCommand().apply(container);
  }

  private static @NotNull List<?> chooseElements(@NotNull ModPlanQuestion.Form form, @NotNull String id, @NotNull Set<String> keys) {
    OptMultiSelector selector = assertInstanceOf(OptMultiSelector.class, form.pane().findControls(id).getFirst());
    return ContainerUtil.filter(selector.elements(), element -> element instanceof ModPlanQuestion.Choice choice && keys.contains(choice.key()));
  }

  private void replaceFlowUi(@NotNull ModPlanFlowUi flowUi) {
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ModPlanFlowUi.class, flowUi, codeInsightFixture.get().getTestRootDisposable());
  }

  private @NotNull List<ModPlanQuestion> findAskedQuestions(@NotNull PsiClass source, @NotNull ModPlanOptionValues optionValues) {
    List<ModPlanQuestion> askedQuestions = new ArrayList<>();
    ModPlanRequest request = createRequest(source, optionValues);
    runInBackground(() -> ModPlanTestUtil.runAnswering(request, ModPlanPullUpRefactoring.getInstance()::chain, (question, currentValues) -> {
      askedQuestions.add(question);
      return currentValues;
    }));
    return askedQuestions;
  }

  private @NotNull ModPlanQuestion.Custom findQuestion(@NotNull PsiClass source, @NotNull ModPlanOptionValues optionValues) {
    return assertInstanceOf(ModPlanQuestion.Custom.class, findAskedQuestions(source, optionValues).getFirst());
  }

  private static @NotNull ModCommandAction createFix(@NotNull PsiMethod method, @NotNull PsiClass target) {
    return Objects.requireNonNull(ReadAction.computeBlocking(() -> new JavaPullUpHandler().createPullUpAction(method, target, "Pull up")));
  }

  private static @NotNull ActionContext createContext(@NotNull PsiMethod method) {
    return ReadAction.computeBlocking(() -> ActionContext.from(null, method.getContainingFile()));
  }

  private static @NotNull ModCommand performInBackground(@NotNull ModCommandAction action, @NotNull ActionContext context) {
    return runInBackground(() -> action.perform(context));
  }

  /** Runs the steps of the command as batch execution does. The dialog of the conflicts is a step of its own, and the test skips it. */
  private static void executeCommand(@NotNull ModCommand command, @NotNull ActionContext context) {
    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(context.project(), () -> {
      for (ModCommand step : command.unpack()) {
        if (step instanceof ModShowConflicts) continue;
        ModCommandExecutor.getInstance().executeInBatch(context, step);
      }
    }, null, null));
  }

  private static final String DUPLICATE_BODY =
    "System.out.println(\"hello\"); System.out.println(\"hello\"); System.out.println(\"hello\"); System.out.println(\"hello\");";

  /**
   * The fallback form lists each match with the file and the line, and it starts with all of them chosen, as the first prompt of the
   * legacy step starts with the replacement.
   */
  @Test
  public void testTheFallbackFormListsTheDuplicatesWithTheirPlaces() {
    PsiClass source = addClassesWithDuplicates();
    ModPlanOptionValues optionValues = createAnsweredValues(source).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);

    ModPlanQuestion.Custom question = findQuestion(source, optionValues);
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, question.fallback());

    assertEquals(List.of(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES), question.options());
    OptMultiSelector selector =
      assertInstanceOf(OptMultiSelector.class, form.pane().findControls(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES.getId()).getFirst());
    List<String> places = ContainerUtil.map(selector.elements(), element -> ((ModPlanQuestion.Choice)element).secondaryText());
    assertEquals(List.of("First.java:1", "Second.java:1"), places);
    ModPlanOptionValues start = ReadAction.computeBlocking(() -> Objects.requireNonNull(form.storage()).load(optionValues));
    assertEquals(Set.of(createDuplicateKey("First", "bar"), createDuplicateKey("Second", "baz")),
                 start.chosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES));
  }

  /** The answer of the fallback form is the option {@code chosenDuplicates}: the plan replaces the matches that it names. */
  @Test
  public void testTheFallbackFormReplacesTheChosenDuplicate() {
    PsiClass source = addClassesWithDuplicates();

    answerDuplicatesFormAndPullUp(source, Set.of(createDuplicateKey("First", "bar")));

    assertTrue(getText("First").contains("foo();") && !getText("First").contains("println"), getText("First"));
    assertEquals(4, StringUtil.getOccurrenceCount(getText("Second"), "println"), getText("Second"));
  }

  /**
   * The pull up with the replacement is one refactoring for the listeners: one start and one end, and then the undo and the redo. The
   * text after the undo is not checked: a light fixture with no open editor has no undo of a text, and one with editors gives no
   * stable result for a command that changes several files.
   */
  @Test
  public void testTheReplacementIsOneRefactoringForTheListenersAndUndoAndRedoDoNotRepeatIt() {
    PsiClass source = addClassesWithDuplicates();
    PsiClass base = ReadAction.computeBlocking(() -> codeInsightFixture.get().findClass("Base"));
    PsiMethod foo = findMethod(source, "foo");
    Project project = codeInsightFixture.get().getProject();
    List<String> duplicateKeys = List.of(createDuplicateKey("First", "bar"), createDuplicateKey("Second", "baz"));
    ModPlanOptionValues answers = ReadAction.computeBlocking(() -> ModPlanJavaPullUpOptions.createAnswers(
      ModPlanOptionValues.EMPTY
        .with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true)
        .withChosenKeys(ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES, duplicateKeys, duplicateKeys),
      base, List.of(createCheckedInfo(foo)), ModPlanJavaPullUpOptions.DocCommentChoice.AS_IS));
    ModPlanPullUpFlow.answerInTests(_ -> Objects.requireNonNull(answers), codeInsightFixture.get().getTestRootDisposable());
    TestDialogManager.setTestDialog(TestDialog.OK, codeInsightFixture.get().getTestRootDisposable());
    List<String> events = new ArrayList<>();
    project.getMessageBus().connect(codeInsightFixture.get().getTestRootDisposable()).subscribe(
      RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
        @Override
        public void refactoringStarted(@NotNull String refactoringId, RefactoringEventData beforeData) {
          events.add("started");
        }

        @Override
        public void refactoringDone(@NotNull String refactoringId, RefactoringEventData afterData) {
          events.add("done");
        }

        @Override
        public void undoRefactoring(@NotNull String refactoringId) {
          events.add("undo");
        }

        @Override
        public void redoRefactoring(@NotNull String refactoringId) {
          events.add("redo");
        }
      });

    EdtTestUtil.runInEdtAndWait(() -> {
      assertTrue(ModPlanPullUpFlow.start(project, source, List.of(), false));
      UndoManager undoManager = UndoManager.getInstance(project);
      undoManager.undo(null);
      undoManager.redo(null);
    });

    assertTrue(getText("First").contains("foo();"), getText("First"));
    assertEquals(List.of("started", "done", "undo", "redo"), events);
  }

  /** Asks the question of the duplicates, sets the control of its fallback form to {@code chosenKeys}, and pulls up with the answers. */
  private void answerDuplicatesFormAndPullUp(@NotNull PsiClass source, @NotNull Set<String> chosenKeys) {
    ModPlanOptionValues optionValues = createAnsweredValues(source).with(ModPlanJavaPullUpOptions.FIND_DUPLICATES, true);
    ModPlanQuestion.Custom question = findQuestion(source, optionValues);
    ExtensionTestUtil.maskExtensions(CustomComponentExtension.EP_NAME, List.of(), codeInsightFixture.get().getTestRootDisposable());
    AtomicReference<ModPlanOptionValues> answers = new AtomicReference<>();
    ModEditOptions<?> command = assertInstanceOf(ModEditOptions.class, ModPlanQuestion.askCommand("Pull Up", question, optionValues, values -> {
      answers.set(values);
      return ModCommand.nop();
    }));
    answerDuplicatesForm(command, question, chosenKeys);

    ModPlan.AcceptedPlan plan = assertInstanceOf(ModPlan.AcceptedPlan.class, runInBackground(() -> ModPlanPullUpRefactoring.getInstance().plan(
      createRequest(source, answers.get()))));
    execute(plan);
  }

  private static <T extends OptionContainer> void answerDuplicatesForm(@NotNull ModEditOptions<T> command,
                                                                       @NotNull ModPlanQuestion.Custom question,
                                                                       @NotNull Set<String> chosenKeys) {
    ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, question.fallback());
    T container = command.containerSupplier().get();
    String id = ModPlanJavaPullUpOptions.CHOSEN_DUPLICATES.getId();
    container.getOptionController().setOption(id, chooseElements(form, id, chosenKeys));
    command.nextCommand().apply(container);
  }

  /** @return the options that answer the main question of the pull up of {@code foo} to {@code Base}, so that only the duplicates are asked */
  private static @NotNull ModPlanOptionValues createAnsweredValues(@NotNull PsiClass source) {
    return ModPlanOptionValues.EMPTY
      .with(ModPlanPullUpOptions.TARGET_CLASS, "Base")
      .with(ModPlanPullUpOptions.MEMBERS, createKey(findMethod(source, "foo")));
  }

  private @NotNull PsiClass addClassesWithDuplicates() {
    addClass("class Base {}");
    PsiClass source = addClass("class Source extends Base { void foo() { " + DUPLICATE_BODY + " } }");
    addClass("class First extends Base { void bar() { " + DUPLICATE_BODY + " } }");
    addClass("class Second extends Base { void baz() { " + DUPLICATE_BODY + " } }");
    return source;
  }

  /** @return the key of the match of {@code foo} in the method {@code methodName} of {@code className}: the place of its first statement */
  private @NotNull String createDuplicateKey(@NotNull String className, @NotNull String methodName) {
    return ReadAction.computeBlocking(() -> {
      PsiMethod method = findMethod(codeInsightFixture.get().findClass(className), methodName);
      return Objects.requireNonNull(ModPlanPullUpOptions.createPlaceKey("foo", method.getBody().getStatements()[0]));
    });
  }

  private @NotNull PsiClass addClass(@Language("JAVA") @NotNull String text) {
    return codeInsightFixture.get().addClass(text);
  }

  private static @NotNull PsiMethod findMethod(@NotNull PsiClass aClass, @NotNull String name) {
    return ReadAction.computeBlocking(() -> aClass.findMethodsByName(name, false)[0]);
  }

  private static @NotNull String createKey(@NotNull PsiMember member) {
    return Objects.requireNonNull(ReadAction.computeBlocking(() -> ModPlanPullUpOptions.createMemberKey(member)));
  }

  private @NotNull ModPlanRequest createRequest(@NotNull PsiClass source, @NotNull ModPlanOptionValues optionValues) {
    return ReadAction.computeBlocking(() -> new ModPlanRequest(codeInsightFixture.get().getProject(), List.of(SymbolPointer.of(source)), optionValues));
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
