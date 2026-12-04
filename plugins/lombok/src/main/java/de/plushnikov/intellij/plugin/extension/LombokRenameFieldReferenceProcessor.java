// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.extension;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.impl.light.LightRecordField;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.rename.ModPlanBridgeRenameProvider;
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider;
import com.intellij.refactoring.rename.RenameJavaVariableProcessor;
import com.intellij.util.containers.ContainerUtil;
import de.plushnikov.intellij.plugin.LombokClassNames;
import de.plushnikov.intellij.plugin.processor.field.AccessorsInfo;
import de.plushnikov.intellij.plugin.processor.handler.BuilderHandler;
import de.plushnikov.intellij.plugin.processor.handler.singular.BuilderElementHandler;
import de.plushnikov.intellij.plugin.processor.handler.singular.SingularHandlerFactory;
import de.plushnikov.intellij.plugin.psi.LombokLightClassBuilder;
import de.plushnikov.intellij.plugin.psi.LombokLightFieldBuilder;
import de.plushnikov.intellij.plugin.psi.LombokLightMethodBuilder;
import de.plushnikov.intellij.plugin.thirdparty.LombokUtils;
import de.plushnikov.intellij.plugin.util.PsiAnnotationSearchUtil;
import de.plushnikov.intellij.plugin.util.PsiAnnotationUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class LombokRenameFieldReferenceProcessor extends RenameJavaVariableProcessor {

  @Override
  public boolean canProcessElement(@NotNull PsiElement element) {
    return hasLombokAccessors(element);
  }

  @Override
  public void prepareRenaming(@NotNull PsiElement element, @NotNull String newFieldName, @NotNull Map<PsiElement, String> allRenames) {
    prepareAccessorRenames(element, newFieldName, allRenames);
  }

  private static boolean hasLombokAccessors(@NotNull PsiElement element) {
    if ((element instanceof PsiField || element instanceof PsiRecordComponent) && !(element instanceof LombokLightFieldBuilder)
        && !(element instanceof LightRecordField)) {
      final PsiClass containingClass = ((PsiMember)element).getContainingClass();
      if (null != containingClass) {
        return ContainerUtil.exists(containingClass.getMethods(), LombokLightMethodBuilder.class::isInstance) ||
               ContainerUtil.exists(containingClass.getInnerClasses(), LombokLightClassBuilder.class::isInstance);
      }
    }
    return false;
  }

  private static void prepareAccessorRenames(@NotNull PsiElement element,
                                             @NotNull String newFieldName,
                                             @NotNull Map<PsiElement, String> allRenames) {
    // element is a PsiField or PsiRecordComponent
    if (!(element instanceof PsiMember psiElementAsMember)) return;
    if (!(element instanceof PsiVariable psiElementAsVariable)) return;

    final PsiClass containingClass = psiElementAsMember.getContainingClass();
    final String currentFieldName = psiElementAsMember.getName();
    if (null != containingClass) {
      final boolean isBoolean = PsiTypes.booleanType().equals(psiElementAsVariable.getType());

      final AccessorsInfo accessorsInfo;
      if (element instanceof PsiField psiField) {
        accessorsInfo = AccessorsInfo.buildFor(psiField);

        final String getterName = LombokUtils.toGetterName(accessorsInfo, currentFieldName, isBoolean);
        final String newGetterName = LombokUtils.toGetterName(accessorsInfo, newFieldName, isBoolean);
        if (StringUtil.isNotEmpty(getterName) && StringUtil.isNotEmpty(newGetterName)) {
          final PsiMethod[] psiGetterMethods = containingClass.findMethodsByName(getterName, false);
          for (PsiMethod psiMethod : psiGetterMethods) {
            allRenames.put(psiMethod, newGetterName);
          }
        }

        final String setterName = LombokUtils.toSetterName(accessorsInfo, currentFieldName, isBoolean);
        final String newSetterName = LombokUtils.toSetterName(accessorsInfo, newFieldName, isBoolean);
        if (StringUtil.isNotEmpty(setterName) && StringUtil.isNotEmpty(newSetterName)) {
          final PsiMethod[] psiSetterMethods = containingClass.findMethodsByName(setterName, false);
          for (PsiMethod psiMethod : psiSetterMethods) {
            allRenames.put(psiMethod, newSetterName);
          }
        }

        if (!accessorsInfo.isFluent()) {
          final String witherName = LombokUtils.toWitherName(accessorsInfo, currentFieldName, isBoolean);
          final String newWitherName = LombokUtils.toWitherName(accessorsInfo, newFieldName, isBoolean);
          if (StringUtil.isNotEmpty(witherName) && StringUtil.isNotEmpty(newWitherName)) {
            final PsiMethod[] psiWitherMethods = containingClass.findMethodsByName(witherName, false);
            for (PsiMethod psiMethod : psiWitherMethods) {
              allRenames.put(psiMethod, newWitherName);
            }
          }
        }
      }
      else {
        accessorsInfo = AccessorsInfo.buildFor(containingClass);
      }

      final PsiAnnotation builderAnnotation =
        PsiAnnotationSearchUtil.findAnnotation(containingClass, LombokClassNames.BUILDER, LombokClassNames.SUPER_BUILDER, LombokClassNames.EXPERIMENTAL_SUPER_BUILDER);
      if (null != builderAnnotation) {
        final PsiAnnotation singularAnnotation = PsiAnnotationSearchUtil.findAnnotation(psiElementAsMember, LombokClassNames.SINGULAR);
        final BuilderElementHandler handler = SingularHandlerFactory.getHandlerFor(psiElementAsVariable, null != singularAnnotation);

        final String setterPrefix =
          PsiAnnotationUtil.getStringAnnotationValue(builderAnnotation, BuilderHandler.ANNOTATION_SETTER_PREFIX, "");

        final String currentFiledNameWithoutPrefix = accessorsInfo.removePrefixWithDefault(currentFieldName);
        final List<String> currentBuilderMethodNames = handler.getBuilderMethodNames(currentFiledNameWithoutPrefix,
                                                                                     setterPrefix,
                                                                                     singularAnnotation,
                                                                                     accessorsInfo.getCapitalizationStrategy());

        final String newFieldNameWithoutPrefix = accessorsInfo.removePrefixWithDefault(newFieldName);
        final List<String> newBuilderMethodNames = handler.getBuilderMethodNames(newFieldNameWithoutPrefix,
                                                                                 setterPrefix,
                                                                                 singularAnnotation,
                                                                                 accessorsInfo.getCapitalizationStrategy());

        if (currentBuilderMethodNames.size() == newBuilderMethodNames.size()) {
          Arrays.stream(containingClass.getInnerClasses())
            .map(PsiClass::getMethods)
            .flatMap(Arrays::stream)
            .filter(LombokLightMethodBuilder.class::isInstance)
            .filter(psiMethod -> psiMethod.getNavigationElement() == element)
            .forEach(psiMethod -> {
              final int methodIndex = currentBuilderMethodNames.indexOf(psiMethod.getName());
              if (methodIndex >= 0) {
                allRenames.put(psiMethod, newBuilderMethodNames.get(methodIndex));
              }
            });
        }
      }

      final boolean hasFieldNameConstantAnnotation =
        PsiAnnotationSearchUtil.isAnnotatedWith(containingClass, LombokClassNames.FIELD_NAME_CONSTANTS);
      if (hasFieldNameConstantAnnotation) {
        Arrays.stream(containingClass.getInnerClasses())
          .map(PsiClass::getFields)
          .flatMap(Arrays::stream)
          .filter(LombokLightFieldBuilder.class::isInstance)
          .filter(myField -> myField.getNavigationElement() == element)
          .forEach(myField -> allRenames.put(myField, newFieldName));
      }

      final boolean hasWithAnnotationOnClass =
        PsiAnnotationSearchUtil.isAnnotatedWith(containingClass, LombokClassNames.WITH, LombokClassNames.WITHER);
      final boolean hasWithAnnotationOnElement =
        PsiAnnotationSearchUtil.isAnnotatedWith(psiElementAsVariable, LombokClassNames.WITH, LombokClassNames.WITHER);
      if (hasWithAnnotationOnClass || hasWithAnnotationOnElement) {

        final String currentWitherName = LombokUtils.getWitherName(psiElementAsVariable, currentFieldName, accessorsInfo);
        final String witherName = LombokUtils.getWitherName(psiElementAsVariable, newFieldName, accessorsInfo);

        Arrays.stream(containingClass.getMethods())
          .filter(LombokLightMethodBuilder.class::isInstance)
          .filter(psiMethod -> psiMethod.getNavigationElement() == element)
          .filter(psiMethod -> psiMethod.getName().equals(currentWitherName))
          .forEach(psiMethod -> {
            allRenames.put(psiMethod, witherName);
          });
      }
    }
  }

  /**
   * Adds the Lombok accessors of a field to its rename on the ModPlan engine, see {@link ModPlanBridgeRenameProvider}. The provider of
   * Java variables owns the field, as the legacy rename gives it to {@code RenameJavaVariableProcessor}, so this provider prepares the
   * rename of an element that it does not own, as the legacy rename lets every processor of an element add to its rename.
   * The hooks of the base class do not fit: its {@code shouldPrepareWith} is {@code isOwner}, and its {@code prepareRenaming} runs the
   * processor that {@code forElement} gives, which is the one of the owner. So the hooks call the static helpers of this processor.
   */
  @ApiStatus.Internal
  public static final class ModPlanLombokRenameFieldReferenceProvider extends ModPlanBridgeRenameProvider {
    public ModPlanLombokRenameFieldReferenceProvider() {
      super(new LombokRenameFieldReferenceProcessor());
    }

    @Override
    protected boolean shouldPrepareWith(@NotNull SymbolPointer subject, @NotNull ModPlanRenameProvider owner) {
      PsiElement element = subject.element();
      return element != null && hasLombokAccessors(element);
    }

    @Override
    protected void prepareRenaming(@NotNull PsiElement element,
                                   @NotNull String newName,
                                   @NotNull Map<PsiElement, String> renamed,
                                   @NotNull ModPlanOptionValues answers) {
      prepareAccessorRenames(element, newName, renamed);
    }
  }
}
