// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased;

import com.intellij.codeInsight.intention.impl.SealClassAction;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.Disposable;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModDisplayMessage;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.search.searches.DirectClassInheritorsSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.InvokeIntention;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.ImperativeCommand;
import org.jetbrains.jetCheck.IntDistribution;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.intellij.java.propertyBased.UnivocityProjectFixtureKt.univocityProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;

@TestApplication
public class MakeClassSealedPropertyTest {
  private final TestFixture<UnivocityProject> univocity = univocityProjectFixture(LanguageLevel.JDK_17);

  @TestDisposable
  private Disposable testDisposable;

  @BeforeEach
  void setUp() {
    Project project = univocity.get().getProject();
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(project)).disableBackgroundCommit(testDisposable);
    MadTestingUtil.enableAllInspections(project, JavaLanguage.INSTANCE, "GrazieInspection", "GrazieStyle");
  }

  @Test
  public void testMakeClassSealed() {
    RecursionManager.disableMissedCacheAssertions(testDisposable);

    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.customized()
      .withIterationCount(30)
      .checkScenarios(() -> env -> doTestMakeClassSealed(env)), false);
  }

  private void doTestMakeClassSealed(@NotNull ImperativeCommand.Environment env) {
    Project project = univocity.get().getProject();
    Generator<PsiJavaFile> javaFiles = univocity.get().psiJavaFiles();
    PsiJavaFile psiFile = EdtTestUtil.runInEdtAndGet(() -> env.generateValue(javaFiles, "Open %s in editor"));

    ModCommandAction makeSealedAction = new SealClassAction();
    Editor editor = EdtTestUtil.runInEdtAndGet(() ->
      FileEditorManager.getInstance(project).openTextEditor(new OpenFileDescriptor(project, psiFile.getVirtualFile()), true));

    List<PsiClass> psiClasses = EdtTestUtil.runInEdtAndGet(() -> {
      Collection<PsiClass> classes = PsiTreeUtil.findChildrenOfType(psiFile, PsiClass.class);
      return ContainerUtil.filter(classes, psiClass -> canConvertToSealedClass(editor, makeSealedAction, psiClass));
    });
    if (psiClasses.isEmpty()) {
      env.logMessage("Haven't found any suitable classes, skipping");
      return;
    }

    MadTestingUtil.changeAndRevert(project, () -> {
      Set<PsiFile> relatedFiles = EdtTestUtil.runInEdtAndGet(() -> {
        PsiClass psiClass = env.generateValue(Generator.sampledFrom(psiClasses), "Converting class: %s");
        PsiIdentifier classIdentifier = Objects.requireNonNull(psiClass.getNameIdentifier());
        editor.getCaretModel().moveToOffset(classIdentifier.getTextOffset());
        if (!convertToSealedClass(editor, makeSealedAction, classIdentifier)) {
          env.logMessage("Failed to convert to sealed class, skipping");
          return null;
        }

        PsiDocumentManager.getInstance(project).commitAllDocuments();
        Set<PsiFile> files = new HashSet<>();
        files.add(psiFile);
        DirectClassInheritorsSearch.search(psiClass).mapping(element -> element.getContainingFile()).forEach(file -> {
          files.add(file);
          return true;
        });
        files.forEach(file -> assertFalse(MadTestingUtil.containsErrorElements(file.getViewProvider())));
        return files;
      });
      if (relatedFiles == null) return;

      PsiFile fileToChange = EdtTestUtil.runInEdtAndGet(() ->
        env.generateValue(Generator.sampledFrom(relatedFiles.toArray(PsiFile.EMPTY_ARRAY)), "Invoking intention in %s"));
      env.executeCommands(IntDistribution.uniform(1, 5),
                          Generator.constant(new InvokeIntention(fileToChange, new JavaGreenIntentionPolicy())));
      EdtTestUtil.runInEdtAndWait(() -> {
        PsiDocumentManager.getInstance(project).commitAllDocuments();
        relatedFiles.forEach(f -> assertFalse(MadTestingUtil.containsErrorElements(f.getViewProvider()),
                                              "File " + f.getName() + " should not contain error elements."));
      });
    });
  }

  private static boolean convertToSealedClass(@NotNull Editor editor,
                                              @NotNull ModCommandAction makeSealedAction,
                                              @NotNull PsiIdentifier classIdentifier) {
    PsiFile containingFile = classIdentifier.getContainingFile();
    ActionContext context = ActionContext.from(editor, containingFile);
    ModCommand command = makeSealedAction.perform(context);
    if (command instanceof ModDisplayMessage) {
      // Cannot seal (inheritors in other packages, anonymous, local inheritors, etc. - skip)
      return false;
    }
    CommandProcessor.getInstance().executeCommand(
      context.project(), () -> ModCommandExecutor.getInstance().executeInteractively(context, command, editor), null, null);
    return true;
  }

  private static boolean canConvertToSealedClass(@NotNull Editor editor,
                                                 @NotNull ModCommandAction makeSealedAction,
                                                 @NotNull PsiClass psiClass) {
    PsiIdentifier nameIdentifier = psiClass.getNameIdentifier();
    if (nameIdentifier == null) return false;
    editor.getCaretModel().moveToOffset(nameIdentifier.getTextOffset());
    return makeSealedAction.getPresentation(ActionContext.from(editor, psiClass.getContainingFile())) != null;
  }
}
