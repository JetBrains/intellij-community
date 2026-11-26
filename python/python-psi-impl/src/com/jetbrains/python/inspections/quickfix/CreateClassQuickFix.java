// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections.quickfix;

import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.modcommand.ModTemplateBuilder;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PyPsiBundle;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;


@ApiStatus.Internal
public class CreateClassQuickFix extends ModCommandQuickFix {
  private final @NotNull String myClassName;
  private final @NotNull SmartPsiElementPointer<PsiFile> myTargetFile;

  public CreateClassQuickFix(@NotNull String className, @NotNull PsiFile targetFile) {
    myClassName = className;
    myTargetFile = SmartPointerManager.getInstance(targetFile.getProject()).createSmartPsiElementPointer(targetFile);
  }

  @Override
  public @NotNull String getName() {
    PsiFile targetFile = myTargetFile.getElement();
    if (targetFile != null) {
      return PyPsiBundle.message("QFIX.create.class.in.module", myClassName, targetFile.getName());
    }
    return PyPsiBundle.message("QFIX.create.class.0", myClassName);
  }

  @Override
  public @NotNull String getFamilyName() {
    return PyPsiBundle.message("QFIX.create.class");
  }

  @Override
  public @NotNull ModCommand perform(@NotNull Project project, @NotNull ProblemDescriptor descriptor) {
    PsiElement unresolvedReference = descriptor.getPsiElement();
    PsiFile targetFile = myTargetFile.getElement();
    if (unresolvedReference == null || targetFile == null) {
      return ModCommand.nop();
    }

    final boolean isPy3K = LanguageLevel.forElement(targetFile).isPy3K();
    final PsiElement insertionAnchor = findInsertionAnchor(unresolvedReference, targetFile);
    return ModCommand.psiUpdate(targetFile, (file, updater) -> {
      String superClass = isPy3K ? "" : "(object)";
      PyClass pyClass = PyElementGenerator.getInstance(project).createFromText(LanguageLevel.getDefault(), PyClass.class,
                                                                               "class " + myClassName + superClass + ":\n" +
                                                                               "    pass");
      if (insertionAnchor != null) {
        PsiElement anchor = updater.getWritable(insertionAnchor);
        pyClass = (PyClass)anchor.getParent().addBefore(pyClass, anchor);
      }
      else {
        pyClass = (PyClass)file.add(pyClass);
      }
      final ModTemplateBuilder builder = updater.templateBuilder();
      if (!isPy3K) {
        builder.field(pyClass.getSuperClassExpressions()[0], "object");
      }
      builder.field(pyClass.getStatementList(), PyNames.PASS);
    });
  }

  /**
   * Returns the top-level statement of {@code targetFile} that holds the reference, or the host of its injected fragment.
   * The new class goes before it. Returns {@code null} when the reference is in another file: the class goes to the end.
   */
  private static @Nullable PsiElement findInsertionAnchor(@NotNull PsiElement unresolvedReference, @NotNull PsiFile targetFile) {
    if (unresolvedReference.getContainingFile() == targetFile) {
      PsiElement insertionAnchor = PyPsiUtils.getParentRightBefore(unresolvedReference, targetFile);
      assert insertionAnchor != null;
      return insertionAnchor;
    }
    PsiLanguageInjectionHost injectionHost = InjectedLanguageManager.getInstance(unresolvedReference.getProject())
      .getInjectionHost(unresolvedReference);
    if (injectionHost != null && injectionHost.getContainingFile() == targetFile) {
      PsiElement insertionAnchor = PyPsiUtils.getParentRightBefore(injectionHost, targetFile);
      assert insertionAnchor != null;
      return insertionAnchor;
    }
    return null;
  }
}
