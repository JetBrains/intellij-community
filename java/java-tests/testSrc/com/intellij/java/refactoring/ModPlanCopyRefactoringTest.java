// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.codeInspection.options.OptGroup;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptRegularComponent;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.impl.file.UpdateAddedFileProcessor;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.listeners.RefactoringEventData;
import com.intellij.refactoring.listeners.RefactoringEventListener;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflict;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanExecutionResult;
import com.intellij.refactoring.modplan.ModPlanExecutor;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider;
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFilesQuestion;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The copy of files and directories on the ModPlan engine: the generic provider, and test providers that own files by their first letter.
 * Each test runs on the EDT, as the JUnit 3 light test did.
 */
@TestApplication
public class ModPlanCopyRefactoringTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);
  private LightJavaCodeInsightTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
  }

  @Test
  public void testCopiesADirectoryIntoADirectoryThatDoesNotExist() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();
      myFixture.addFileToProject("source/nested/b.txt", "b");
      myFixture.getTempDirFixture().findOrCreateDir("source/empty");
      VirtualFile root = source.getVirtualFile().getParent();

      copy(List.of(source), optionsTo(root.getUrl() + "/target/deep"));

      assertEquals("a", textOf(root.findFileByRelativePath("target/deep/source/a.txt")));
      assertEquals("b", textOf(root.findFileByRelativePath("target/deep/source/nested/b.txt")));
      assertNotNull(root.findFileByRelativePath("target/deep/source/empty"));
      assertEquals("a", textOf(source.getVirtualFile().findChild("a.txt")));
    });
  }

  /** As in the legacy copy, an empty directory is copied too. */
  @Test
  public void testCopiesAnEmptyDirectory() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      VirtualFile source = myFixture.getTempDirFixture().findOrCreateDir("source/empty");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(Objects.requireNonNull(PsiManager.getInstance(myFixture.getProject()).findDirectory(source))), optionsTo(target.getUrl()));

      assertNotNull(target.findChild("empty"));
    });
  }

  /**
   * Two files of one name from different directories go to one target directory: the copy writes one of them and does not fail.
   * The last copy wins, as the legacy copy overwrites the first copy with the default answer of its question.
   */
  @Test
  public void testTwoFilesOfOneNameCopiedIntoOneDirectory() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile first = myFixture.addFileToProject("a/x.txt", "a");
      PsiFile second = myFixture.addFileToProject("b/x.txt", "b");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(first, second), optionsTo(target.getUrl()));

      assertEquals("b", textOf(target.findChild("x.txt")));
    });
  }

  @Test
  public void testCopiesOneFileUnderANewName() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/a.txt", "a");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()).with(ModPlanCopyOptions.NEW_NAME, "b.txt"));

      assertEquals("a", textOf(target.findChild("b.txt")));
    });
  }

  @Test
  public void testOverwritesTheChosenExistingFilesAndSkipsTheOthers() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile first = myFixture.addFileToProject("source/first.txt", "new first");
      PsiFile second = myFixture.addFileToProject("source/second.txt", "new second");
      VirtualFile existingFirst = myFixture.addFileToProject("target/first.txt", "old first").getVirtualFile();
      VirtualFile existingSecond = myFixture.addFileToProject("target/second.txt", "old second").getVirtualFile();
      ModPlanOptionValues optionValues = optionsTo(existingFirst.getParent().getUrl())
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, List.of(existingFirst.getPath(), existingSecond.getPath()),
                        List.of(existingFirst.getPath()));

      copy(List.of(first, second), optionValues);

      assertEquals("new first", textOf(existingFirst));
      assertEquals("old second", textOf(existingSecond));
    });
  }

  @Test
  public void testTheExistingFilesThatTheOwnerCanAppendToAreAskedForTheAppendAndTheOthersOnlyForTheOverwrite() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "appended", false, false, null, null, true)),
                                       myFixture.getTestRootDisposable());
      PsiFile appended = myFixture.addFileToProject("source/a.txt", "new a");
      PsiFile overwritten = myFixture.addFileToProject("source/b.txt", "new b");
      VirtualFile existingAppended = myFixture.addFileToProject("target/a.txt", "old a").getVirtualFile();
      VirtualFile existingOverwritten = myFixture.addFileToProject("target/b.txt", "old b").getVirtualFile();
      List<ModPlanQuestion> questions = new ArrayList<>();

      inBackground(() -> {
        ModPlanRequest request = request(List.of(appended, overwritten), optionsTo(existingAppended.getParent().getUrl()));
        return ModPlanTestUtil.runAnswering(request, ModPlanCopyRefactoring.getInstance()::chain, (question, values) -> {
          questions.add(question);
          return values;
        });
      });

      ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, assertOneElement(questions));
      assertEquals(List.of(ModPlanCopyOptions.APPENDED_FILES, ModPlanCopyOptions.OVERWRITTEN_FILES), form.options());
      Map<String, List<String>> choicesById = new HashMap<>();
      for (OptRegularComponent component : form.pane().components()) {
        for (OptRegularComponent child : ((OptGroup)component).children()) {
          if (child instanceof OptMultiSelector selector) {
            choicesById.put(selector.bindId(), ContainerUtil.map(selector.elements(), OptMultiSelector.OptElement::getText));
          }
        }
      }
      assertEquals(List.of(existingAppended.getPresentableUrl()), choicesById.get(ModPlanCopyOptions.APPENDED_FILES.getId()));
      assertEquals(List.of(existingAppended.getPresentableUrl(), existingOverwritten.getPresentableUrl()),
                   choicesById.get(ModPlanCopyOptions.OVERWRITTEN_FILES.getId()));
    });
  }

  @Test
  public void testTheAppendWinsOverTheOverwriteAndAnExistingFileChosenForNeitherIsSkipped() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "appended", false, false, null, null, true)),
                                       myFixture.getTestRootDisposable());
      PsiFile appended = myFixture.addFileToProject("source/a1.txt", "new a1");
      PsiFile overwritten = myFixture.addFileToProject("source/a2.txt", "new a2");
      PsiFile skipped = myFixture.addFileToProject("source/a3.txt", "new a3");
      VirtualFile existingAppended = myFixture.addFileToProject("target/a1.txt", "old a1").getVirtualFile();
      VirtualFile existingOverwritten = myFixture.addFileToProject("target/a2.txt", "old a2").getVirtualFile();
      VirtualFile existingSkipped = myFixture.addFileToProject("target/a3.txt", "old a3").getVirtualFile();
      List<String> existingPaths = List.of(existingAppended.getPath(), existingOverwritten.getPath(), existingSkipped.getPath());
      ModPlanOptionValues optionValues = optionsTo(existingAppended.getParent().getUrl())
        .withChosenKeys(ModPlanCopyOptions.APPENDED_FILES, existingPaths, List.of(existingAppended.getPath()))
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, existingPaths, List.of(existingAppended.getPath(), existingOverwritten.getPath()));

      copy(List.of(appended, overwritten, skipped), optionValues);

      assertEquals("old a1appended:new a1", textOf(existingAppended));
      assertEquals("appended:new a2", textOf(existingOverwritten));
      assertEquals("old a3", textOf(existingSkipped));
    });
  }

  @Test
  public void testACopyIntoTheCopiedDirectoryIsRefused() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();

      ModPlanRequest request = request(List.of(source), optionsTo(source.getVirtualFile().getUrl() + "/inner"));
      ModPlan plan = inBackground(() -> ModPlanCopyRefactoring.getInstance().plan(request));

      ModPlan.RefusedPlan refusedPlan = assertInstanceOf(ModPlan.RefusedPlan.class, plan);
      assertEquals("Cannot place directory into itself.", refusedPlan.getMessage());
    });
  }

  @Test
  public void testACopyIntoASubdirectoryOfTheCopiedDirectoryIsRefusedAsInTheLegacyCopy() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory source = Objects.requireNonNull(
        myFixture.addFileToProject("source/inner/a.txt", "a").getContainingDirectory().getParentDirectory());

      ModPlanRequest request = request(List.of(source), optionsTo(source.getVirtualFile().getUrl() + "/inner"));
      ModPlan plan = inBackground(() -> ModPlanCopyRefactoring.getInstance().plan(request));

      ModPlan.RefusedPlan refusedPlan = assertInstanceOf(ModPlan.RefusedPlan.class, plan);
      assertEquals("Cannot place directory into its subdirectory.", refusedPlan.getMessage());
    });
  }

  @Test
  public void testACopyOfAFileOntoItselfIsRefused() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/a.txt", "a");

      ModPlan plan = inBackground(
        () -> ModPlanCopyRefactoring.getInstance().plan(request(List.of(file), optionsTo(file.getVirtualFile().getParent().getUrl()))));

      ModPlan.RefusedPlan refusedPlan = assertInstanceOf(ModPlan.RefusedPlan.class, plan);
      String expectedMessage = RefactoringBundle.message("dialog.message.file.already.exists.in.directory", "a.txt",
                                                         file.getVirtualFile().getParent().getPresentableUrl());
      assertEquals(expectedMessage, refusedPlan.getMessage());
    });
  }

  @Test
  public void testTheFirstProviderInTheExtensionOrderOwnsTheFile() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestProvider first = new TestProvider("a", "first");
      TestProvider second = new TestProvider("a", "second");
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(first, second), myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/a.txt", "text");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()));

      assertEquals("first:text", textOf(target.findChild("a.txt")));
      assertTrue(second.analyzedNames.isEmpty());
    });
  }

  @Test
  public void testAFileThatNoProviderOwnsIsCopiedAsItIs() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "owned")), myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/b.txt", "text");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()));

      assertEquals("text", textOf(target.findChild("b.txt")));
    });
  }

  @Test
  public void testAFileThatItsOwnerIsLegacyOnlyForGoesToTheLegacyCopy() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "owned", true, false, null, null, false)),
                                       myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/a.txt", "text");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      assertFalse(isSupported(List.of(file)));
      assertFalse(ModPlanCopyFlow.INSTANCE.start(myFixture.getProject(), new PsiElement[]{file},
                                                 PsiManager.getInstance(myFixture.getProject()).findDirectory(target), false));
      assertNull(target.findChild("a.txt"));
    });
  }

  /** As the legacy copy needs a dumb-aware copy handler, the owner of each file is dumb aware in dumb mode. */
  @Test
  public void testADirectoryWithAFileOfAnOwnerThatIsNotDumbAwareGoesToTheLegacyCopyInDumbMode() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "owned")), myFixture.getTestRootDisposable());
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();
      myFixture.addFileToProject("source/b.txt", "b");

      assertTrue(isSupported(List.of(source)));
      assertFalse(DumbModeTestUtils.computeInDumbModeSynchronously(myFixture.getProject(), () -> isSupported(List.of(source))));
    });
  }

  @Test
  public void testAFileThatNoProviderOwnsIsCopiedInDumbMode() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/a.txt", "a");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> copy(List.of(file), optionsTo(target.getUrl())));

      assertEquals("a", textOf(target.findChild("a.txt")));
    });
  }

  @Test
  public void testAFileThatAnUpdateProcessorOfTheLegacyCopyUpdatesIsNotSupported() {
    EdtTestUtil.runInEdtAndWait(() -> {
      UpdateAddedFileProcessor processor = new UpdateAddedFileProcessor() {
        @Override
        public boolean canProcessElement(@NotNull PsiFile element) {
          return element.getName().equals("updated.txt");
        }

        @Override
        public void update(PsiFile element, @Nullable PsiFile originalElement) {
        }
      };
      ExtensionTestUtil.maskExtensions(ExtensionPointName.create("com.intellij.updateAddedFileProcessor"), List.of(processor),
                                       myFixture.getTestRootDisposable());
      PsiFile updated = myFixture.addFileToProject("source/updated.txt", "text");
      PsiFile plain = myFixture.addFileToProject("source/plain.txt", "text");

      assertFalse(isSupported(List.of(updated)));
      assertFalse(isSupported(List.of(updated.getContainingDirectory())));
      assertTrue(isSupported(List.of(plain)));
    });
  }

  @Test
  public void testTheOwnerOfTheOnlyFileDecidesTheTarget() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      ModPlanCopyProvider.Target preparedTarget = new ModPlanCopyProvider.Target(target.getUrl(), null, "c.txt");
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                       List.of(new TestProvider("a", "owned", false, false, preparedTarget, null, false)),
                                       myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/a.txt", "text");

      copy(List.of(file), ModPlanOptionValues.EMPTY);

      assertEquals("owned:text", textOf(target.findChild("c.txt")));
    });
  }

  @Test
  public void testTheOwnerOfAFileOfADirectoryDecidesTheTargetAndNamesItsOnlyFile() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      ModPlanCopyProvider.Target preparedTarget = new ModPlanCopyProvider.Target(target.getUrl(), null, "c.txt");
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                       List.of(new TestProvider("a", "owned", false, false, preparedTarget, null, false)),
                                       myFixture.getTestRootDisposable());
      PsiDirectory source = Objects.requireNonNull(
        myFixture.addFileToProject("source/nested/a.txt", "text").getContainingDirectory().getParentDirectory());

      copy(List.of(source), ModPlanOptionValues.EMPTY);

      assertEquals("owned:text", textOf(target.findFileByRelativePath("source/nested/c.txt")));
    });
  }

  @Test
  public void testTheNewFileNameIsNotAppliedToADirectoryWithSeveralFiles() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      ModPlanCopyProvider.Target preparedTarget = new ModPlanCopyProvider.Target(target.getUrl(), null, "c.txt");
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                       List.of(new TestProvider("a", "owned", false, false, preparedTarget, null, false)),
                                       myFixture.getTestRootDisposable());
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();
      myFixture.addFileToProject("source/b.txt", "b");

      copy(List.of(source), ModPlanOptionValues.EMPTY);

      assertEquals("owned:a", textOf(target.findFileByRelativePath("source/a.txt")));
      assertEquals("b", textOf(target.findFileByRelativePath("source/b.txt")));
      assertNull(target.findFileByRelativePath("source/c.txt"));
    });
  }

  @Test
  public void testTheNewNameOfTheQuestionOfTheFilesNamesTheOnlyDirectory() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(source), optionsTo(target.getUrl()).with(ModPlanCopyOptions.NEW_NAME, "renamed"));

      assertEquals("a", textOf(target.findFileByRelativePath("renamed/a.txt")));
    });
  }

  @Test
  public void testANullTargetOfTheOwnerRefusesTheCopy() {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(new TestProvider("a", "owned", false, true, null, null, false)),
                                       myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/a.txt", "text");

      ModPlan plan = inBackground(() -> ModPlanCopyRefactoring.getInstance().plan(request(List.of(file), ModPlanOptionValues.EMPTY)));

      assertInstanceOf(ModPlan.RefusedPlan.class, plan);
    });
  }

  @Test
  public void testTheQuestionOfTheFilesAsksTheTargetOfSeveralFiles() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile first = myFixture.addFileToProject("source/first.txt", "first");
      PsiFile second = myFixture.addFileToProject("source/second.txt", "second");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      List<ModPlanQuestion> questions = new ArrayList<>();
      Ref<ModPlanOptionValues> answers = Ref.create(ModPlanOptionValues.EMPTY);

      ModPlan plan = inBackground(() -> {
        ModPlanRequest request = request(List.of(first, second), ModPlanOptionValues.EMPTY);
        ModPlanFinalStep<ModPlan> step = ModPlanTestUtil.runAnswering(request, ModPlanCopyRefactoring.getInstance()::chain, (question, values) -> {
          questions.add(question);
          answers.set(values.with(ModPlanCopyOptions.TARGET_PATH, target.getUrl()));
          return answers.get();
        });
        return step.run(ModPlanChain.withOptionValues(request, answers.get()));
      });

      assertInstanceOf(ModPlanCopyFilesQuestion.class, assertOneElement(questions));
      assertEquals(ModPlanExecutionResult.Applied.INSTANCE, ModPlanExecutor.execute(((ModPlan.AcceptedPlan)plan).getExecution(), true));
      assertEquals("first", textOf(target.findChild("first.txt")));
      assertEquals("second", textOf(target.findChild("second.txt")));
    });
  }

  @Test
  public void testTheQuestionOfTheFilesStartsInTheCommonParentDirectoryOfTheSubjects() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile nested = myFixture.addFileToProject("source/nested/first.txt", "first");
      PsiFile second = myFixture.addFileToProject("source/second.txt", "second");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      List<ModPlanQuestion> questions = new ArrayList<>();

      inBackground(() -> {
        ModPlanRequest request = request(List.of(nested, second), ModPlanOptionValues.EMPTY);
        return ModPlanTestUtil.runAnswering(request, ModPlanCopyRefactoring.getInstance()::chain, (question, values) -> {
          questions.add(question);
          return values.with(ModPlanCopyOptions.TARGET_PATH, target.getUrl());
        });
      });

      ModPlanCopyFilesQuestion question = (ModPlanCopyFilesQuestion)assertOneElement(questions);
      ModPlanOptionValues initialValues = Objects.requireNonNull(question.fallback().storage()).load(ModPlanOptionValues.EMPTY);
      // The source root of the light project is in its base path, so the path of the form is relative to it.
      assertEquals("src/source", initialValues.get(ModPlanCopyOptions.TARGET_PATH));
    });
  }

  /** As the dialog of the files, the fallback form of one file starts with its name; the form of two files has no new name. */
  @Test
  public void testTheNewNameOfTheFallbackFormOfTheFilesStartsWithTheNameOfTheOnlyFile() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile first = myFixture.addFileToProject("source/first.txt", "first");
      PsiFile second = myFixture.addFileToProject("source/second.txt", "second");
      String directoryUrl = first.getVirtualFile().getParent().getUrl();

      Pair<ModPlanOptionValues, ModPlanOptionValues> values = inBackground(() -> {
        ModPlanCopyFilesQuestion oneFile = new ModPlanCopyFilesQuestion(List.of(SymbolPointer.of(first)), directoryUrl);
        ModPlanCopyFilesQuestion twoFiles = new ModPlanCopyFilesQuestion(List.of(SymbolPointer.of(first), SymbolPointer.of(second)), directoryUrl);
        return Pair.create(Objects.requireNonNull(oneFile.fallback().storage()).load(ModPlanOptionValues.EMPTY),
                           Objects.requireNonNull(twoFiles.fallback().storage()).load(ModPlanOptionValues.EMPTY));
      });

      assertEquals("first.txt", values.first.get(ModPlanCopyOptions.NEW_NAME));
      assertFalse(values.second.has(ModPlanCopyOptions.NEW_NAME));
    });
  }

  @Test
  public void testThePathOfTheFallbackFormOfTheFilesAnswersTheTarget() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/first.txt", "first");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      List<ModPlanQuestion> questions = new ArrayList<>();
      Ref<ModPlanOptionValues> answers = Ref.create(ModPlanOptionValues.EMPTY);

      ModPlan plan = inBackground(() -> {
        ModPlanRequest request = request(List.of(file), ModPlanOptionValues.EMPTY);
        ModPlanFinalStep<ModPlan> step = ModPlanTestUtil.runAnswering(request, ModPlanCopyRefactoring.getInstance()::chain, (question, values) -> {
          questions.add(question);
          answers.set(values.with(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.getTargetPath(myFixture.getProject(), target.getUrl())));
          return answers.get();
        });
        return step.run(ModPlanChain.withOptionValues(request, answers.get()));
      });

      assertInstanceOf(ModPlanCopyFilesQuestion.class, assertOneElement(questions));
      assertEquals(ModPlanExecutionResult.Applied.INSTANCE, ModPlanExecutor.execute(((ModPlan.AcceptedPlan)plan).getExecution(), true));
      assertEquals("first", textOf(target.findChild("first.txt")));
    });
  }

  @Test
  public void testTheTargetPathIsRelativeToTheBasePathOfTheProject() {
    String basePath = Objects.requireNonNull(myFixture.getProject().getBasePath());
    String directoryUrl = VfsUtilCore.pathToUrl(basePath + "/src/p");

    assertEquals("src/p", ModPlanCopyOptions.getTargetPath(myFixture.getProject(), directoryUrl));
    assertEquals(directoryUrl, ModPlanCopyOptions.findTargetDirectoryUrl(myFixture.getProject(), "src/p"));
    assertEquals("", ModPlanCopyOptions.getTargetPath(myFixture.getProject(), VfsUtilCore.pathToUrl(basePath)));
    assertEquals(VfsUtilCore.pathToUrl(basePath), ModPlanCopyOptions.findTargetDirectoryUrl(myFixture.getProject(), ""));
  }

  @Test
  public void testTheTargetPathOutOfTheProjectIsAbsoluteAndTheOneOfANonLocalDirectoryIsItsUrl() {
    String outsidePath = PathUtil.getParentPath(Objects.requireNonNull(myFixture.getProject().getBasePath())) + "/other";
    String outsideUrl = VfsUtilCore.pathToUrl(outsidePath);
    String temporaryUrl = "temp:///src/p";

    assertEquals(outsidePath, ModPlanCopyOptions.getTargetPath(myFixture.getProject(), outsideUrl));
    assertEquals(outsideUrl, ModPlanCopyOptions.findTargetDirectoryUrl(myFixture.getProject(), outsidePath));
    assertEquals(temporaryUrl, ModPlanCopyOptions.getTargetPath(myFixture.getProject(), temporaryUrl));
    assertEquals(temporaryUrl, ModPlanCopyOptions.findTargetDirectoryUrl(myFixture.getProject(), temporaryUrl));
  }

  @Test
  public void testTheAnalysisOfEachCopyGetsTheQualifiedNamesOfAllCopies() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestProvider firstProvider = new TestProvider("a", "first");
      TestProvider secondProvider = new TestProvider("b", "second");
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME, List.of(firstProvider, secondProvider), myFixture.getTestRootDisposable());
      PsiFile first = myFixture.addFileToProject("source/a.txt", "a");
      PsiFile second = myFixture.addFileToProject("source/b.txt", "b");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(first, second), optionsTo(target.getUrl()));

      Map<String, String> expectedNames = Map.of("x.a.txt", "y.a.txt", "x.b.txt", "y.b.txt");
      assertEquals(expectedNames, assertOneElement(firstProvider.analyzedNames));
      assertEquals(expectedNames, assertOneElement(secondProvider.analyzedNames));
    });
  }

  @Test
  public void testThePlanHoldsTheConflictsOfAllCopies() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      ExtensionTestUtil.maskExtensions(ModPlanCopyProvider.EP_NAME,
                                       List.of(new TestProvider("a", "first", false, false, null, "conflict of a", false),
                                               new TestProvider("b", "second", false, false, null, "conflict of b", false)),
                                       myFixture.getTestRootDisposable());
      PsiFile first = myFixture.addFileToProject("source/a.txt", "a");
      PsiFile second = myFixture.addFileToProject("source/b.txt", "b");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      ModPlan plan = inBackground(() -> ModPlanCopyRefactoring.getInstance().plan(request(List.of(first, second), optionsTo(target.getUrl()))));

      List<List<String>> conflictMessages = ContainerUtil.map(((ModPlan.AcceptedPlan)plan).getConflicts().getConflicts(),
                                                              ModPlanConflict::getMessages);
      assertEquals(List.of(List.of("conflict of a"), List.of("conflict of b")), conflictMessages);
    });
  }

  @Test
  public void testTheCopyIsOpenedInTheEditorOnlyIfTheOptionIsOn() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      TestDialogManager.setTestDialog(TestDialog.OK, myFixture.getTestRootDisposable());
      PsiFile file = myFixture.addFileToProject("source/a.txt", "a");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()));
      assertEquals(List.of(), List.of(FileEditorManager.getInstance(myFixture.getProject()).getOpenFiles()));

      copy(List.of(file), optionsTo(target.getUrl() + "/second").with(ModPlanCopyOptions.OPEN_IN_EDITOR, true));
      VirtualFile opened = assertOneElement(List.of(FileEditorManager.getInstance(myFixture.getProject()).getOpenFiles()));
      assertEquals("a.txt", opened.getName());
      assertEquals("second", opened.getParent().getName());
    });
  }

  /** As the legacy copy, the copy of a binary file, also in a directory, writes its bytes. */
  @Test
  public void testADirectoryWithABinaryFileIsCopiedWithTheBytes() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory source = myFixture.addFileToProject("source/a.txt", "a").getContainingDirectory();
      byte[] bytes = {-119, 80, 78, 71};
      addFile("source/image.png", bytes);
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(source), optionsTo(target.getUrl()));

      assertEquals("a", textOf(target.findFileByRelativePath("source/a.txt")));
      assertArrayEquals(bytes, target.findFileByRelativePath("source/image.png").contentsToByteArray());
    });
  }

  /** No edit replaces the bytes of a file, so the copy deletes the overwritten file and creates it again, as the legacy copy does. */
  @Test
  public void testTheCopyOfABinaryFileOverwritesTheChosenExistingFile() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile image = addFile("source/image.png", new byte[]{1, 2, 3});
      VirtualFile existing = addFile("target/image.png", new byte[]{4}).getVirtualFile();
      VirtualFile target = existing.getParent();
      ModPlanOptionValues optionValues = optionsTo(target.getUrl())
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, List.of(existing.getPath()), List.of(existing.getPath()));

      copy(List.of(image), optionValues);

      assertArrayEquals(new byte[]{1, 2, 3}, target.findChild("image.png").contentsToByteArray());
    });
  }

  /** The navigation finds the copy by its name, as the copy of the bytes creates the overwritten file again. */
  @Test
  public void testTheOverwrittenFileIsOpenedInTheEditor() {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/a.txt", "new");
      VirtualFile existing = myFixture.addFileToProject("target/a.txt", "old").getVirtualFile();
      ModPlanOptionValues optionValues = optionsTo(existing.getParent().getUrl())
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, List.of(existing.getPath()), List.of(existing.getPath()))
        .with(ModPlanCopyOptions.OPEN_IN_EDITOR, true);

      copy(List.of(file), optionValues);

      assertEquals(existing, assertOneElement(List.of(FileEditorManager.getInstance(myFixture.getProject()).getOpenFiles())));
    });
  }

  /** LSP creates only text files, so it asks whether the copy writes bytes. */
  @Test
  public void testACopyOfADirectoryWithABinaryFileHasBinaryCopiesACopyOfTextFilesHasNot() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiDirectory textDirectory = myFixture.addFileToProject("text/a.txt", "a").getContainingDirectory();
      PsiDirectory binaryDirectory = myFixture.addFileToProject("binary/a.txt", "a").getContainingDirectory();
      addFile("binary/image.png", new byte[]{1});

      assertFalse(hasBinaryCopies(List.of(textDirectory)));
      assertTrue(hasBinaryCopies(List.of(binaryDirectory)));
    });
  }

  /** Unlike the legacy copy, which publishes no refactoring event, the write of the copy publishes its start and its end, with no data. */
  @Test
  public void testTheWritePublishesTheRefactoringEventsWithNoData() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = myFixture.addFileToProject("source/a.txt", "a");
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");
      List<String> events = new ArrayList<>();
      myFixture.getProject().getMessageBus().connect(myFixture.getTestRootDisposable())
        .subscribe(RefactoringEventListener.REFACTORING_EVENT_TOPIC, new RefactoringEventListener() {
          @Override
          public void refactoringStarted(@NotNull String refactoringId, @Nullable RefactoringEventData beforeData) {
            events.add("started " + refactoringId + " " + beforeData);
          }

          @Override
          public void refactoringDone(@NotNull String refactoringId, @Nullable RefactoringEventData afterData) {
            events.add("done " + refactoringId + " " + afterData);
          }
        });

      ModPlan plan = inBackground(() -> ModPlanCopyRefactoring.getInstance().plan(request(List.of(file), optionsTo(target.getUrl()))));
      ModPlan.AcceptedPlan acceptedPlan = (ModPlan.AcceptedPlan)plan;
      assertEquals(ModPlanExecutionResult.Applied.INSTANCE,
                   ModPlanExecutor.execute(acceptedPlan.getExecution(), true, acceptedPlan.getWriteEvents()));

      assertEquals(List.of("started refactoring.copyClass null", "done refactoring.copyClass null"), events);
    });
  }

  /** The copy of the text would lose the BOM, so the copy writes the bytes, as the legacy copy does. */
  @Test
  public void testAFileWithABomIsCopiedWithTheBom() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      byte[] bytes = ArrayUtil.mergeArrays(CharsetToolkit.UTF8_BOM, "a".getBytes(StandardCharsets.UTF_8));
      PsiFile file = addFile("source/a.txt", bytes);
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()));

      assertArrayEquals(bytes, target.findChild("a.txt").contentsToByteArray());
    });
  }

  /** The legacy copy saves the document first, so a document with unsaved changes is copied as its save writes it, with the BOM. */
  @Test
  public void testAnUnsavedDocumentOfAFileWithABomIsCopiedWithTheBomAndItsNewText() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiFile file = addFile("source/a.txt", ArrayUtil.mergeArrays(CharsetToolkit.UTF8_BOM, "a".getBytes(StandardCharsets.UTF_8)));
      Document document = Objects.requireNonNull(FileDocumentManager.getInstance().getDocument(file.getVirtualFile()));
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("b"));
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

      copy(List.of(file), optionsTo(target.getUrl()));

      assertArrayEquals(ArrayUtil.mergeArrays(CharsetToolkit.UTF8_BOM, "b".getBytes(StandardCharsets.UTF_8)),
                        target.findChild("a.txt").contentsToByteArray());
    });
  }

  /** The copy of the text would get the encoding of a new file, so the copy writes the bytes, as the legacy copy does. */
  @Test
  public void testAFileOfADirectoryInAnotherEncodingThanANewFileIsCopiedWithItsBytes() throws IOException {
    EdtTestUtil.runInEdtAndWait(() -> {
      byte[] bytes = "é".getBytes(StandardCharsets.ISO_8859_1);
      PsiFile file = addFile("source/a.txt", bytes);
      EncodingProjectManager encodingManager = EncodingProjectManager.getInstance(myFixture.getProject());
      encodingManager.setEncoding(file.getVirtualFile(), StandardCharsets.ISO_8859_1);
      try {
        VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("target");

        copy(List.of(file.getContainingDirectory()), optionsTo(target.getUrl()));

        assertArrayEquals(bytes, target.findFileByRelativePath("source/a.txt").contentsToByteArray());
      }
      finally {
        encodingManager.setEncoding(file.getVirtualFile(), null);
      }
    });
  }

  private @NotNull PsiFile addFile(@NotNull String path, byte @NotNull [] bytes) throws IOException {
    VirtualFile virtualFile = myFixture.getTempDirFixture().createFile(path);
    WriteAction.runAndWait(() -> virtualFile.setBinaryContent(bytes));
    return Objects.requireNonNull(PsiManager.getInstance(myFixture.getProject()).findFile(virtualFile));
  }

  private boolean isSupported(@NotNull List<? extends PsiElement> elements) {
    return inBackground(() -> ModPlanCopyRefactoring.getInstance().isSupported(request(elements, ModPlanOptionValues.EMPTY)));
  }

  private boolean hasBinaryCopies(@NotNull List<? extends PsiElement> elements) {
    return inBackground(() -> ModPlanCopyRefactoring.getInstance().hasBinaryCopies(request(elements, ModPlanOptionValues.EMPTY)));
  }

  private static @NotNull ModPlanOptionValues optionsTo(@NotNull String directoryUrl) {
    return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, directoryUrl);
  }

  private @NotNull ModPlanRequest request(@NotNull List<? extends PsiElement> elements, @NotNull ModPlanOptionValues optionValues) {
    return inBackground(
      () -> new ModPlanRequest(myFixture.getProject(), ContainerUtil.map(elements, element -> SymbolPointer.of(element)), optionValues));
  }

  private void copy(@NotNull List<? extends PsiElement> elements, @NotNull ModPlanOptionValues optionValues) {
    ModPlanRequest request = request(elements, optionValues);
    ModPlan plan = inBackground(() -> {
      assertTrue(ModPlanCopyRefactoring.getInstance().isSupported(request));
      return ModPlanCopyRefactoring.getInstance().plan(request);
    });
    assertEquals(ModPlanExecutionResult.Applied.INSTANCE, ModPlanExecutor.execute(((ModPlan.AcceptedPlan)plan).getExecution(), true));
  }

  private static @NotNull String textOf(@NotNull VirtualFile file) {
    return Objects.requireNonNull(FileDocumentManager.getInstance().getDocument(file)).getText();
  }

  private static <T> T assertOneElement(@NotNull Collection<? extends T> elements) {
    assertEquals(1, elements.size(), elements::toString);
    return elements.iterator().next();
  }

  /** Runs {@code action} in a read action on a pooled thread, as {@link ModPlanRefactoring#plan} runs. */
  private static <T> T inBackground(@NotNull ThrowableComputable<T, RuntimeException> action) {
    return PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.computeBlocking(action)));
  }

  /**
   * Owns the files whose names start with {@code ownedPrefix}, and writes {@code label} before the text of the copy; if {@code appends},
   * an appended copy writes it after the text of the existing file.
   */
  private static final class TestProvider implements ModPlanCopyProvider {
    private final String ownedPrefix;
    private final String label;
    private final boolean legacyOnly;
    private final boolean prepares;
    private final @Nullable Target preparedTarget;
    private final @Nullable String conflict;
    private final boolean appends;
    /** The qualified names that each analysis got. */
    final List<Map<String, String>> analyzedNames = new ArrayList<>();

    TestProvider(@NotNull String ownedPrefix, @NotNull String label) {
      this(ownedPrefix, label, false, false, null, null, false);
    }

    TestProvider(@NotNull String ownedPrefix,
                 @NotNull String label,
                 boolean legacyOnly,
                 boolean prepares,
                 @Nullable Target preparedTarget,
                 @Nullable String conflict,
                 boolean appends) {
      this.ownedPrefix = ownedPrefix;
      this.label = label;
      this.legacyOnly = legacyOnly;
      this.prepares = prepares;
      this.preparedTarget = preparedTarget;
      this.conflict = conflict;
      this.appends = appends;
    }

    @Override
    public boolean isOwner(@NotNull PsiFile file) {
      return file.getName().startsWith(ownedPrefix);
    }

    @Override
    public boolean isLegacyOnly(@NotNull PsiFile file) {
      return legacyOnly;
    }

    @Override
    public boolean canAppendTo(@NotNull Copy copy) {
      return appends;
    }

    @Override
    public @NotNull ModPlanChain<@Nullable Target> prepareRequest(@NotNull ModPlanChainBuilder chainBuilder) {
      if (prepares || preparedTarget != null) {
        return chainBuilder.passValue(preparedTarget);
      }
      return ModPlanCopyProvider.super.prepareRequest(chainBuilder);
    }

    @Override
    public @NotNull Map<String, String> getCopiedQualifiedNames(@NotNull Copy copy) {
      return Map.of("x." + Objects.requireNonNull(copy.original().getElement()).getName(), "y." + copy.target().getName());
    }

    @Override
    public @NotNull ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> analyze(@NotNull ModPlanChainBuilder chainBuilder,
                                                                                 @NotNull Copy copy,
                                                                                 @NotNull Map<String, String> newQualifiedNames) {
      return chainBuilder.finish(ignored -> {
        analyzedNames.add(newQualifiedNames);
        PsiFile original = Objects.requireNonNull(copy.original().getElement());
        ModPlanConflicts conflicts = conflict == null ? ModPlanConflicts.EMPTY : ModPlanConflicts.builder().broken(original, conflict).build();
        String existingText = copy.isAppendedToTarget() ? Objects.requireNonNull(original.getManager().findFile(copy.target())).getText() : "";
        ModPlanEdit edit = Objects.requireNonNull(copy.writeText(existingText + label + ":" + original.getText()));
        return new ModPlanAnalysisResult.Found(List.of(edit), conflicts);
      });
    }
  }
}
