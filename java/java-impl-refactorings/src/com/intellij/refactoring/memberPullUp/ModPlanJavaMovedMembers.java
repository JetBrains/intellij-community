// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassInitializer;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.TypeConversionUtil;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * The members that the listeners of the Java pull up hear about after the write, as {@link PullUpProcessor} tells them: the moved member,
 * found again in the target class. The write runs on copies, so no physical member is left to tell about. {@link #createKeys} describes
 * each member before the write, and {@link #findMembers} finds it after the write.
 * <p>
 * For example, the method {@code void foo(List<String> list)} of {@code A} goes to {@code B}. Its key is the kind, the name {@code foo} and
 * the erased parameter types {@code [java.util.List]}. After the write, {@code findMembers(B, keys)} gives the method {@code foo} of
 * {@code B} with that parameter list.
 */
final class ModPlanJavaMovedMembers {
  /** A member, described by what it keeps through the write: the kind, the name and the parameter types. */
  record Key(@NotNull Class<? extends PsiMember> kind, @Nullable String name, @NotNull List<String> parameterTypes) {
  }

  private ModPlanJavaMovedMembers() {
  }

  /**
   * A super interface only joins the reference list, and a method that takes the place of an abstract method of the target class is no
   * moved member, so neither is told about.
   *
   * @return the keys of the members that the processor tells the listeners about
   */
  static @NotNull List<Key> createKeys(@NotNull List<MemberInfo> infos, @NotNull PsiClass sourceClass, @NotNull PsiClass targetClass) {
    PsiSubstitutor substitutor = RefactoringUtil.createSuperClassDownUpSubstitutor(sourceClass.getProject(), sourceClass, targetClass);
    List<Key> keys = new ArrayList<>();
    for (MemberInfo info : infos) {
      PsiMember member = info.getMember();
      if (member instanceof PsiClass aClass) {
        if (!Boolean.FALSE.equals(info.getOverrides())) keys.add(new Key(PsiClass.class, aClass.getName(), List.of()));
      }
      else if (member instanceof PsiMethod method) {
        // A method whose signature matches an abstract method of the target class fills that method, as legacy does, and is not told
        // about. For example, B has "abstract String get();", and A.get() goes up: it takes the place of B.get().
        if (!targetClass.isInterface() && !info.isToAbstract()) {
          PsiMethod targetMethod =
            MethodSignatureUtil.findMethodBySuperSignature(targetClass, method.getSignature(substitutor), false);
          if (targetMethod != null && targetMethod.hasModifierProperty(PsiModifier.ABSTRACT)) continue;
        }
        keys.add(new Key(PsiMethod.class, method.getName(), getErasedParameterTypes(method)));
      }
      else if (member instanceof PsiField field) {
        keys.add(new Key(PsiField.class, field.getName(), List.of()));
      }
      else if (member instanceof PsiClassInitializer initializer) {
        keys.add(new Key(PsiClassInitializer.class, removeWhiteSpace(initializer.getText()), List.of()));
      }
    }
    return keys;
  }

  /** @return the members of {@code targetClass} that {@code keys} describe, after the write; the members that are not found are left out */
  static @NotNull List<PsiMember> findMembers(@Nullable PsiClass targetClass, @NotNull List<Key> keys) {
    List<PsiMember> members = new ArrayList<>();
    if (targetClass == null) return members;
    for (Key key : keys) {
      PsiMember member = findMember(targetClass, key);
      if (member != null) members.add(member);
    }
    return members;
  }

  private static @Nullable PsiMember findMember(@NotNull PsiClass targetClass, @NotNull Key key) {
    if (key.kind() == PsiClass.class) return targetClass.findInnerClassByName(key.name(), false);
    if (key.kind() == PsiField.class) return targetClass.findFieldByName(key.name(), false);
    if (key.kind() == PsiClassInitializer.class) {
      for (PsiClassInitializer initializer : targetClass.getInitializers()) {
        if (removeWhiteSpace(initializer.getText()).equals(key.name())) return initializer;
      }
      return null;
    }
    // A method: first the name and the count of the parameters, then the erased parameter types. The write can change a parameter type,
    // for example by the substitution of a type parameter of the source class. Then no candidate has the same erased types, and the
    // first candidate with the same count is the moved method:
    //   void foo(List<String> list), void foo(int i)    // the key foo [java.util.List] finds the first one
    //   void foo(T t)                                   // the key foo [java.lang.Object] finds it, as the only foo with one parameter
    List<PsiMethod> candidates = new ArrayList<>();
    for (PsiMethod method : targetClass.findMethodsByName(key.name(), false)) {
      if (method.getParameterList().getParametersCount() == key.parameterTypes().size()) candidates.add(method);
    }
    for (PsiMethod candidate : candidates) {
      if (key.parameterTypes().equals(getErasedParameterTypes(candidate))) return candidate;
    }
    return candidates.isEmpty() ? null : candidates.getFirst();
  }

  /** The write formats the initializer again, so the text of the initializer is compared with no white space. */
  private static @NotNull String removeWhiteSpace(@NotNull String text) {
    return text.replaceAll("\\s+", "");
  }

  private static @NotNull List<String> getErasedParameterTypes(@NotNull PsiMethod method) {
    List<String> types = new ArrayList<>();
    for (PsiParameter parameter : method.getParameterList().getParameters()) {
      types.add(TypeConversionUtil.erasure(parameter.getType()).getCanonicalText());
    }
    return types;
  }
}
