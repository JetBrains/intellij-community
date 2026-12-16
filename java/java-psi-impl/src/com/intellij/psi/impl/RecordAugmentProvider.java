// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl;

import com.intellij.java.syntax.parser.JavaKeywords;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiRecordHeader;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.augment.PsiAugmentProvider;
import com.intellij.psi.impl.java.stubs.PsiRecordComponentStub;
import com.intellij.psi.impl.light.LightMethod;
import com.intellij.psi.impl.light.LightRecordCanonicalConstructor;
import com.intellij.psi.impl.light.LightRecordField;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.impl.source.PsiExtensibleClass;
import com.intellij.psi.impl.source.PsiRecordComponentImpl;
import com.intellij.psi.util.AccessModifier;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.util.IncorrectOperationException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

public final class RecordAugmentProvider extends PsiAugmentProvider implements DumbAware {
  @Override
  protected @NotNull <Psi extends PsiElement> List<Psi> getAugments(@NotNull PsiElement element,
                                                                    @NotNull Class<Psi> type,
                                                                    @Nullable String nameHint) {
    if (element instanceof PsiExtensibleClass) {
      PsiExtensibleClass aClass = (PsiExtensibleClass)element;
      if (!aClass.isRecord()) return Collections.emptyList();
      if (type == PsiMethod.class && !(element instanceof PsiCompiledElement)) {
        // We do not remove constructor and accessors in compiled records, so no need to augment
        return getAccessorsAugments(aClass);
      }
      if (type == PsiField.class) {
        return getFieldAugments(aClass);
      }
    }
    return Collections.emptyList();
  }

  private static @NotNull <Psi extends PsiElement> List<Psi> getAccessorsAugments(PsiExtensibleClass aClass) {
    PsiRecordHeader header = aClass.getRecordHeader();
    if (header == null) return Collections.emptyList();
    PsiRecordComponent[] components = aClass.getRecordComponents();
    PsiElementFactory factory = JavaPsiFacade.getInstance(aClass.getProject()).getElementFactory();
    ArrayList<Psi> methods = new ArrayList<>(components.length);
    List<PsiMethod> ownMethods = aClass.getOwnMethods();
    for (PsiRecordComponent component : components) {
      if (!shouldGenerateMethod(component, ownMethods)) continue;
      PsiMethod recordMethod = createRecordMethod(component, factory);
      if (recordMethod == null) continue;
      LightMethod method = new LightRecordMethod(aClass.getManager(), recordMethod, aClass, component);
      //noinspection unchecked
      methods.add((Psi)method);
    }
    PsiMethod constructor = getCanonicalConstructor(aClass, ownMethods, header);
    if (constructor != null) {
      //noinspection unchecked
      methods.add((Psi)constructor);
    }
    return methods;
  }

  private static @Nullable PsiMethod getCanonicalConstructor(@NotNull PsiExtensibleClass aClass,
                                                             List<PsiMethod> ownMethods,
                                                             @NotNull PsiRecordHeader recordHeader) {
    String className = aClass.getName();
    if (className == null) return null;
    if (hasConstructor(aClass, ownMethods)) return null;

    PsiElementFactory factory = JavaPsiFacade.getElementFactory(recordHeader.getProject());
    PsiRecordComponent[] components = recordHeader.getRecordComponents();
    // LightRecordConstructorParameter takes the type and the annotations from the record component
    String sb = className + "(" + StringUtil.join(components, c -> getParameterText(c), ",") + "){"
                + StringUtil.join(components, c -> "this." + c.getName() + "=" + c.getName() + ";", "\n")
                + "}";
    PsiMethod nonPhysical;
    try {
      nonPhysical = factory.createMethodFromText(sb, recordHeader.getContainingClass());
    }
    catch (IncorrectOperationException e) {
      return null;
    }
    PsiModifierList classModifierList = aClass.getModifierList();
    AccessModifier modifier = classModifierList == null ? AccessModifier.PUBLIC : AccessModifier.fromModifierList(classModifierList);
    nonPhysical.getModifierList().setModifierProperty(modifier.toPsiModifier(), true);
    return new LightRecordCanonicalConstructor(nonPhysical, aClass);
  }

  private static boolean hasConstructor(@NotNull PsiExtensibleClass aClass, List<PsiMethod> ownMethods) {
    Supplier<Boolean> hasConstructorFinder = () -> {
      for (PsiMethod method : ownMethods) {
        if (JavaPsiRecordUtil.isCompactConstructor(method) || JavaPsiRecordUtil.isExplicitCanonicalConstructor(method)) return true;
      }
      return false;
    };
    DumbService dumbService = DumbService.getInstance(aClass.getProject());
    AtomicBoolean hasConstructor = new AtomicBoolean(false);
    if (dumbService.isAlternativeResolveEnabled()) {
      hasConstructor.set(hasConstructorFinder.get());
    }
    else {
      //it is necessary to check with alternative resolver
      //because it is necessary to find its super class (in dumb mode)
      dumbService.runWithAlternativeResolveEnabled(() -> {
        hasConstructor.set(hasConstructorFinder.get());
      });
    }
    return hasConstructor.get();
  }

  private static boolean shouldGenerateMethod(PsiRecordComponent component, List<PsiMethod> ownMethods) {
    String componentName = component.getName();
    for (PsiMethod method : ownMethods) {
      // Return type is not checked to avoid unnecessary warning about clashing signatures in case of different return types
      if (componentName.equals(method.getName()) && method.getParameterList().isEmpty()) return false;
    }
    return true;
  }

  public static @NotNull <Psi extends PsiElement> List<Psi> getFieldAugments(PsiClass aClass) {
    PsiRecordComponent[] components = aClass.getRecordComponents();
    PsiElementFactory factory = JavaPsiFacade.getInstance(aClass.getProject()).getElementFactory();
    ArrayList<Psi> fields = new ArrayList<>(components.length);
    for (PsiRecordComponent component : components) {
      PsiField recordField = createRecordField(component, factory);
      if (recordField == null) continue;
      @SuppressWarnings("unchecked")
      Psi field = (Psi)new LightRecordField(aClass.getManager(), recordField, aClass, component);
      fields.add(field);
    }
    return fields;
  }

  private static @Nullable PsiField createRecordField(@NotNull PsiRecordComponent component, @NotNull PsiElementFactory factory) {
    String name = component.getName();
    if (hasForbiddenType(component)) return null;
    String typeText = getTypeText(component);
    if (typeText == null) return null;
    try {
      return factory.createFieldFromText("private final " + typeText + " " + name + ";", component.getContainingClass());
    }
    catch (IncorrectOperationException e) {
      // typeText could be unparseable, like '@int'
      return null;
    }
  }

  private static @Nullable PsiMethod createRecordMethod(@NotNull PsiRecordComponent component, @NotNull PsiElementFactory factory) {
    String name = component.getName();
    if (hasForbiddenType(component)) return null;
    String typeText = getTypeText(component);
    if (typeText == null) return null;
    try {
      return factory.createMethodFromText("public " + typeText + " " + name + "(){ return " + name + "; }", component.getContainingClass());
    }
    catch (IncorrectOperationException e) {
      // typeText could be unparseable, like '@int'
      return null;
    }
  }

  private static boolean hasForbiddenType(@NotNull PsiRecordComponent component) {
    String typeText = getDeclaredTypeText(component);
    return typeText == null || typeText.equals(JavaKeywords.RECORD);
  }

  private static @Nullable String getTypeText(@NotNull PsiRecordComponent component) {
    String typeText = getDeclaredTypeText(component);
    if (typeText == null) return null;
    if (typeText.endsWith("...")) {
      typeText = typeText.substring(0, typeText.length() - 3) + "[]";
    }
    return typeText;
  }

  /**
   * Returns the text of the constructor parameter for the record component, without the declaration annotations.
   * The text keeps the brackets of a C-style array, which come after the name.
   */
  private static @NotNull String getParameterText(@NotNull PsiRecordComponent component) {
    PsiRecordComponentStub stub = component instanceof PsiRecordComponentImpl ? ((PsiRecordComponentImpl)component).getStub() : null;
    if (stub != null) {
      // The stub type includes the C-style brackets
      return stub.getType().annotatedText() + " " + component.getName();
    }
    PsiTypeElement typeElement = component.getTypeElement();
    String text = component.getText();
    return typeElement == null ? text : text.substring(typeElement.getStartOffsetInParent());
  }

  /**
   * Returns the type text of the record component as declared, with the type annotations.
   * When the AST is not loaded, reads the stub.
   */
  private static @Nullable String getDeclaredTypeText(@NotNull PsiRecordComponent component) {
    PsiRecordComponentStub stub = component instanceof PsiRecordComponentImpl ? ((PsiRecordComponentImpl)component).getStub() : null;
    if (stub != null) {
      return stub.getType().annotatedText();
    }
    PsiTypeElement typeElement = component.getTypeElement();
    return typeElement == null ? null : typeElement.getText();
  }
}
