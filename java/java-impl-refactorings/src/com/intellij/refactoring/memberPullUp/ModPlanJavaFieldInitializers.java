// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.codeInsight.ChangeContextUtil;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiStatement;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.function.UnaryOperator;

/**
 * The constructor assignments of the moved fields of the Java pull up on ModPlan: a field that goes up takes the assignment of the
 * constructors of the source class with it, as {@link JavaPullUpHelper#moveFieldInitializations} does.
 * <p>
 * {@link #findInitializations} decides on the physical PSI, before the write, as if the members had already moved: a reference to a member
 * that leaves the source class counts as a reference to a member of the target class. {@link #writeInitializations} carries the decision
 * out on the copies of the edit. It resolves nothing, searches nothing and compares nothing, except what {@link ChangeContextUtil} does.
 * <p>
 * For example, the field {@code f} of {@code A} goes to {@code B}, which is in another file. The assignment goes to a new constructor of
 * {@code B}, and the constructor of {@code A} calls it:
 * <pre>{@code
 * class B {}
 * class A extends B {
 *   final String f;
 *   A() { f = ""; }
 * }
 * }</pre>
 * After:
 * <pre>{@code
 * class B {
 *   final String f;
 *   B() { f = ""; }
 * }
 * class A extends B {
 *   A() { super(); }
 * }
 * }</pre>
 */
final class ModPlanJavaFieldInitializers {
  /**
   * What the write puts into one constructor of the target class. The indexes point into the copies of the edit.
   *
   * @param targetConstructorIndex the target constructor; -1 if the target has none, and the write adds one
   * @param subConstructorIndexes  the source constructors that call the target constructor; each gets the change of its {@code super(...)}
   * @param fields                 the fields that move, in the order of the writes
   */
  record ConstructorInitialization(int targetConstructorIndex,
                                   @NotNull List<Integer> subConstructorIndexes,
                                   @NotNull List<FieldInitialization> fields) {
  }

  /**
   * The constructor assignment of one moved field.
   *
   * @param statementIndex           the top-level statement of the first sub constructor that assigns the field; the write copies it
   * @param usedParameterIndexes     the parameters of that constructor that the statement uses
   * @param statementToRemoveIndexes the statement in each sub constructor; the write deletes them
   */
  record FieldInitialization(int statementIndex,
                             @NotNull List<Integer> usedParameterIndexes,
                             @NotNull List<Integer> statementToRemoveIndexes) {
  }

  private ModPlanJavaFieldInitializers() {
  }

  /**
   * Decides, for each constructor of the target class, which assignments of the moved fields go into it.
   * <p>
   * For example, the field {@code f} of {@code A} goes to {@code B}, and {@code B} has two constructors:
   * <pre>{@code
   * public class A extends B {
   *   final String f;
   *   A() { f = ""; }
   *   A(int x) { super(x); f = ""; }
   * }
   * public class B {
   *   public B() {}
   *   public B(int x) {}
   * }
   * }</pre>
   * The result has two entries. {@code B()} gets {@code f = "";} from {@code A()}, and {@code B(int x)} gets it from {@code A(int x)}.
   * After {@link #writeInitializations}:
   * <pre>{@code
   * public class A extends B {
   *   A() { super(); }
   *   A(int x) { super(x); }
   * }
   * public class B {
   *   final String f;
   *   public B() { f = ""; }
   *   public B(int x) { f = ""; }
   * }
   * }</pre>
   *
   * @param infos      the members that move
   * @param addElement adds an element to the edit and returns its index among the copies
   * @return what the write has to do for each constructor of the target class; empty if no initializer moves
   */
  static @NotNull List<ConstructorInitialization> findInitializations(@NotNull PsiClass sourceClass,
                                                                      @NotNull PsiClass targetClass,
                                                                      @NotNull List<MemberInfo> infos,
                                                                      @NotNull ToIntFunction<PsiElement> addElement) {
    if (targetClass.isInterface()) return List.of();

    // The members that leave the source class: a reference to one of them counts as a reference to the target class. A super interface
    // and a method that becomes abstract stay, so a reference to them blocks the move of an assignment. For example:
    //   f = g;      // moves, if the field g moves too
    //   f = m();    // stays, if m() becomes abstract: its body stays in the source class
    LinkedHashSet<PsiField> movedFields = new LinkedHashSet<>();
    Set<PsiMember> membersLeavingSource = new HashSet<>();
    for (MemberInfo info : infos) {
      PsiMember member = info.getMember();
      if (member instanceof PsiField field) movedFields.add(field);
      boolean isSuperType = member instanceof PsiClass && info.getOverrides() != null;
      if (!isSuperType && !info.isToAbstract()) membersLeavingSource.add(member);
    }
    if (movedFields.isEmpty()) return List.of();

    // Each constructor of the target class gets its own decision, from the source constructors that call it. A target class with no
    // constructor has one entry, null: the write adds the constructor, as in "class B {}" -> "class B { public B() { f = ""; } }".
    PsiMethod[] targetConstructors = targetClass.getConstructors();
    List<PsiMethod> constructorsToFill = targetConstructors.length == 0
                                         ? Collections.singletonList(null)
                                         : Arrays.asList(targetConstructors);
    List<ConstructorInitialization> initializations = new ArrayList<>();
    for (PsiMethod targetConstructor : constructorsToFill) {
      ConstructorInitialization initialization =
        findInitialization(sourceClass, targetClass, targetConstructor, movedFields, membersLeavingSource, addElement);
      if (initialization != null) initializations.add(initialization);
    }
    return initializations;
  }

  /**
   * The steps for one target constructor: find the initializers with the code of legacy, drop the ones that cannot move, and describe the
   * writes.
   * <p>
   * For example, {@code f1}, {@code f2} and {@code f3} move to {@code B}, and {@code A()} assigns them. Each field gets its statement, and
   * {@code f2} and {@code f3} use the moved fields {@code f1} and {@code f2}:
   * <pre>{@code
   * A() {
   *   f1 = "";
   *   f2 = f1 + "x";
   *   f3 = f2 + "y";
   * }
   * }</pre>
   * If {@code f1} had an inline initializer instead, it would have no assignment to move. Then {@code f2} and {@code f3} would stay in
   * {@code A()}, as they use it.
   *
   * @return null if nothing moves into {@code targetConstructor}; for a target class with no constructor, the initialization that only
   * adds the constructor, as legacy does
   */
  private static @Nullable ConstructorInitialization findInitialization(@NotNull PsiClass sourceClass,
                                                                        @NotNull PsiClass targetClass,
                                                                        @Nullable PsiMethod targetConstructor,
                                                                        @NotNull Set<PsiField> movedFields,
                                                                        @NotNull Set<PsiMember> membersLeavingSource,
                                                                        @NotNull ToIntFunction<PsiElement> addElement) {
    // 1. The candidates: a field moves with its assignment only if all sub constructors assign it with the same statement.
    //    For example, f moves with no assignment, because the two constructors assign it in different ways:
    //      B(String fi, String foo) { if (fi == this.foo) { f = foo; } else { f = ""; } }
    //      B(String f) { this.f = f; }
    // 2. A statement that assigns two moved fields stays with the first field only, see removeFieldsOfSharedStatement.
    // 3. A field whose statement uses a member that stays in the source class does not move its statement. For example, f keeps
    //    "if (fi == this.foo) { f = foo; }" in B, because the statement uses the field foo, which stays.
    List<PsiMethod> subConstructors = findSubConstructors(sourceClass, targetClass, targetConstructor);
    Map<PsiField, JavaPullUpHelper.Initializer> initializers = JavaPullUpHelper.findInitializers(
      subConstructors, targetClass, movedFields, membersLeavingSource, UnaryOperator.identity());
    if (initializers.isEmpty()) return null;
    removeFieldsOfSharedStatement(initializers);
    JavaPullUpHelper.removeUnmovableInitializers(initializers);

    if (initializers.isEmpty()) {
      return targetConstructor == null ? new ConstructorInitialization(-1, List.of(), List.of()) : null;
    }
    return createInitialization(targetConstructor, subConstructors, initializers, addElement);
  }

  /**
   * The writes into one constructor, in the order of {@link #orderByUse}. After the example of {@link #findInitialization}, the assignments
   * go to {@code B()} as {@code f1}, {@code f2}, {@code f3}, and {@code A()} calls {@code super()}.
   *
   * @param targetConstructor null if the target has none, and the write adds one
   */
  private static @NotNull ConstructorInitialization createInitialization(@Nullable PsiMethod targetConstructor,
                                                                         @NotNull List<PsiMethod> subConstructors,
                                                                         @NotNull Map<PsiField, JavaPullUpHelper.Initializer> initializers,
                                                                         @NotNull ToIntFunction<PsiElement> addElement) {
    List<FieldInitialization> fields = new ArrayList<>();
    for (PsiField field : orderByUse(initializers)) {
      JavaPullUpHelper.Initializer initializer = initializers.get(field);
      fields.add(new FieldInitialization(addElement.applyAsInt(initializer.initializer),
                                         addElements(initializer.usedParameters, addElement),
                                         addElements(initializer.statementsToRemove, addElement)));
    }
    return new ConstructorInitialization(targetConstructor == null ? -1 : addElement.applyAsInt(targetConstructor),
                                         addElements(subConstructors, addElement),
                                         fields);
  }

  /**
   * A statement that assigns two moved fields moves once, with the first of them. Legacy moves it twice and fails to delete it twice, so
   * the second field gets no initializer of its own.
   * <p>
   * For example, {@code f} and {@code g} go from {@code Source} to {@code Base}, and one statement assigns both:
   * <pre>{@code
   * Source(boolean c) {
   *   if (c) { f = "1"; g = "2"; } else { f = "3"; g = "4"; }
   * }
   * }</pre>
   * The legacy code gives the {@code if} statement as the initializer of {@code f} and of {@code g}. This method keeps it for {@code f}
   * only, and removes {@code g} from the fields that {@code f} uses, so the order of the writes has no cycle. After:
   * <pre>{@code
   * Base(boolean c) {
   *   if (c) { f = "1"; g = "2"; } else { f = "3"; g = "4"; }
   * }
   * Source(boolean c) {
   *   super(c);
   * }
   * }</pre>
   */
  private static void removeFieldsOfSharedStatement(@NotNull Map<PsiField, JavaPullUpHelper.Initializer> initializers) {
    Map<PsiStatement, JavaPullUpHelper.Initializer> ownerOfStatement = new HashMap<>();
    initializers.entrySet().removeIf(entry -> {
      JavaPullUpHelper.Initializer initializer = entry.getValue();
      for (PsiStatement statement : initializer.statementsToRemove) {
        JavaPullUpHelper.Initializer owner = ownerOfStatement.get(statement);
        if (owner != null) {
          owner.movedFieldsUsed.remove(entry.getKey());
          return true;
        }
      }
      for (PsiStatement statement : initializer.statementsToRemove) {
        ownerOfStatement.put(statement, initializer);
      }
      return false;
    });
  }

  private static @NotNull List<Integer> addElements(@NotNull Iterable<? extends PsiElement> elements,
                                                    @NotNull ToIntFunction<PsiElement> addElement) {
    List<Integer> indexes = new ArrayList<>();
    for (PsiElement element : elements) {
      indexes.add(addElement.applyAsInt(element));
    }
    return indexes;
  }

  /**
   * @return the constructors of the source class that call {@code targetConstructor} (null: the one that is not written yet), in the order
   * of the file. Legacy gives them in a hash set, {@link JavaPullUpHelper#findSubConstructors}.
   */
  private static @NotNull List<PsiMethod> findSubConstructors(@NotNull PsiClass sourceClass,
                                                              @NotNull PsiClass targetClass,
                                                              @Nullable PsiMethod targetConstructor) {
    List<PsiMethod> ordered = new ArrayList<>(JavaPullUpHelper.findSubConstructors(sourceClass, targetClass, targetConstructor));
    ordered.sort(Comparator.comparingInt(PsiElement::getTextOffset));
    return ordered;
  }

  /**
   * The order of the writes: a field that uses another moved field goes after it, a field with a varargs parameter goes late, and a field
   * with fewer used fields goes early. The order has no cycle problem: a field that waits for a cycle goes first of the rest.
   */
  private static @NotNull List<PsiField> orderByUse(@NotNull Map<PsiField, JavaPullUpHelper.Initializer> initializers) {
    List<PsiField> remaining = new ArrayList<>(initializers.keySet());
    remaining.sort(Comparator.comparingInt((PsiField field) -> hasVarArgsParameter(initializers.get(field)) ? 1 : 0)
                     .thenComparingInt(field -> initializers.get(field).movedFieldsUsed.size()));
    List<PsiField> ordered = new ArrayList<>();
    while (!remaining.isEmpty()) {
      PsiField next = remaining.getFirst();
      for (PsiField field : remaining) {
        if (ContainerUtil.all(initializers.get(field).movedFieldsUsed, used -> used == field || ordered.contains(used))) {
          next = field;
          break;
        }
      }
      remaining.remove(next);
      ordered.add(next);
    }
    return ordered;
  }

  private static boolean hasVarArgsParameter(@NotNull JavaPullUpHelper.Initializer initializer) {
    return ContainerUtil.exists(initializer.usedParameters, PsiParameter::isVarArgs);
  }

  /**
   * The write of {@link #findInitializations}, after the members moved. A new constructor has the visibility of the target copy.
   *
   * @param copies the copies of the elements of the edit, in the order of their indexes
   */
  static void writeInitializations(@NotNull PsiClass targetCopy,
                                   @NotNull List<PsiElement> copies,
                                   @NotNull List<ConstructorInitialization> initializations) {
    for (ConstructorInitialization initialization : initializations) {
      PsiMethod constructor = initialization.targetConstructorIndex() >= 0
                              ? (PsiMethod)copies.get(initialization.targetConstructorIndex())
                              : JavaPullUpHelper.addConstructor(targetCopy);
      List<PsiMethod> subConstructors = ContainerUtil.map(initialization.subConstructorIndexes(), index -> (PsiMethod)copies.get(index));
      Set<PsiParameter> passedParameters = new HashSet<>();
      for (FieldInitialization field : initialization.fields()) {
        Set<PsiParameter> usedParameters = new LinkedHashSet<>();
        for (int index : field.usedParameterIndexes()) {
          usedParameters.add((PsiParameter)copies.get(index));
        }
        PsiStatement statement = (PsiStatement)copies.get(field.statementIndex());
        // The statement goes into another class, and often into another file. The encoded context keeps the targets of its references,
        // and writeInitializer binds them again there. For example, "f = new C();" moves from a.A, which imports c.C, so b.B gets
        // "import c.C;" (the test moveInitializerWithClassOfOtherPackage).
        PsiStatement statementCopy = JavaPullUpHelper.copyWithEncodedContext(statement);
        List<PsiElement> statementsToRemove = ContainerUtil.map(field.statementToRemoveIndexes(), copies::get);
        JavaPullUpHelper.writeInitializer(constructor, subConstructors, usedParameters, passedParameters, statementCopy, statementsToRemove);
      }
    }
  }
}
