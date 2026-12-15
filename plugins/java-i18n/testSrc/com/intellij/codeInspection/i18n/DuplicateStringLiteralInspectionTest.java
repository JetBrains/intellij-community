// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.i18n;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.duplicateStringLiteral.DuplicateStringLiteralInspection;
import com.intellij.java.i18n.JavaI18nBundle;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.JavaRefactoringSettings;
import com.intellij.refactoring.introduceField.ModPlanIntroduceConstantRefactoring;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanConflict;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usages.UsageView;
import com.intellij.usages.UsageViewManager;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;

import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.testNameFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class DuplicateStringLiteralInspectionTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture(
    LanguageLevel.JDK_1_7, module -> ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations));

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaSourceRootCodeInsightFixture(
    projectFixture, PluginPathManager.getPluginHomePath("java-i18n") + "/testData/inspections/duplicateStringLiteral/");
  private final TestFixture<String> testName = testNameFixture(false);

  private final DuplicateStringLiteralInspection myInspection = new DuplicateStringLiteralInspection();

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(myInspection);
  }

  @Test
  public void testPropertyKey() {
    myInspection.IGNORE_PROPERTY_KEYS = true;
    try {
      codeInsightFixture.get().testHighlighting("PropertyKey.java");
    } finally {
      myInspection.IGNORE_PROPERTY_KEYS = false;
    }
  }

  @Test
  public void testBatchApplication() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final List<IntentionAction> fixes = myFixture.getAllQuickFixes("ApplyRenameForWholeFile.java");
    fixes
      .stream()
      .filter(i -> JavaI18nBundle.message("inspection.duplicates.replace.family.quickfix").equals(i.getFamilyName()))
      .forEach(action -> {
        myFixture.launchAction(action);
        runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
      });
    myFixture.checkResultByFile("ApplyRenameForWholeFileAfter.java");
  }

  @Test
  public void testInvalidForwardReference() {
    doTestFix();
  }

  @Test
  public void testRemoveRedundantQualifier() {
    doTestFix();
  }

  @Test
  public void testIntroduceConstantAcrossTheProjectPreview() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("A.java", """
      class A {
          void a() {
              System.out.println("hello world");
          }

          void b() {
              System.out.println("hello <caret>world");
          }
      }
      """);
    IntentionAction fix = myFixture.findSingleIntention(JavaI18nBundle.message("introduce.constant.across.the.project"));
    assertEquals("""
                   class A {

                       public static final String HELLO_WORLD = "hello world";

                       void a() {
                           System.out.println(HELLO_WORLD);
                       }

                       void b() {
                           System.out.println(HELLO_WORLD);
                       }
                   }
                   """, myFixture.getIntentionPreviewText(fix));
  }

  /**
   * The literals of three files: the constant goes into the class of the selected literal, a subclass reaches it by the simple name, and
   * another class qualifies it.
   */
  @Test
  public void testIntroduceConstantAcrossTheProjectInSeveralFiles() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("B.java", """
      class B {
          void b() {
              System.out.println("several files text");
          }
      }
      """);
    myFixture.addFileToProject("C.java", """
      class C extends A {
          String c = "several files text";
      }
      """);
    myFixture.configureByText("A.java", """
      class A {
          void a() {
              System.out.println("several <caret>files text");
          }
      }
      """);
    myFixture.launchAction(myFixture.findSingleIntention(JavaI18nBundle.message("introduce.constant.across.the.project")));
    myFixture.checkResult("""
                            class A {

                                public static final String SEVERAL_FILES_TEXT = "several files text";

                                void a() {
                                    System.out.println(SEVERAL_FILES_TEXT);
                                }
                            }
                            """);
    myFixture.checkResult("B.java", """
      class B {
          void b() {
              System.out.println(A.SEVERAL_FILES_TEXT);
          }
      }
      """, true);
    myFixture.checkResult("C.java", """
      class C extends A {
          String c = SEVERAL_FILES_TEXT;
      }
      """, true);
  }

  /** A file that imports the members of the class of the constant, on demand or by name, gets the simple name, as legacy writes it. */
  @Test
  public void testIntroduceConstantInFilesWithStaticImport() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p/OnDemand.java", """
      package p;

      import static p.A.*;

      class OnDemand {
          String onDemand = "static import text";
      }
      """);
    myFixture.addFileToProject("p/ByName.java", """
      package p;

      import static p.A.STATIC_IMPORT_TEXT;

      class ByName {
          String byName = "static import text";
      }
      """);
    PsiFile targetFile = myFixture.addFileToProject("p/A.java", """
      package p;

      class A {
          String a = "static <caret>import text";
      }
      """);
    myFixture.configureFromExistingVirtualFile(targetFile.getVirtualFile());
    myFixture.launchAction(myFixture.findSingleIntention(JavaI18nBundle.message("introduce.constant.across.the.project")));
    myFixture.checkResult("""
                            package p;

                            class A {

                                public static final String STATIC_IMPORT_TEXT = "static import text";
                                String a = STATIC_IMPORT_TEXT;
                            }
                            """);
    myFixture.checkResult("p/OnDemand.java", """
      package p;

      import static p.A.*;

      class OnDemand {
          String onDemand = STATIC_IMPORT_TEXT;
      }
      """, true);
    myFixture.checkResult("p/ByName.java", """
      package p;

      import static p.A.STATIC_IMPORT_TEXT;

      class ByName {
          String byName = STATIC_IMPORT_TEXT;
      }
      """, true);
  }

  /** A literal of another package cannot refer to a package-private class of the constant. */
  @Test
  public void testIntroduceConstantInPackagePrivateClassConflict() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile otherFile = myFixture.addFileToProject("q/B.java", """
      package q;

      class B {
          String b = "package private text";
      }
      """);
    PsiFile selectedFile = myFixture.addFileToProject("p/A.java", """
      package p;

      class A {
          String a = "package private text";
      }
      """);
    assertEquals(List.of(List.of("Class <b><code>p.A</code></b> will be inaccessible from field <b><code>B.b</code></b>")),
                 findConflictMessages(selectedFile, otherFile));
  }

  /** The constant of a literal in an anonymous class goes into that class, which a literal of another file cannot refer to. */
  @Test
  public void testIntroduceConstantInAnonymousClassConflict() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile otherFile = myFixture.addFileToProject("B.java", """
      class B {
          String b = "anonymous class text";
      }
      """);
    PsiFile selectedFile = myFixture.addFileToProject("A.java", """
      class A {
          Runnable r = new Runnable() {
              public void run() {
                  System.out.println("anonymous class text");
              }
          };
      }
      """);
    assertEquals(List.of(List.of("Anonymous class derived from <b><code>Runnable</code></b> will be inaccessible from field " +
                                 "<b><code>B.b</code></b>")),
                 findConflictMessages(selectedFile, otherFile));
  }

  /**
   * The remembered visibility is widened to the narrowest one that every literal can access, as the legacy dialog does:
   * {@code private} does not reach another class of the package, {@code protected} does.
   */
  @Test
  public void testIntroduceConstantVisibilityWidenedForAllLiterals() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("B.java", """
      class B {
          String b = "visibility text";
      }
      """);
    myFixture.configureByText("A.java", """
      class A {
          void a() {
              System.out.println("visibility <caret>text");
          }
      }
      """);
    JavaRefactoringSettings settings = JavaRefactoringSettings.getInstance();
    String oldVisibility = settings.INTRODUCE_CONSTANT_VISIBILITY;
    settings.INTRODUCE_CONSTANT_VISIBILITY = PsiModifier.PRIVATE;
    try {
      myFixture.launchAction(myFixture.findSingleIntention(JavaI18nBundle.message("introduce.constant.across.the.project")));
    }
    finally {
      settings.INTRODUCE_CONSTANT_VISIBILITY = oldVisibility;
    }
    myFixture.checkResult("""
                            class A {

                                protected static final String VISIBILITY_TEXT = "visibility text";

                                void a() {
                                    System.out.println(VISIBILITY_TEXT);
                                }
                            }
                            """);
    myFixture.checkResult("B.java", """
      class B {
          String b = A.VISIBILITY_TEXT;
      }
      """, true);
  }

  /** @return the messages of the conflicts of the constant of the literal of {@code selectedFile} and the literal of {@code otherFile} */
  private static List<List<String>> findConflictMessages(PsiFile selectedFile, PsiFile otherFile) {
    ModPlanRequest request = ReadAction.computeBlocking(() -> new ModPlanRequest(
      selectedFile.getProject(),
      List.of(SymbolPointer.of(PsiTreeUtil.findChildOfType(selectedFile, PsiLiteralExpression.class)),
              SymbolPointer.of(PsiTreeUtil.findChildOfType(otherFile, PsiLiteralExpression.class))),
      ModPlanOptionValues.EMPTY));
    ModPlan plan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(
      () -> ReadAction.computeBlocking(() -> new ModPlanIntroduceConstantRefactoring().plan(request))));
    ModPlan.AcceptedPlan acceptedPlan = assertInstanceOf(ModPlan.AcceptedPlan.class, plan);
    return ContainerUtil.map(acceptedPlan.getConflicts().getConflicts(), ModPlanConflict::getMessages);
  }

  /** The button of the usage view that "Navigate to occurrences" shows introduces the constant as "Introduce constant across the project". */
  @Test
  public void testNavigateToOccurrencesAndIntroduceConstant() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("B.java", """
      class B {
          String b = "navigate occurrences text";
      }
      """);
    myFixture.configureByText("A.java", """
      class A {
          String a = "navigate <caret>occurrences text";
      }
      """);
    myFixture.launchAction(myFixture.findSingleIntention(JavaI18nBundle.message("inspection.duplicates.navigate.to.occurrences")));
    String buttonText = JavaI18nBundle.message("introduce.constant.across.the.project");
    runInEdtAndWait(() -> {
      UsageView usageView = UsageViewManager.getInstance(myFixture.getProject()).getSelectedUsageView();
      assertNotNull(usageView);
      JButton introduceConstantButton = ContainerUtil.find(UIUtil.findComponentsOfType(usageView.getComponent(), JButton.class),
                                                           button -> buttonText.equals(button.getText()));
      assertNotNull(introduceConstantButton);
      introduceConstantButton.doClick();
    });
    myFixture.checkResult("""
                            class A {

                                public static final String NAVIGATE_OCCURRENCES_TEXT = "navigate occurrences text";
                                String a = NAVIGATE_OCCURRENCES_TEXT;
                            }
                            """);
    myFixture.checkResult("B.java", """
      class B {
          String b = A.NAVIGATE_OCCURRENCES_TEXT;
      }
      """, true);
  }

  /** The name of the option, and a literal that the user excluded in the preview stays. */
  @Test
  public void testIntroduceConstantWithNameAndExcludedLiteral() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile otherFile = myFixture.addFileToProject("Other.java", """
      class Other {
          String other = "excluded literal text";
      }
      """);
    myFixture.configureByText("Main.java", """
      class Main {
          String main = "excluded <caret>literal text";
      }
      """);
    ModPlanRequest request = ReadAction.computeBlocking(() -> {
      PsiLiteralExpression selectedLiteral =
        PsiTreeUtil.getParentOfType(myFixture.getFile().findElementAt(myFixture.getCaretOffset()), PsiLiteralExpression.class);
      PsiLiteralExpression otherLiteral = PsiTreeUtil.findChildOfType(otherFile, PsiLiteralExpression.class);
      SmartPsiFileRange otherLiteralRange = SmartPointerManager.getInstance(otherFile.getProject())
        .createSmartPsiFileRangePointer(otherFile, otherLiteral.getTextRange());
      ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
        .with(ModPlanIntroduceConstantRefactoring.CONSTANT_NAME, "GREETING")
        .with(ModPlanRefactoring.EXCLUDED_USAGES, ModPlanRefactoring.excludedUsagesOf(List.of(otherLiteralRange)));
      return new ModPlanRequest(otherFile.getProject(), List.of(SymbolPointer.of(selectedLiteral), SymbolPointer.of(otherLiteral)),
                                optionValues);
    });
    ModPlan plan = PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(
      () -> ReadAction.computeBlocking(() -> new ModPlanIntroduceConstantRefactoring().plan(request))));
    ModPlan.AcceptedPlan acceptedPlan = assertInstanceOf(ModPlan.AcceptedPlan.class, plan);
    runInEdtAndWait(() -> ModPlanExecutor.execute(acceptedPlan.getExecution(), true));
    myFixture.checkResult("""
                            class Main {

                                public static final String GREETING = "excluded literal text";
                                String main = GREETING;
                            }
                            """);
    myFixture.checkResult("Other.java", """
      class Other {
          String other = "excluded literal text";
      }
      """, true);
  }

  private void doTestFix() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName.get() + ".java");
    final IntentionAction fix = myFixture.findSingleIntention("Replace");
    assertNotNull(fix);
    myFixture.launchAction(fix);
    runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
    myFixture.checkResultByFile(testName.get() + "After.java");
  }
}
