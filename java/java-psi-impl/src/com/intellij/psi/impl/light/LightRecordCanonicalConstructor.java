// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.light;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.impl.ElementPresentationUtil;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.MethodSignature;
import com.intellij.psi.util.MethodSignatureBackedByPsiMethod;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.ui.IconManager;
import com.intellij.ui.PlatformIcons;
import com.intellij.ui.icons.RowIcon;
import com.intellij.util.BitUtil;
import com.intellij.util.VisibilityIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.Objects;

public class LightRecordCanonicalConstructor extends LightMethod implements SyntheticElement {
  public LightRecordCanonicalConstructor(@NotNull PsiMethod method,
                                         @NotNull PsiClass containingClass) {
    super(method.getManager(), method, containingClass);
  }

  @Override
  public PsiElement getParent() {
    return getContainingClass();
  }

  @Override
  public PsiIdentifier getNameIdentifier() {
    return getContainingClass().getNameIdentifier();
  }

  @Override
  public int getTextOffset() {
    return getNavigationElement().getTextOffset();
  }

  @Override
  public @NotNull PsiElement getNavigationElement() {
    return getContainingClass();
  }

  @Override
  public PsiFile getContainingFile() {
    PsiClass containingClass = getContainingClass();
    return containingClass.getContainingFile();
  }

  @Override
  public Icon getElementIcon(final int flags) {
    final RowIcon baseIcon =
      IconManager.getInstance().createLayeredIcon(this, IconManager.getInstance().getPlatformIcon(PlatformIcons.Method), ElementPresentationUtil.getFlags(this, false));
    if (BitUtil.isSet(flags, ICON_FLAG_VISIBILITY)) {
      VisibilityIcons.setVisibilityIcon(getContainingClass().getModifierList(), baseIcon);
    }
    return baseIcon;
  }

  @Override
  public @NotNull PsiParameterList getParameterList() {
    PsiParameterList parameterList = super.getParameterList();
    return new LightParameterListWrapper(parameterList, this.mySubstitutor) {
      @Override
      public PsiElement getParent() {
        return LightRecordCanonicalConstructor.this;
      }

      @Override
      public PsiFile getContainingFile() {
        return getParent().getContainingFile();
      }

      @Override
      public PsiParameter @NotNull [] getParameters() {
        PsiParameter[] prototypes = super.getParameters();
        PsiParameter[] parameters = new PsiParameter[prototypes.length];
        for (int i = 0; i < prototypes.length; i++) {
          parameters[i] = new LightRecordConstructorParameter(prototypes[i], this, mySubstitutor, i);
        }
        return parameters;
      }
    };
  }

  /**
   * Builds the signature from the parameters of this constructor, which take their types from the record components.
   */
  @Override
  public @NotNull MethodSignature getSignature(@NotNull PsiSubstitutor substitutor) {
    if (substitutor == PsiSubstitutor.EMPTY) {
      return CachedValuesManager.getCachedValue(this, () -> {
        MethodSignature signature = MethodSignatureBackedByPsiMethod.create(this, PsiSubstitutor.EMPTY);
        return CachedValueProvider.Result.create(signature, PsiModificationTracker.MODIFICATION_COUNT);
      });
    }
    return MethodSignatureBackedByPsiMethod.create(this, substitutor);
  }

  @Override
  public @NotNull PsiElement findSameElementInCopy(@NotNull PsiFile copy) {
    PsiClass copyClass = PsiTreeUtil.findSameElementInCopy(myContainingClass, copy);
    return Objects.requireNonNull(JavaPsiRecordUtil.findCanonicalConstructor(copyClass));
  }

  public static class LightRecordConstructorParameter extends LightParameterWrapper {
    private final @NotNull LightParameterListWrapper myWrapper;
    private final @NotNull PsiSubstitutor mySubstitutor;
    private final int myIndex;

    private LightRecordConstructorParameter(@NotNull PsiParameter p,
                                            @NotNull LightParameterListWrapper wrapper,
                                            @NotNull PsiSubstitutor substitutor,
                                            int index) {
      super(p, substitutor);
      myWrapper = wrapper;
      mySubstitutor = substitutor;
      myIndex = index;
    }

    @Override
    public @NotNull PsiType getType() {
      PsiRecordComponent recordComponent = getRecordComponent();
      if (recordComponent == null) return super.getType();
      return mySubstitutor.substitute(recordComponent.getType());
    }

    @Override
    public @NotNull PsiElement getDeclarationScope() {
      return myWrapper.getParent();
    }

    public @Nullable PsiRecordComponent getRecordComponent() {
      PsiClass psiClass = PsiTreeUtil.getParentOfType(this, PsiClass.class);
      if (psiClass == null) return null;
      PsiRecordComponent[] recordComponents = psiClass.getRecordComponents();
      if (myIndex >= recordComponents.length) return null;
      PsiRecordComponent recordComponent = recordComponents[myIndex];
      return Objects.equals(recordComponent.getName(), getName()) ? recordComponent : null;
    }

    @Override
    public @Nullable PsiModifierList getModifierList() {
      PsiRecordComponent recordComponent = getRecordComponent();
      if (recordComponent == null) return super.getModifierList();

      return new LightRecordComponentModifierList(this, getPrototype(), recordComponent);
    }

    @Override
    public @NotNull PsiElement getNavigationElement() {
      PsiRecordComponent recordComponent = getRecordComponent();
      if (recordComponent != null) return recordComponent;
      return super.getNavigationElement();
    }

    @Override
    public PsiElement getParent() {
      return myWrapper;
    }

    @Override
    public @Nullable Icon getIcon(int flags) {
      return getPrototype().getIcon(flags);
    }

    @Override
    public PsiFile getContainingFile() {
      return getParent().getContainingFile();
    }

    @Override
    public @NotNull PsiElement findSameElementInCopy(@NotNull PsiFile copy) {
      PsiParameterList parameterList = (PsiParameterList)getParent();
      int index = parameterList.getParameterIndex(this);
      PsiClass recordClass = PsiTreeUtil.getParentOfType(this, PsiClass.class);
      PsiClass copyClass = PsiTreeUtil.findSameElementInCopy(recordClass, copy);
      assert copyClass != null;
      PsiMethod copyConstructor = JavaPsiRecordUtil.findCanonicalConstructor(copyClass);
      assert copyConstructor != null;
      PsiParameter copyParameter = copyConstructor.getParameterList().getParameter(index);
      assert copyParameter != null;
      return copyParameter;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (o == null || getClass() != o.getClass()) return false;

      LightRecordConstructorParameter parameter = (LightRecordConstructorParameter)o;

      return getPrototype().equals(parameter.getPrototype());
    }

    @Override
    public int hashCode() {
      return getPrototype().hashCode();
    }

    @Override
    public String toString() {
      return "LightRecordConstructorParameter(" + super.toString() + ")";
    }
  }

  @Override
  public String toString() {
    return "LightRecordCanonicalConstructor(" + super.toString() + ")";
  }
}
