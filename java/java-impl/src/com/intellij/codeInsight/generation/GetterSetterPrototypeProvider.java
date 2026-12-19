// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.generation;

import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.util.PropertyUtilBase;
import com.intellij.util.indexing.DumbModeAccessType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public abstract class GetterSetterPrototypeProvider {
  public static final ExtensionPointName<GetterSetterPrototypeProvider> EP_NAME = ExtensionPointName.create("com.intellij.getterSetterProvider");
  @Contract(pure = true)
  public abstract boolean canGeneratePrototypeFor(PsiField field);
  public abstract PsiMethod[] generateGetters(PsiField field);
  public abstract PsiMethod[] generateSetters(PsiField field);
  @Contract(pure = true)
  public PsiMethod[] findGetters(PsiClass psiClass, String propertyName) {
    return null;
  }

  @Contract(pure = true)
  public String suggestGetterName(String propertyName) {
    return null;
  }

  @Contract(pure = true)
  public boolean isSimpleGetter(PsiMethod method, String oldPropertyName) {
    return false;
  }

  @Contract(pure = true)
  public abstract boolean isReadOnly(PsiField field);

  public static PsiMethod[] generateGetterSetters(PsiField field, boolean generateGetter) {
    return generateGetterSetters(field, generateGetter, true);
  }

  public static PsiMethod[] generateGetterSetters(PsiField field,
                                                  boolean generateGetter,
                                                  boolean ignoreInvalidTemplate) {
    return generateGetterSetters(field, generateGetter, ignoreInvalidTemplate, GetterSetterGenerationOptions.empty());
  }

  public static PsiMethod[] generateGetterSetters(PsiField field,
                                                  boolean generateGetter,
                                                  boolean ignoreInvalidTemplate,
                                                  @NotNull GetterSetterGenerationOptions options) {
    for (GetterSetterPrototypeProvider provider : EP_NAME.getExtensionList()) {
      if (provider.canGeneratePrototypeFor(field)) {
        return generateGetter ? provider.generateGetters(field) : provider.generateSetters(field);
      }
    }
    return new PsiMethod[]{generateGetter ? GenerateMembersUtil.generateGetterPrototype(field, ignoreInvalidTemplate, options) :
                           GenerateMembersUtil.generateSetterPrototype(field, ignoreInvalidTemplate, options)};
  }

  /**
   * The getter or the setter of the field as a draft, for a caller that needs only the signature of most prototypes.
   *
   * @return the draft of the method that {@link #generateGetterSetters(PsiField, boolean, boolean)} gives,
   * or null if an extension generates the methods of the field: the extension has no drafts
   */
  @ApiStatus.Internal
  public static @Nullable GenerateMembersUtil.PrototypeDraft generateGetterSetterDraft(@NotNull PsiField field,
                                                                                      boolean generateGetter,
                                                                                      boolean ignoreInvalidTemplate) {
    for (GetterSetterPrototypeProvider provider : EP_NAME.getExtensionList()) {
      if (provider.canGeneratePrototypeFor(field)) {
        return null;
      }
    }
    return GenerateMembersUtil.generatePrototypeDraft(field, generateGetter, ignoreInvalidTemplate);
  }

  public static boolean isReadOnlyProperty(PsiField field) {
      return DumbModeAccessType.RELIABLE_DATA_ONLY.ignoreDumbMode(() -> {
        for (GetterSetterPrototypeProvider provider : EP_NAME.getExtensionList()) {
          if (provider.canGeneratePrototypeFor(field)) return provider.isReadOnly(field);
        }
        return field.hasModifierProperty(PsiModifier.FINAL);
      });
  }

  public static PsiMethod[] findGetters(PsiClass aClass, String propertyName, boolean isStatic) {
    if (!isStatic) {
      for (GetterSetterPrototypeProvider provider : EP_NAME.getExtensionList()) {
        final PsiMethod[] getterSetter = provider.findGetters(aClass, propertyName);
        if (getterSetter != null) return getterSetter;
      }
    }
    final PsiMethod propertyGetterSetter = PropertyUtilBase.findPropertyGetter(aClass, propertyName, isStatic, false);
    if (propertyGetterSetter != null) {
      return new PsiMethod[] {propertyGetterSetter};
    }
    return null;
  }

  public static String suggestNewGetterName(String oldPropertyName, String newPropertyName, PsiMethod method) {
    for (GetterSetterPrototypeProvider provider : EP_NAME.getExtensionList()) {
      if (provider.isSimpleGetter(method, oldPropertyName)) {
        return provider.suggestGetterName(newPropertyName);
      }
    }
    return null;
  }
}
