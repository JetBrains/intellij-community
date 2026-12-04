// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit;

import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.Location;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.junit2.PsiMemberParameterizedLocation;
import com.intellij.execution.junit2.info.MethodLocation;
import com.intellij.ide.util.PsiClassRenderingInfo;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.compiler.JavaCompilerBundle;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Condition;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.search.searches.ClassInheritorsSearch;
import com.intellij.psi.util.PsiClassUtil;
import com.intellij.ui.list.TargetPopup;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static com.intellij.util.PopupUtilsKt.getBestPopupPosition;

public class InheritorChooser {

  protected void runForClasses(final List<PsiClass> classes, final PsiMethod method, final ConfigurationContext context, final Runnable performRunnable) {
    performRunnable.run();
  }

  protected void runForClass(final PsiClass aClass, final PsiMethod psiMethod, final ConfigurationContext context, final Runnable performRunnable) {
    performRunnable.run();
  }

  public boolean runMethodInAbstractClass(final ConfigurationContext context,
                                          final Runnable performRunnable,
                                          final PsiMethod psiMethod,
                                          final PsiClass containingClass) {
    return runMethodInAbstractClass(context, performRunnable, psiMethod, containingClass,
                                    psiClass -> psiClass.hasModifierProperty(PsiModifier.ABSTRACT));
  }

  public boolean runMethodInAbstractClass(final ConfigurationContext context,
                                          final Runnable performRunnable,
                                          final PsiMethod psiMethod,
                                          final PsiClass containingClass,
                                          final Condition<? super PsiClass> acceptAbstractCondition) {
    if (containingClass != null && acceptAbstractCondition.value(containingClass)) {
      final Location location = context.getLocation();
      if (location instanceof MethodLocation loc) {
        final PsiClass aClass = loc.getContainingClass();
        if (!aClass.hasModifierProperty(PsiModifier.ABSTRACT)) {
          return false;
        }
      } else if (location instanceof PsiMemberParameterizedLocation) {
        return false;
      }

      final List<PsiClass> classes = new ArrayList<>();
      final List<Row> rows = new ArrayList<>();
      if (!ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
        collectClasses(containingClass, classes, new HashSet<>());
        rows.addAll(ReadAction.compute(() -> createRows(classes)));
      }, ExecutionBundle.message("search.for.0.inheritors", containingClass.getQualifiedName()), true, containingClass.getProject())) {
        return true;
      }

      if (classes.size() == 1) {
        runForClass(classes.getFirst(), psiMethod, context, performRunnable);
        return true;
      }
      if (classes.isEmpty()) return false;
      final FileEditor fileEditor = PlatformCoreDataKeys.FILE_EDITOR.getData(context.getDataContext());
      if (fileEditor instanceof TextEditor te) {
        final Document document = te.getEditor().getDocument();
        final PsiFile containingFile = PsiDocumentManager.getInstance(context.getProject()).getPsiFile(document);
        if (containingFile instanceof PsiClassOwner) {
          final List<PsiClass> psiClasses = new ArrayList<>(Arrays.asList(((PsiClassOwner)containingFile).getClasses()));
          psiClasses.retainAll(classes);
          if (psiClasses.size() == 1) {
            runForClass(psiClasses.getFirst(), psiMethod, context, performRunnable);
            return true;
          }
        }
      }
      String locationName = psiMethod != null ? psiMethod.getName() : containingClass.getName();
      TargetPopup.buildTargetPopupWithMultiSelect(rows, Row::presentation, row -> true)
        .setTitle(ExecutionBundle.message("test.cases.choosing.popup.title", locationName))
        .setMovable(true)
        .setResizable(false)
        .setRequestFocus(true)
        .setMinSize(JBUI.size(270, 55))
        .setItemsChosenCallback(chosenRows -> chooseAndPerform(chosenRows, psiMethod, context, performRunnable, classes))
        .createPopup()
        .show(getBestPopupPosition(context.getDataContext()));
      return true;
    }
    
    if (containingClass != null && !containingClass.hasModifierProperty(PsiModifier.STATIC)) {
      PsiClass gContainingClass = containingClass.getContainingClass();
      if (gContainingClass != null && !containingClass.isInheritor(gContainingClass, true)) {
        return runMethodInAbstractClass(context, performRunnable, psiMethod, gContainingClass, acceptAbstractCondition);
      }
    }
    return false;
  }

  private static void collectClasses(PsiClass containingClass, List<? super PsiClass> classes, Set<? super PsiClass> visited) {
    if (!visited.add(containingClass)) return;
    Set<PsiClass> containers = new HashSet<>();
    final boolean isJUnit5 = ReadAction.compute(() -> JUnitUtil.isJUnit5(containingClass));
    ClassInheritorsSearch.search(containingClass).forEach(aClass -> {
      PsiClass container = aClass.getContainingClass();
      if (container != null && container.hasModifierProperty(PsiModifier.ABSTRACT)) {
        containers.add(container);
      }
      if (isJUnit5 && JUnitUtil.isJUnit5TestClass(aClass, true) || PsiClassUtil.isRunnableClass(aClass, true, true)) {
        classes.add(aClass);
      }
      return true;
    });

    for (PsiClass container : containers) {
      collectClasses(container, classes, visited);
    }
  }

  private static @NotNull List<Row> createRows(@NotNull List<PsiClass> classes) {
    classes.sort(PsiElementRenderingInfo.getComparator(PsiClassRenderingInfo.INSTANCE));
    List<Row> rows = new ArrayList<>();
    String allInheritorsText = JavaCompilerBundle.message("all.inheritors", classes.size());
    rows.add(new AllInheritorsRow(TargetPresentation.builder(allInheritorsText).presentation()));
    for (PsiClass aClass : classes) {
      rows.add(new InheritorRow(aClass, PsiElementRenderingInfo.targetPresentation(aClass, PsiClassRenderingInfo.INSTANCE)));
    }
    return rows;
  }

  private void chooseAndPerform(Collection<? extends Row> chosenRows,
                                PsiMethod psiMethod,
                                ConfigurationContext context,
                                Runnable performRunnable,
                                List<PsiClass> classes) {
    if (chosenRows.isEmpty()) return;
    if (ContainerUtil.exists(chosenRows, AllInheritorsRow.class::isInstance)) {
      runForClasses(classes, psiMethod, context, performRunnable);
      return;
    }
    List<PsiClass> selectedClasses = ContainerUtil.map(ContainerUtil.filterIsInstance(chosenRows, InheritorRow.class), InheritorRow::inheritor);
    if (selectedClasses.size() == 1) {
      runForClass(selectedClasses.getFirst(), psiMethod, context, performRunnable);
    }
    else {
      runForClasses(selectedClasses, psiMethod, context, performRunnable);
    }
  }

  private sealed interface Row permits AllInheritorsRow, InheritorRow {
    @NotNull TargetPresentation presentation();
  }

  private record AllInheritorsRow(@NotNull TargetPresentation presentation) implements Row {}
  private record InheritorRow(@NotNull PsiClass inheritor, @NotNull TargetPresentation presentation) implements Row {}

  public static void chooseAbstractClassInheritors(final ConfigurationContext context,
                                                   final PsiClass psiClass,
                                                   final Consumer<? super List<PsiClass>> onClassesChosen) {
    InheritorChooser inheritorChooser = new InheritorChooser() {
      @Override
      protected void runForClasses(List<PsiClass> classes, PsiMethod method, ConfigurationContext context, Runnable performRunnable) {
        onClassesChosen.accept(classes);
      }

      @Override
      protected void runForClass(PsiClass aClass, PsiMethod psiMethod, ConfigurationContext context, Runnable performRunnable) {
        onClassesChosen.accept(List.of(aClass));
      }
    };
    if (!inheritorChooser.runMethodInAbstractClass(context, () -> {}, null, psiClass)) {
      onClassesChosen.accept(List.of(psiClass));
    }
  }
}