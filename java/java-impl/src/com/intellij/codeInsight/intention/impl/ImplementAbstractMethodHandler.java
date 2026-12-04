// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.intention.impl;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.FileModificationService;
import com.intellij.codeInsight.generation.OverrideImplementUtil;
import com.intellij.ide.util.PsiClassRenderingInfo;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.java.JavaBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiEnumConstantInitializer;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiFormatUtilBase;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.ui.list.TargetPopup;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.ListSelectionModel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public class ImplementAbstractMethodHandler {
  private static final Logger LOG = Logger.getInstance(ImplementAbstractMethodHandler.class);

  /**
   * Renders a class, or an enum constant without an initializing class.
   */
  private static final PsiElementRenderingInfo<PsiElement> TARGET_RENDERING_INFO = new PsiElementRenderingInfo<>() {
    @Override
    public @NotNull String getPresentableText(@NotNull PsiElement element) {
      return element instanceof PsiClass psiClass ? PsiClassRenderingInfo.INSTANCE.getPresentableText(psiClass)
                                                  : ((PsiEnumConstant)element).getName();
    }

    @Override
    public @Nullable String getContainerText(@NotNull PsiElement element) {
      return element instanceof PsiClass ? PsiClassRenderingInfo.getContainerTextStatic(element)
                                         : ((PsiEnumConstant)element).getContainingClass().getQualifiedName();
    }
  };

  private final Project myProject;
  private final Editor myEditor;
  private final PsiMethod myMethod;

  public ImplementAbstractMethodHandler(Project project, Editor editor, PsiMethod method) {
    myProject = project;
    myEditor = editor;
    myMethod = method;
  }

  public void invoke() {
    PsiDocumentManager.getInstance(myProject).commitAllDocuments();

    Ref<@Nls String> problemDetected = new Ref<>();
    Ref<List<TargetRow>> result = new Ref<>();
    ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> ReadAction.runBlocking(() -> {
      final PsiClass psiClass = myMethod.getContainingClass();
      if (!psiClass.isValid()) return;
      PsiElement[] targets = psiClass.isEnum() ? getEnumConstantImplementations(psiClass) : getClassImplementations(psiClass, problemDetected);
      result.set(createRows(targets));
    }), JavaBundle.message("intention.implement.abstract.method.searching.for.descendants.progress"), true, myProject);

    List<TargetRow> rows = result.get();
    if (rows == null) return;

    if (rows.isEmpty()) {
      Messages.showMessageDialog(myProject,
                                 problemDetected.isNull() ? JavaBundle.message("intention.implement.abstract.method.error.no.classes.message") : problemDetected.get(),
                                 JavaBundle.message("intention.implement.abstract.method.error.no.classes.title"),
                                 Messages.getInformationIcon());
      return;
    }

    if (rows.size() == 1) {
      implementInClass(new Object[]{rows.getFirst().target()});
      return;
    }

    TargetPopup.buildTargetPopupWithMultiSelect(rows, TargetRow::presentation, row -> true)
      .setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION)
      .setTitle(CodeInsightBundle.message("intention.implement.abstract.method.class.chooser.title"))
      .setItemsChosenCallback(chosenRows -> {
        if (!chosenRows.isEmpty()) {
          implementInClass(ContainerUtil.map2Array(chosenRows, Object.class, TargetRow::target));
        }
      })
      .createPopup()
      .showInBestPositionFor(myEditor);
  }

  public void implementInClass(final Object[] selection) {
    for (Object o : selection) {
      if (!((PsiElement)o).isValid()) return;
    }
    CommandProcessor.getInstance().executeCommand(myProject, () -> {
      final LinkedHashSet<PsiClass> classes = new LinkedHashSet<>();
      for (final Object o : selection) {
        if (o instanceof PsiEnumConstant) {
          classes.add(ApplicationManager.getApplication().runWriteAction(new Computable<>() {
            @Override
            public PsiClass compute() {
              return ((PsiEnumConstant)o).getOrCreateInitializingClass();
            }
          }));
        }
        else {
          classes.add((PsiClass)o);
        }
      }
      if (!FileModificationService.getInstance().preparePsiElementsForWrite(classes)) return;
      ApplicationManager.getApplication().runWriteAction(() -> {
        for (PsiClass psiClass : classes) {
          try {
            OverrideImplementUtil.overrideOrImplement(psiClass, myMethod);
          }
          catch (IncorrectOperationException e) {
            LOG.error(e);
          }
        }
      });
    }, JavaBundle.message("intention.implement.abstract.method.command.name"), null);
  }

  private PsiElement @NotNull [] getEnumConstantImplementations(@NotNull PsiClass psiClass) {
    final List<PsiElement> enumConstants = new ArrayList<>();
    for (PsiField field : psiClass.getFields()) {
      if (field instanceof PsiEnumConstant) {
        final PsiEnumConstantInitializer initializingClass = ((PsiEnumConstant)field).getInitializingClass();
        if (initializingClass != null) {
          PsiMethod method = initializingClass.findMethodBySignature(myMethod, true);
          if (method == null || !method.getContainingClass().equals(initializingClass)) {
            enumConstants.add(initializingClass);
          }
        }
        else {
          enumConstants.add(field);
        }
      }
    }
    return PsiUtilCore.toPsiElementArray(enumConstants);
  }

  private PsiClass[] getClassImplementations(final PsiClass psiClass, Ref<@Nls String> problemDetected) {
    ArrayList<PsiClass> list = new ArrayList<>();
    Set<String> classNamesWithPotentialImplementations = new LinkedHashSet<>();
    for (PsiClass inheritor : ClassInheritorsSearch.search(psiClass).asIterable()) {
      if (!inheritor.isInterface() || PsiUtil.isAvailable(JavaFeature.EXTENSION_METHODS, inheritor)) {
        final PsiSubstitutor classSubstitutor = TypeConversionUtil.getClassSubstitutor(psiClass, inheritor, PsiSubstitutor.EMPTY);
        PsiMethod method = classSubstitutor != null ? MethodSignatureUtil.findMethodBySignature(inheritor, myMethod.getSignature(classSubstitutor), true)
                                                    : inheritor.findMethodBySignature(myMethod, true);
        if (method == null) continue;
        PsiClass containingClass = method.getContainingClass();
        if (!psiClass.equals(containingClass)) {
          if (containingClass != null) {
            classNamesWithPotentialImplementations.add(PsiFormatUtil.formatClass(containingClass, PsiFormatUtilBase.SHOW_NAME));
          }
          continue;
        }
        list.add(inheritor);
      }
    }

    if (!classNamesWithPotentialImplementations.isEmpty()) {
      @NlsSafe String classNames = StringUtil.join(classNamesWithPotentialImplementations, ", ");
      problemDetected.set(JavaBundle.message("implement.abstract.method.potential.implementations.with.weaker.access", classNames));
    }
    return list.toArray(PsiClass.EMPTY_ARRAY);
  }

  /**
   * Sorts the targets: the enum constants first, then the classes.
   */
  private static @NotNull List<TargetRow> createRows(PsiElement @NotNull [] targets) {
    Comparator<PsiClass> classComparator = PsiElementRenderingInfo.getComparator(PsiClassRenderingInfo.INSTANCE);
    Arrays.sort(targets, (o1, o2) -> {
      if (o1 instanceof PsiEnumConstant c1 && o2 instanceof PsiEnumConstant c2) {
        return c1.getName().compareTo(c2.getName());
      }
      if (o1 instanceof PsiEnumConstant) return -1;
      if (o2 instanceof PsiEnumConstant) return 1;
      return classComparator.compare((PsiClass)o1, (PsiClass)o2);
    });
    return ContainerUtil.map(targets, target -> new TargetRow(target, PsiElementRenderingInfo.targetPresentation(target, TARGET_RENDERING_INFO)));
  }

  /**
   * @param target a {@link PsiClass} or a {@link PsiEnumConstant}
   */
  private record TargetRow(@NotNull PsiElement target, @NotNull TargetPresentation presentation) {
  }
}
