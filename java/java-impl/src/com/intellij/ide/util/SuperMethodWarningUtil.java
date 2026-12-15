// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util;

import com.intellij.java.JavaBundle;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.ElementDescriptionUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.FindSuperElementsHelper;
import com.intellij.psi.presentation.java.SymbolPresentationUtil;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.search.searches.DeepestSuperMethodsSearch;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.util.RefactoringDescriptionLocation;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.EDT;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public final class SuperMethodWarningUtil {
  private static final Key<List<SmartPsiElementPointer<PsiMethod>>> SIBLINGS = Key.create("MULTIPLE_INHERITANCE");
  private SuperMethodWarningUtil() {}

  public static PsiMethod @NotNull [] getTargetMethodCandidates(@NotNull PsiMethod method, @NotNull Collection<? extends PsiElement> ignore) {
    PsiClass aClass = method.getContainingClass();
    if (aClass == null) return new PsiMethod[]{method};

    final Collection<PsiMethod> superMethods = getSuperMethods(method, aClass, ignore);
    if (superMethods.isEmpty()) return new PsiMethod[]{method};
    return superMethods.toArray(PsiMethod.EMPTY_ARRAY);
  }

  public static PsiMethod @NotNull [] checkSuperMethods(@NotNull PsiMethod method, @NotNull @Nls String actionString) {
    return checkSuperMethods(method, actionString, Collections.emptyList());
  }

  public static PsiMethod @NotNull [] checkSuperMethods(@NotNull PsiMethod method, @NotNull Collection<? extends PsiElement> ignore) {
    return checkSuperMethods(method, null, ignore);
  }

  public static PsiMethod @NotNull [] checkSuperMethods(@NotNull PsiMethod method,
                                                        @Nullable @Nls String actionString,
                                                        @NotNull Collection<? extends PsiElement> ignore) {
    ThreadingAssertions.assertEventDispatchThread();
    PsiMethod[] methodTargetCandidates = getTargetMethodCandidates(method, ignore);
    if (methodTargetCandidates.length == 1 && methodTargetCandidates[0] == method) return methodTargetCandidates;
    if (ApplicationManager.getApplication().isUnitTestMode()) return methodTargetCandidates;

    List<PsiClass> superClasses = new ArrayList<>();
    boolean superAbstract = true;
    for (PsiMethod superMethod : methodTargetCandidates) {
      superClasses.add(superMethod.getContainingClass());
      superAbstract &= superMethod.hasModifierProperty(PsiModifier.ABSTRACT);
    }

    int shouldIncludeBase = showDialog(
      method.getProject(),
      ElementDescriptionUtil.getElementDescription(method, RefactoringDescriptionLocation.WITH_PARENT),
      actionString,
      superAbstract,
      method.getContainingClass().isInterface(),
      superClasses.toArray(PsiClass.EMPTY_ARRAY));
    return switch (shouldIncludeBase) {
      case Messages.YES -> methodTargetCandidates;
      case Messages.NO -> new PsiMethod[]{method};
      default -> PsiMethod.EMPTY_ARRAY;
    };
  }

  /**
   * Retrieves a collection of super methods for the specified method in the given class, considering
   * a collection of elements to ignore during the search.
   *
   * It runs on EDT for a rename with a user, and on a background thread inside a read action for a
   * rename with no user. On EDT the whole search goes under one modal progress, and a cancel throws
   * {@link ProcessCanceledException}. A modal progress on a background thread stops the interface of
   * a person who asked for nothing, and it needs the write thread to enter the modality.
   *
   * @param method the method for which super methods are to be retrieved; must not be null
   * @param aClass the class containing the method; used to determine certain aspects of the search
   * @param ignore a collection of elements to exclude from the resulting set of super methods; must not be null
   * @return a collection of super methods for the specified method, excluding those present in the ignore list; never null
   */
  @VisibleForTesting
  @ApiStatus.Internal
  public static @NotNull Collection<PsiMethod> getSuperMethods(@NotNull PsiMethod method, PsiClass aClass, @NotNull Collection<? extends PsiElement> ignore) {
    ThreadingAssertions.assertReadAccess();
    assert !ApplicationManager.getApplication().isWriteAccessAllowed();
    if (!EDT.isCurrentThreadEdt()) {
      return ReadAction.nonBlocking(() -> searchSuperMethods(method, aClass, ignore)).executeSynchronously();
    }
    Ref<Collection<PsiMethod>> superMethods = new Ref<>();
    if (!ProgressManager.getInstance().runProcessWithProgressSynchronously(
      () -> superMethods.set(ReadAction.compute(() -> searchSuperMethods(method, aClass, ignore))),
      JavaBundle.message("progress.title.searching.for.super.methods"), true, aClass.getProject())) {
      throw new ProcessCanceledException();
    }
    return superMethods.get();
  }

  private static @NotNull Collection<PsiMethod> searchSuperMethods(@NotNull PsiMethod method,
                                                                   PsiClass aClass,
                                                                   @NotNull Collection<? extends PsiElement> ignore) {
    Collection<PsiMethod> superMethods = new ArrayList<>(DeepestSuperMethodsSearch.search(method).findAll());
    superMethods.removeAll(ignore);

    if (superMethods.isEmpty()) {
      VirtualFile virtualFile = PsiUtilCore.getVirtualFile(aClass);
      if (virtualFile != null && ProjectRootManager.getInstance(aClass.getProject()).getFileIndex().isInSourceContent(virtualFile)) {
        PsiMethod siblingSuperMethod = FindSuperElementsHelper.getSiblingInheritedViaSubClass(method);
        if (siblingSuperMethod != null) {
          superMethods.add(siblingSuperMethod);
          superMethods.add(method); // add original method too because sometimes FindUsages can't find usages of this method by sibling super method
        }
      }
    }
    return superMethods;
  }

  public static PsiMethod checkSuperMethod(@NotNull PsiMethod method) {
    ThreadingAssertions.assertEventDispatchThread();
    if (method.getContainingClass() == null) return method;

    PsiMethod superMethod = method.findDeepestSuperMethod();
    if (superMethod == null) return method;
    if (ApplicationManager.getApplication().isUnitTestMode()) return superMethod;

    PsiClass containingClass = superMethod.getContainingClass();
    int useSuperMethod = showDialog(
      method.getProject(),
      ElementDescriptionUtil.getElementDescription(method, RefactoringDescriptionLocation.WITH_PARENT),
      RefactoringBundle.message("to.refactor"),
      superMethod.hasModifierProperty(PsiModifier.ABSTRACT),
      containingClass.isInterface(),
      containingClass
    );
    return switch (useSuperMethod) {
      case Messages.YES -> superMethod;
      case Messages.NO -> method;
      default -> null;
    };
  }

  public static void checkSuperMethod(@NotNull PsiMethod method,
                                      @NotNull PsiElementProcessor<? super PsiMethod> processor,
                                      @NotNull Editor editor) {
    checkSuperMethod(method, method.findDeepestSuperMethods(), processor, editor);
  }

  /**
   * Asks in a popup whether to refactor the deepest super method or only {@code method}, and gives the answer to {@code processor}.
   * The caller computes {@code superMethods} with {@link PsiMethod#findDeepestSuperMethods()}, for example in a background read action.
   */
  @ApiStatus.Internal
  public static void checkSuperMethod(@NotNull PsiMethod method,
                                      PsiMethod @NotNull [] superMethods,
                                      @NotNull PsiElementProcessor<? super PsiMethod> processor,
                                      @NotNull Editor editor) {
    ThreadingAssertions.assertEventDispatchThread();
    PsiClass aClass = method.getContainingClass();
    if (aClass == null) {
      processor.execute(method);
      return;
    }

    if (superMethods.length == 0) {
      processor.execute(method);
      return;
    }

    final PsiClass containingClass = superMethods[0].getContainingClass();
    if (containingClass == null) {
      processor.execute(method);
      return;
    }

    if (ApplicationManager.getApplication().isUnitTestMode()) {
      putSiblings(superMethods, superMethods[0]);
      processor.execute(superMethods[0]);
      return;
    }

    final String renameBase = JavaRefactoringBundle.message("refactor.base.method.choice", superMethods.length > 1 ? 0 : 1);
    final String renameCurrent = JavaRefactoringBundle.message("refactor.only.current.method.choice");
    String title;
    if (superMethods.length > 1) {
      title = JavaBundle.message("rename.super.methods.chooser.popup.title", method.getName(), superMethods.length);
    }
    else {
      title = JavaBundle.message("rename.super.base.chooser.popup.title",
                                 method.getName(), 
                                 containingClass.isInterface() && !aClass.isInterface() ? 0 : 1, 
                                 SymbolPresentationUtil.getSymbolPresentableText(containingClass));
    }
    JBPopupFactory.getInstance().createPopupChooserBuilder(List.of(renameBase, renameCurrent))
      .setTitle(title)
      .setMovable(false)
      .setResizable(false)
      .setRequestFocus(true)
      .setItemChosenCallback(value -> {
        if (value.equals(renameBase)) {
          putSiblings(superMethods, superMethods[0]);
          processor.execute(superMethods[0]);
        }
        else {
          processor.execute(method);
        }
      })
      .createPopup().showInBestPositionFor(editor);
  }
  
  public static void putSiblings(PsiMethod[] siblings, PsiMethod method) {
    SmartPointerManager pointerManager = SmartPointerManager.getInstance(method.getProject());
    List<SmartPsiElementPointer<PsiMethod>> pointers =
      ContainerUtil.map(siblings, m -> pointerManager.createSmartPsiElementPointer(m));
    method.putUserData(SIBLINGS, pointers);
  }
  
  public static @Unmodifiable List<PsiMethod> getSiblings(PsiMethod method) {
    List<SmartPsiElementPointer<PsiMethod>> siblings = method.getUserData(SIBLINGS);
    if (siblings == null) return List.of(method);
    return ContainerUtil.map(siblings, p -> p.getElement());
  }

  /**
   * @param method       the method that the refactoring starts from
   * @param superMethods the base methods of {@code method}, see {@link #getTargetMethodCandidates}
   * @param actionString the verb of the refactoring, such as {@code "to rename"}
   * @return the question of the dialog of {@link #checkSuperMethods} as plain text in one paragraph. For example:
   * {@code "Method run() of class Sub overrides method of class Worker. Do you want to rename the base method instead?"}
   */
  @ApiStatus.Internal
  public static @Nls @NotNull String getQuestion(@NotNull PsiMethod method,
                                                PsiMethod @NotNull [] superMethods,
                                                @Nls @NotNull String actionString) {
    List<PsiClass> classes = ContainerUtil.mapNotNull(superMethods, PsiMethod::getContainingClass);
    boolean superAbstract = ContainerUtil.and(superMethods, superMethod -> superMethod.hasModifierProperty(PsiModifier.ABSTRACT));
    PsiClass containingClass = method.getContainingClass();
    boolean containedInInterface = containingClass != null && containingClass.isInterface();
    String name = StringUtil.capitalize(ElementDescriptionUtil.getElementDescription(method, RefactoringDescriptionLocation.WITH_PARENT));
    String relation;
    if (classes.size() == 1) {
      String className = ElementDescriptionUtil.getElementDescription(classes.getFirst(), RefactoringDescriptionLocation.WITH_PARENT);
      relation = containedInInterface || !superAbstract
                 ? JavaBundle.message("label.overrides.method.of_class_or_interface.name", className)
                 : JavaBundle.message("label.implements.method.of_class_or_interface.name", className);
    }
    else {
      String classNames = StringUtil.join(
        classes, aClass -> ElementDescriptionUtil.getElementDescription(aClass, RefactoringDescriptionLocation.WITH_PARENT), ", ");
      relation = JavaBundle.message("label.implements.method.of_interfaces", superAbstract ? 1 : 2) + " " + classNames + ".";
    }
    String prompt = JavaBundle.message("prompt.do.you.want.to.action_verb.the.method.from_class", classes.size(), actionString);
    return StringUtil.removeHtmlTags(name + " " + relation + " " + prompt);
  }

  @Messages.YesNoCancelResult
  private static int showDialog(@NotNull Project project,
                                @NotNull String name,
                                @Nls @Nullable String actionString,
                                boolean isSuperAbstract,
                                boolean isContainedInInterface,
                                PsiClass @NotNull ... classes) {
    String message = getDialogMessage(name, actionString, isSuperAbstract, isContainedInInterface, classes);
    return Messages.showYesNoCancelDialog(project,
                                          message, JavaBundle.message("dialog.title.super.method.found"), 
                                          JavaBundle.message("button.base.method", classes.length),
                                          JavaBundle.message("button.current.method"),
                                          Messages.getCancelButton(), Messages.getQuestionIcon());
  }

  private static @Nls @NotNull String getDialogMessage(@NlsSafe @NotNull String name,
                                                       @Nls @Nullable String actionString,
                                                       boolean isSuperAbstract,
                                                       boolean isContainedInInterface,
                                                       PsiClass @NotNull ... classes) {
    HtmlBuilder labelText = new HtmlBuilder();
    labelText.appendRaw(StringUtil.capitalize(name)).br();
    if (classes.length == 1) {
      final String className = ElementDescriptionUtil.getElementDescription(classes[0], RefactoringDescriptionLocation.WITH_PARENT);
      labelText.appendRaw(isContainedInInterface || !isSuperAbstract
                          ? JavaBundle.message("label.overrides.method.of_class_or_interface.name", className)
                          : JavaBundle.message("label.implements.method.of_class_or_interface.name", className));
    }
    else {
      labelText.append(JavaBundle.message("label.implements.method.of_interfaces", isSuperAbstract ? 1 : 2)).br();
      for (@NlsSafe PsiClass aClass : classes) {
        labelText.br().nbsp(2).appendRaw(ElementDescriptionUtil.getElementDescription(aClass, RefactoringDescriptionLocation.WITH_PARENT));
      }
    }

    labelText.br().br();
    labelText.append(HtmlChunk.text(JavaBundle.message("prompt.do.you.want.to.action_verb.the.method.from_class",
                                                       classes.length,
                                                       ObjectUtils.notNull(actionString, RefactoringBundle.message("to.refactor")))));
    return labelText.wrapWithHtmlBody().toString();
  }
}