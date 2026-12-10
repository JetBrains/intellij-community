// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiJavaFile;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFilesQuestion;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow;
import com.intellij.refactoring.modplan.impl.ModPlanFlow;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link CopyClassTest} on the ModPlan engine, with the same test data: the copy runs through {@link ModPlanFlow}, and a case that the
 * flow gives to the legacy copy fails. The cases that only the ModPlan copy has are below: the existing files, the package of the
 * fallback form and the refusals.
 */
public class CopyClassOnModPlanTest extends CopyClassTest {
  /** The directory of the test data of the cases below, in the one of {@link CopyClassTest}. */
  private static final String TEST_DATA_DIRECTORY = "modplan";

  @Override
  protected void copyClasses(@NotNull Map<PsiFile, PsiClass[]> classes, @Nullable String newName, @NotNull PsiDirectory targetDirectory) {
    List<PsiElement> subjects = new ArrayList<>();
    for (PsiClass[] fileClasses : classes.values()) {
      subjects.addAll(List.of(fileClasses));
    }
    copy(subjects, optionsTo(targetDirectory.getVirtualFile()).with(ModPlanCopyOptions.NEW_NAME, newName == null ? "" : newName));
  }

  @Override
  protected void copyDirectory(@NotNull PsiDirectory sourceDirectory, @NotNull PsiDirectory targetDirectory) {
    copy(List.of(sourceDirectory), optionsTo(targetDirectory.getVirtualFile()));
  }

  @Test
  public void testOverwritesTheChosenExistingFile() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      VirtualFile existing = myFixture.findFileInTempDir("p2/Foo.java");
      ModPlanOptionValues optionValues = optionsTo(existing.getParent())
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, List.of(existing.getPath()), List.of(existing.getPath()));

      copy(List.of(myFixture.findClass("p1.Foo")), optionValues);
    }));
  }

  @Test
  public void testSkipsTheExistingFileThatIsNotChosen() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      VirtualFile existing = myFixture.findFileInTempDir("p2/Foo.java");
      ModPlanOptionValues optionValues = optionsTo(existing.getParent())
        .withChosenKeys(ModPlanCopyOptions.OVERWRITTEN_FILES, List.of(existing.getPath()), List.of());

      copy(List.of(myFixture.findClass("p1.Foo")), optionValues);
    }));
  }

  @Test
  public void testCopiesIntoAPackageWithoutADirectory() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      copy(List.of(myFixture.findClass("p1.Foo")),
           ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, findSourceRoot().getUrl() + "/p3/sub"));
    }));
  }

  /**
   * The fallback form of LSP answers the path of the directory, not the package. A temporary directory of the light test is not local, so
   * its path is its URL.
   */
  @Test
  public void testCopiesIntoTheDirectoryOfThePathOfTheForm() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      ModPlanOptionValues optionValues = ModPlanOptionValues.EMPTY
        .with(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.getTargetPath(myFixture.getProject(), findSourceRoot().getUrl() + "/p9"))
        .with(ModPlanCopyOptions.NEW_NAME, "Bar");

      copy(List.of(myFixture.findClass("p1.Foo")), optionValues);
    }));
  }

  /** The fallback form of the files, which a directory of classes asks, answers the path of the target directory too. */
  @Test
  public void testDirectoryCopiesIntoThePathOfTheForm() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      PsiDirectory directory = myFixture.findClass("p1.Foo").getContainingFile().getContainingDirectory();

      copy(List.of(directory), optionsToPathOf(findSourceRoot().getUrl() + "/p9"));
    }));
  }

  /** The fallback form of the files, which a file of two classes asks, answers the path of the target directory too. */
  @Test
  public void testFileWithTwoClassesCopiesIntoThePathOfTheForm() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      copy(List.of(myFixture.findClass("p1.Foo").getContainingFile()), optionsToPathOf(findSourceRoot().getUrl() + "/p9"));
    }));
  }

  @Test
  public void testCopiesIntoThePathOfAnExistingDirectory() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      copy(List.of(myFixture.findClass("p1.Foo")), optionsToPathOf(findSourceRoot().getUrl() + "/p5"));
    }));
  }

  /** The refused copy creates no file: the source root stays as it was. */
  @Test
  public void testAnInvalidNameOfTheFormIsRefused() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      ModPlan plan = plan(List.of(myFixture.findClass("p1.Foo")), optionsToPathOf(findSourceRoot().getUrl() + "/p4")
        .with(ModPlanCopyOptions.NEW_NAME, "1Bar"));

      assertInstanceOf(ModPlan.RefusedPlan.class, plan);
    }));
  }

  /** The references of the copy to its own class, also in the javadoc and in a nested class, point to the copy. */
  @Test
  public void testReferencesToItselfPointToTheCopy() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("p2");

      copy(List.of(myFixture.findClass("p1.Foo")), optionsTo(target).with(ModPlanCopyOptions.NEW_NAME, "Bar"));
    }));
  }

  /**
   * A target out of a source root has no package, so the copy keeps the package of the original. The target is out of the source root
   * that {@link #doDirectoryTest} compares, so the test checks the text of the copy itself.
   */
  @Test
  public void testCopyOutOfASourceRootKeepsThePackage() throws Exception {
    runInMode(IndexingMode.SMART, () -> {
      PsiClass foo = myFixture.addClass("package p1; public class Foo {}");
      VirtualFile sourceRoot = foo.getContainingFile().getVirtualFile().getParent().getParent();
      VirtualFile outsideDirectory =
        WriteAction.computeAndWait(() -> VfsUtil.createDirectoryIfMissing(sourceRoot.getParent(), "outsideRoot"));

      copy(List.of(foo), optionsTo(outsideDirectory));

      VirtualFile copy = outsideDirectory.findChild("Foo.java");
      assertNotNull(copy);
      assertEquals("package p1; public class Foo {}", FileDocumentManager.getInstance().getDocument(copy).getText());
    });
  }

  /** As the legacy copy, a file with an implicit class is copied as a file: it gets the new name and no package. */
  @Test
  public void testFileWithAnImplicitClassIsCopiedAsAFile() throws Exception {
    runInMode(IndexingMode.SMART, () -> {
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("p2");
      IdeaTestUtil.withLevel(myFixture.getModule(), LanguageLevel.JDK_25, () -> {
        PsiFile file = myFixture.addFileToProject("p1/Main.java", "void main() {}");
        assertInstanceOf(PsiImplicitClass.class, ((PsiJavaFile)file).getClasses()[0]);

        copy(List.of(file), optionsTo(target).with(ModPlanCopyOptions.NEW_NAME, "Second"));

        VirtualFile copy = target.findChild("Second.java");
        assertNotNull(copy);
        assertEquals("void main() {}", FileDocumentManager.getInstance().getDocument(copy).getText());
      });
    });
  }

  /** As the legacy copy, the white space at the caret, out of the classes, copies the whole file with all its classes. */
  @Test
  public void testWhiteSpaceOutOfTheClassesCopiesTheWholeFile() throws Exception {
    runInMode(IndexingMode.SMART, () -> {
      String text = "package p1;\n\npublic class SomeCopyFile {}\n\nclass A {}";
      PsiFile file = myFixture.addFileToProject("p1/SomeCopyFile.java", text);
      PsiElement whiteSpace = file.findElementAt(text.indexOf("\n\n") + 1);
      VirtualFile target = myFixture.getTempDirFixture().findOrCreateDir("p2");

      copy(List.of(whiteSpace), optionsTo(target));

      VirtualFile copy = target.findChild("SomeCopyFile.java");
      assertNotNull(copy);
      assertEquals("package p2;\n\npublic class SomeCopyFile {}\n\nclass A {}", FileDocumentManager.getInstance().getDocument(copy).getText());
    });
  }

  /** A Java file cannot be appended to, so the question of an existing file has only the group of the overwritten files, with its explanation. */
  @Test
  public void testQuestionOfAnExistingFileExplainsTheOverwrite() throws Exception {
    runInMode(IndexingMode.SMART, () -> {
      PsiClass foo = myFixture.addClass("package p1; public class Foo {}");
      PsiDirectory target = myFixture.addClass("package p2; public class Foo {}").getContainingFile().getContainingDirectory();
      List<ModPlanQuestion> questions = new ArrayList<>();

      inBackground(() -> {
        ModPlanRequest request = new ModPlanRequest(myFixture.getProject(), List.of(SymbolPointer.of(foo)),
                                                    optionsTo(target.getVirtualFile()));
        return ModPlanTestUtil.runAnswering(request, chainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder),
                                            (question, values) -> {
                                              questions.add(question);
                                              return values;
                                            });
      });

      ModPlanQuestion.Form form = assertInstanceOf(ModPlanQuestion.Form.class, questions.getLast());
      OptMultiSelector selector = assertInstanceOf(OptMultiSelector.class, form.pane().components().getFirst());
      assertEquals(RefactoringBundle.message("copy.existing.files.overwrite.group"), selector.label().label());
    });
  }

  /** As the legacy copy of classes, the dialog of a directory shows the files of its classes: with two files, it has no new name. */
  @Test
  public void testDirectoryAsksTheFilesOfItsClasses() throws Exception {
    runInMode(IndexingMode.SMART, () -> {
      PsiClass foo = myFixture.addClass("package p1; public class Foo {}");
      myFixture.addClass("package p1; public class Bar {}");
      PsiDirectory directory = foo.getContainingFile().getContainingDirectory();
      List<ModPlanQuestion> questions = new ArrayList<>();

      inBackground(() -> {
        ModPlanRequest request = new ModPlanRequest(myFixture.getProject(), List.of(SymbolPointer.of(directory)), ModPlanOptionValues.EMPTY);
        return ModPlanTestUtil.runAnswering(request, chainBuilder -> ModPlanCopyRefactoring.getInstance().chain(chainBuilder),
                                            (question, values) -> {
                                              questions.add(question);
                                              return values.with(ModPlanCopyOptions.TARGET_PATH, directory.getVirtualFile().getUrl());
                                            });
      });

      ModPlanCopyFilesQuestion question = assertInstanceOf(ModPlanCopyFilesQuestion.class, questions.get(0));
      assertFalse(question.options().contains(ModPlanCopyOptions.NEW_NAME));
    });
  }

  /** As the legacy copy of classes, the new name of a directory with one file names the file and its class, not the directory. */
  @Test
  public void testNewNameOfADirectoryWithOneClassNamesTheClass() throws Exception {
    runInMode(IndexingMode.SMART, () -> doDirectoryTest(TEST_DATA_DIRECTORY, () -> {
      PsiDirectory directory = myFixture.findClass("p1.Foo").getContainingFile().getContainingDirectory();

      copy(List.of(directory), optionsTo(myFixture.findFileInTempDir("p2")).with(ModPlanCopyOptions.NEW_NAME, "Bar"));
    }));
  }

  private @NotNull VirtualFile findSourceRoot() {
    return myFixture.findClass("p1.Foo").getContainingFile().getVirtualFile().getParent().getParent();
  }

  private static @NotNull ModPlanOptionValues optionsTo(@NotNull VirtualFile directory) {
    return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, directory.getUrl());
  }

  /** @return the answer of the fallback form of LSP: the path of the directory of {@code directoryUrl} */
  private @NotNull ModPlanOptionValues optionsToPathOf(@NotNull String directoryUrl) {
    return ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.getTargetPath(myFixture.getProject(), directoryUrl));
  }

  private void copy(@NotNull List<? extends PsiElement> subjects, @NotNull ModPlanOptionValues optionValues) {
    ModPlanRequest request = ReadAction.compute(() -> new ModPlanRequest(myFixture.getProject(),
                                                                         ContainerUtil.map(subjects, SymbolPointer::of),
                                                                         optionValues));
    ModPlanFlow.Result result = ModPlanCopyFlow.createCopyFlow().run(request, false, () -> Unit.INSTANCE);
    assertEquals(ModPlanFlow.Result.DONE, result);
    FileDocumentManager.getInstance().saveAllDocuments();
  }

  private @NotNull ModPlan plan(@NotNull List<? extends PsiElement> subjects, @NotNull ModPlanOptionValues optionValues) throws Exception {
    return inBackground(() -> {
      ModPlanRequest request = new ModPlanRequest(myFixture.getProject(), ContainerUtil.map(subjects, SymbolPointer::of), optionValues);
      assertTrue(ModPlanCopyRefactoring.getInstance().isSupported(request));
      return ModPlanCopyRefactoring.getInstance().plan(request);
    });
  }

  private static <T> T inBackground(@NotNull Callable<T> computation) throws Exception {
    return ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.compute(computation::call)).get();
  }
}
