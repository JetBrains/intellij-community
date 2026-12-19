/*
 * Copyright 2001-2013 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.jetbrains.java.generate.element;

import com.intellij.core.JavaPsiBundle;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.util.JavaElementKind;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.PropertyUtilBase;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.java.generate.psi.PsiAdapter;

/**
 * Factory for creating {@link FieldElement} or {@link ClassElement} objects.
 */
public final class ElementFactory {
  private static final Logger LOG = Logger.getInstance(ElementFactory.class);

  private ElementFactory() { }

  /**
   * Creates a new {@link ClassElement} object.
   *
   * @param clazz   class information.
   * @return a new {@link ClassElement} object.
   */
  public static ClassElement newClassElement(PsiClass clazz) {
    ClassElement ce = new ClassElement();

    // name
    if (clazz instanceof PsiImplicitClass) {
      ce.setName(clazz.getQualifiedName());
    }
    else if (clazz instanceof PsiAnonymousClass anonymousClass) {
      String name = anonymousClass.getBaseClassReference().getReferenceName();
      ce.setName(getAnonymousClassName(name));
    }
    else {
      ce.setName(clazz.getName());
    }
    ce.setQualifiedName(clazz.getQualifiedName());


    // super
    PsiClass superClass = clazz.getSuperClass();
    if (superClass != null && !CommonClassNames.JAVA_LANG_OBJECT.equals(superClass.getQualifiedName())) {
      ce.setSuperName(superClass.getName());
    }

    // interfaces
    ce.setImplementNames(PsiAdapter.getImplementsClassnames(clazz));

    // other
    ce.setEnum(clazz.isEnum());
    ce.setDeprecated(clazz.isDeprecated());
    ce.setException(PsiAdapter.isExceptionClass(clazz));
    ce.setAbstract(clazz.hasModifierProperty(PsiModifier.ABSTRACT));
    ce.setTypeParams(clazz.getTypeParameters().length);

    return ce;
  }

  private static @NotNull @Nls String getAnonymousClassName(@Nls String name) {
    return name != null ? JavaPsiBundle.message("java.terms.anonymous.class.base.ref", name)
                        : JavaElementKind.ANONYMOUS_CLASS.subject();
  }

  /**
   * Create a new {@link FieldElement} object.
   *
   * @param field   the {@link PsiField} to get the information from.
   * @return a new {@link FieldElement} object.
   */
  public static FieldElement newFieldElement(PsiField field, boolean useAccessor) {
    FieldElement fe = newFieldElementWithTypeOnDemand(field, useAccessor);
    fe.loadResolvedInfo();
    return fe;
  }

  /**
   * A {@link FieldElement} that computes the properties that need the resolve of the type on their first read.
   * The caller must read the properties while the PSI of the field is the PSI of this call.
   * After a change of the field, a part of the properties describes the old field, and the rest describes the new one.
   */
  static FieldElement newFieldElementWithTypeOnDemand(PsiField field, boolean useAccessor) {
    FieldElement fe = new FieldElement();
    fe.setName(field.getName());
    PsiRecordComponent component = JavaPsiRecordUtil.getComponentForField(field);
    final PsiMethod getterForField;
    if (useAccessor) {
      getterForField = component != null 
                       ? JavaPsiRecordUtil.getAccessorForRecordComponent(component)
                       : PropertyUtilBase.findGetterForField(field);
    }
    else {
      getterForField = null;
    }
    fe.setAccessor(getterForField != null ? getterForField.getName() + "()" : field.getName());

    if (PsiAdapter.isConstantField(field)) fe.setConstant(true);
    if (component != null) fe.setRecordComponent(true);
    PsiModifierList modifiers = field.getModifierList();
    if (modifiers != null) {
      if (modifiers.hasModifierProperty(PsiModifier.TRANSIENT)) fe.setModifierTransient(true);
      if (modifiers.hasModifierProperty(PsiModifier.VOLATILE)) fe.setModifierVolatile(true);
    }

    PsiElementFactory factory = JavaPsiFacade.getInstance(field.getProject()).getElementFactory();
    PsiType type = field.getType();
    setElementInfo(fe, factory, type, modifiers, () -> {
      if (PsiAdapter.isEnumField(field)) fe.setEnum(true);
    });

    return fe;
  }

  /**
   * Creates a new {@link MethodElement} object.
   *
   * @param method  the PSI method object.
   * @return a new {@link MethodElement} object.
   * @since 2.15
   */
  public static MethodElement newMethodElement(PsiMethod method) {
    MethodElement me = newMethodElementWithTypeOnDemand(method);
    me.loadResolvedInfo();
    return me;
  }

  /**
   * A {@link MethodElement} that computes the properties that need the resolve of the type on their first read.
   * The caller must read the properties while the PSI of the method is the PSI of this call.
   */
  static MethodElement newMethodElementWithTypeOnDemand(PsiMethod method) {
    MethodElement me = new MethodElement();
    PsiType type = method.getReturnType();
    PsiModifierList modifiers = method.getModifierList();

    // if something is wrong:
    // http://www.intellij.net/forums/thread.jsp?nav=false&forum=18&thread=88676&start=0&msRange=15
    if (type == null) {
      LOG.warn("This method does not have a valid return type: " + method.getName() + ", returnType=null");
      return me;
    }
    PsiElementFactory factory = JavaPsiFacade.getInstance(method.getProject()).getElementFactory();
    setElementInfo(me, factory, type, modifiers, null);

    // names
    String fieldName = PsiAdapter.getGetterFieldName(method);
    me.setName(fieldName == null ? method.getName() : fieldName);
    me.setFieldName(fieldName);
    me.setMethodName(method.getName());

    // getter
    me.setGetter(PsiAdapter.isGetterMethod(method));

    // misc
    me.setDeprecated(method.isDeprecated());
    me.setReturnTypeVoid(PsiAdapter.isTypeOfVoid(method.getReturnType()));

    // modifiers
    if (modifiers.hasModifierProperty(PsiModifier.ABSTRACT)) me.setModifierAbstract(true);
    if (modifiers.hasModifierProperty(PsiModifier.SYNCHRONIZED)) me.setModifierSynchronized(true);

    return me;
  }

  /**
   * Sets the basic element information from the given type.
   *
   * @param element   the element to set information from the type
   * @param type      the type
   * @param modifiers modifier list
   * @param resolvedInfo sets more information that needs the resolve of the type, or null
   * @since 2.15
   */
  private static void setElementInfo(AbstractElement element,
                                     PsiElementFactory factory,
                                     PsiType type,
                                     PsiModifierList modifiers,
                                     @Nullable Runnable resolvedInfo) {

    // type names
    element.setTypeName(PsiAdapter.getTypeClassName(type));
    element.setTypeQualifiedName(PsiAdapter.getTypeQualifiedClassName(type));
    element.setType(type.getCanonicalText());

    // arrays, collections and maps types
    if (PsiAdapter.isObjectArrayType(type)) {
      element.setObjectArray(true);
      element.setArray(true);

      // additional specify if the element is a string array
      if (PsiAdapter.isStringArrayType(type)) element.setStringArray(true);

    }
    else if (PsiAdapter.isPrimitiveArrayType(type)) {
      element.setPrimitiveArray(true);
      element.setArray(true);
    }
    // The types that need the resolve of the type and of its supertypes: the element computes them on the first read.
    element.setResolvedInfoLoader(() -> {
      if (PsiAdapter.isCollectionType(factory, type)) element.setCollection(true);
      if (PsiAdapter.isListType(factory, type)) element.setList(true);
      if (PsiAdapter.isSetType(factory, type)) element.setSet(true);
      if (PsiAdapter.isMapType(factory, type)) element.setMap(true);
      if (PsiAdapter.isObjectType(factory, type)) element.setObject(true);
      if (PsiAdapter.isStringType(factory, type)) element.setString(true);
      if (PsiAdapter.isNumericType(factory, type)) element.setNumeric(true);
      if (PsiAdapter.isDateType(factory, type)) element.setDate(true);
      if (PsiAdapter.isCalendarType(factory, type)) element.setCalendar(true);
      if (resolvedInfo != null) resolvedInfo.run();
    });

    // other types
    if (PsiAdapter.isPrimitiveType(type)) element.setPrimitive(true);
    if (PsiAdapter.isBooleanType(factory, type)) element.setBoolean(true);
    if (PsiTypes.voidType().equals(type)) element.setVoid(true);
    if (PsiTypes.longType().equals(type)) element.setLong(true);
    if (PsiTypes.floatType().equals(type)) element.setFloat(true);
    if (PsiTypes.doubleType().equals(type)) element.setDouble(true);
    if (PsiTypes.byteType().equals(type)) element.setByte(true);
    if (PsiTypes.charType().equals(type)) element.setChar(true);
    if (PsiTypes.shortType().equals(type)) element.setShort(true);
    element.setNestedArray(PsiAdapter.isNestedArray(type));
    // modifiers
    if (modifiers != null) {
      if (modifiers.hasModifierProperty(PsiModifier.STATIC)) element.setModifierStatic(true);
      if (modifiers.hasModifierProperty(PsiModifier.FINAL)) element.setModifierFinal(true);
      if (modifiers.hasModifierProperty(PsiModifier.PUBLIC)) {
        element.setModifierPublic(true);
      }
      else if (modifiers.hasModifierProperty(PsiModifier.PROTECTED)) {
        element.setModifierProtected(true);
      }
      else if (modifiers.hasModifierProperty(PsiModifier.PACKAGE_LOCAL)) {
        element.setModifierPackageLocal(true);
      }
      else if (modifiers.hasModifierProperty(PsiModifier.PRIVATE)) element.setModifierPrivate(true);
    }
  }
}