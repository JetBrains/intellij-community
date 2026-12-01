// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension;

import com.intellij.find.findUsages.FindUsagesHandler;
import com.intellij.find.findUsages.FindUsagesHandlerFactory;
import com.intellij.find.findUsages.FindUsagesOptions;
import com.intellij.find.findUsages.JavaFindUsagesHelper;
import com.intellij.openapi.project.DumbService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import de.plushnikov.intellij.plugin.psi.LombokLightClassBuilder;
import de.plushnikov.intellij.plugin.psi.LombokLightFieldBuilder;
import de.plushnikov.intellij.plugin.psi.LombokLightMethodBuilder;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;

/**
 * It should find calls to getters/setters of some field changed by lombok accessors
 */
public final class LombokFieldFindUsagesHandlerFactory extends FindUsagesHandlerFactory {

  public LombokFieldFindUsagesHandlerFactory() {
  }

  @Override
  public boolean canFindUsages(@NotNull PsiElement element) {
    if ((element instanceof PsiField || element instanceof PsiRecordComponent)
        && !DumbService.isDumb(element.getProject())) {
      final PsiMember psiMember = (PsiMember)element;
      final PsiClass containingClass = psiMember.getContainingClass();
      if (containingClass != null) {
        return ContainerUtil.exists(containingClass.getMethods(), LombokLightMethodBuilder.class::isInstance) ||
               ContainerUtil.exists(containingClass.getInnerClasses(), LombokLightClassBuilder.class::isInstance);
      }
    }
    return false;
  }

  @Override
  public FindUsagesHandler createFindUsagesHandler(@NotNull PsiElement element, boolean forHighlightUsages) {
    return new FindUsagesHandler(element) {
      @Override
      public boolean processElementUsages(@NotNull PsiElement element,
                                          @NotNull Processor<? super UsageInfo> processor,
                                          @NotNull FindUsagesOptions options) {
        return JavaFindUsagesHelper.processElementUsages(element, options, processor);
      }

      @Override
      public PsiElement @NotNull [] getSecondaryElements() {
        final PsiMember psiMember = (PsiMember)getPsiElement();
        final PsiClass containingClass = psiMember.getContainingClass();
        if (containingClass != null) {

          final Collection<PsiElement> elements = new ArrayList<>();
          processClass(containingClass, psiMember, elements);

          Arrays.stream(containingClass.getInnerClasses())
            .forEach(psiClass -> processClass(psiClass, psiMember, elements));

          return PsiUtilCore.toPsiElementArray(elements);
        }
        return PsiElement.EMPTY_ARRAY;
      }

      private static void processClass(PsiClass containingClass, PsiMember refPsiField, Collection<PsiElement> collector) {
        processClassMethods(containingClass, refPsiField, collector);
        processClassFields(containingClass, refPsiField, collector);
      }

      private static void processClassFields(PsiClass containingClass, PsiMember refPsiField, Collection<PsiElement> collector) {
        Arrays.stream(containingClass.getFields())
          .filter(LombokLightFieldBuilder.class::isInstance)
          .filter(psiField -> psiField.getNavigationElement() == refPsiField)
          .forEach(collector::add);
      }

      private static void processClassMethods(PsiClass containingClass, PsiMember refPsiField, Collection<PsiElement> collector) {
        Arrays.stream(containingClass.getMethods())
          .filter(LombokLightMethodBuilder.class::isInstance)
          .filter(psiMethod -> psiMethod.getNavigationElement() == refPsiField)
          .forEach(lombokMethod -> {
            // Mirror JavaFindUsagesHandler behaviour for physical methods with isSearchForBaseMethod:
            // search for the deepest super/interface method so that calls through an interface
            // reference (e.g. interf.getString()) are also reported as usages.
            // Direct calls on the concrete type (impl.getString()) are still found via
            // processInexactReference in MethodTextOccurrenceProcessor.
            PsiMethod[] superMethods = lombokMethod.findDeepestSuperMethods();
            if (superMethods.length > 0) {
              Collections.addAll(collector, superMethods);
            }
            else {
              collector.add(lombokMethod);
            }
          });
      }
    };
  }
}
