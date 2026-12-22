// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.lang.Language;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.model.SymbolPointer;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiReferenceList;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPointersKt;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.impl.light.LightRecordMethod;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.util.JavaPsiRecordUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions;
import com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.move.moveClassesOrPackages.ModPlanJavaMoveUtil;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.RefactoringHierarchyUtil;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The pull up of the members of a Java or Groovy class on the ModPlan engine. It runs the legacy helper of the language of each member on
 * the copies of one {@link ModPlanEdit.Update}, as {@link PullUpProcessor} runs it on the physical elements: the same steps in the same
 * order. A language joins when the {@link PullUpHelperFactory#isModPlanSupported factory} of its helper says so. The handler of Groovy is
 * the Java one, so the question, the conflicts and the entry of the flow are the Java ones for a Groovy class too.
 * <p>
 * <b>What it decides before the write, on the physical PSI:</b> the target class, the members, the conflicts of
 * {@link PullUpConflictsUtil}, the usages of the static members, the overriding methods that lose {@code @Override}, and the members that
 * the listeners hear about after the write. The edit only carries the decision out.
 * <p>
 * For example, the static method {@code foo} of {@code A} goes to the interface {@code B} that {@code A} implements. The file of {@code C}
 * is not the file of {@code A} or of {@code B}, and the usage {@code A.foo()} in it gets the qualifier {@code B}:
 * <pre>{@code
 * interface B {}
 * class A implements B {
 *   public static void foo() {}
 * }
 * class C { void test() { A.foo(); } }
 * }</pre>
 * After:
 * <pre>{@code
 * interface B {
 *   static void foo() {}
 * }
 * class A implements B {}
 * class C { void test() { B.foo(); } }
 * }</pre>
 * <p>
 * <b>Differences from legacy</b> (the ones of every provider are in {@link ModPlanPullUpProvider}):
 * <ul>
 *   <li>A Kotlin target class is refused as not supported. Legacy fails for it: the Java helper needs a JVM element factory of the
 *   language of the target class, and the Kotlin plugin registers none.</li>
 *   <li>Only physical, writable overriders lose {@code @Override}. Legacy also gives a method of a library class.</li>
 *   <li>The sub constructors come in the order of the file. Legacy keeps a hash set, so the order of the added parameters changes.</li>
 *   <li>A statement that assigns two moved fields moves once, with the first field. For example, {@code if (c) { f = "1"; g = "2"; }}.
 *   Legacy moves the statement once for each field, and it fails when it deletes the statement the second time.</li>
 *   <li>Duplicates: no match that changes the parameters, or the return type of an overridden method. Legacy runs Change Signature.</li>
 *   <li>Duplicates: one command for the whole pull up. Legacy makes one command, with its own undo, for each moved method.</li>
 *   <li>Duplicates: the check of the static context runs in the edit, so a match that the question offered can stay.</li>
 *   <li>Duplicates: in a unit test only the answered duplicates are replaced. Legacy replaces all of them with no question.</li>
 *   <li>The flow: the conflicts and the read-only check come after the dialog closes. A cancel of the conflicts asks again, from the
 *   members at the caret.</li>
 *   <li>The fallback form omits a member that no target class can take. The legacy dialog shows it as disabled.</li>
 *   <li>The fallback form starts with the nearest base class. The legacy dialog prefers the target class of an earlier pull up.</li>
 *   <li>The quick fix {@code PullAsAbstractUpFix} shows the conflicts. It makes no refactoring event, no {@code memberMoved} and no
 *   local history label. Several base classes give the popup of a command, not the target navigator.</li>
 * </ul>
 */
final class ModPlanJavaPullUpProvider implements ModPlanPullUpProvider {
  @Override
  public boolean isOwner(@NotNull SymbolPointer sourceClass) {
    return sourceClass.element() instanceof PsiClass aClass &&
           !(aClass instanceof PsiTypeParameter) &&
           aClass.isPhysical() &&
           isModPlanSupported(aClass.getLanguage());
  }

  /** @return whether the pull up helper of the language says that it runs on copies, see {@link PullUpHelperFactory#isModPlanSupported} */
  private static boolean isModPlanSupported(@NotNull Language language) {
    PullUpHelperFactory factory = PullUpHelper.INSTANCE.forLanguage(language);
    return factory != null && factory.isModPlanSupported();
  }

  @Override
  public boolean hasTargetClass(@NotNull SymbolPointer sourceClass) {
    return sourceClass.element() instanceof PsiClass aClass && !RefactoringHierarchyUtil.createBasesList(aClass, false, true).isEmpty();
  }

  /**
   * Asks the target class and the members in the dialog of the legacy flow, see {@link JavaPullUpQuestion}. The options of the request
   * answer the question: then the engine does not ask it.
   */
  @Override
  public @NotNull ModPlanChain<Preparation> prepare(@NotNull ModPlanChainBuilder chainBuilder, @NotNull SymbolPointer sourceClass) {
    if (!(sourceClass.element() instanceof PsiClass aClass)) {
      return chainBuilder.passValue(Preparation.refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE));
    }
    return chainBuilder.ask(new JavaPullUpQuestion(aClass), answeredBuilder -> askDuplicates(answeredBuilder, sourceClass));
  }

  /**
   * The one search for the duplicates of the moved methods, after the main answer, see {@link ModPlanJavaDuplicates}. It runs only if
   * {@link ModPlanJavaPullUpOptions#FIND_DUPLICATES} is on. It asks {@link ModPlanJavaDuplicates.Question} only if the search finds a
   * duplicate. The preparation holds the duplicates that the user chose, so {@link #analyze} searches no more.
   */
  private static @NotNull ModPlanChain<Preparation> askDuplicates(@NotNull ModPlanChainBuilder chainBuilder,
                                                                  @NotNull SymbolPointer sourceClass) {
    ModPlanOptionValues optionValues = chainBuilder.getRequest().optionValues();
    if (!optionValues.get(ModPlanJavaPullUpOptions.FIND_DUPLICATES) || !(sourceClass.element() instanceof PsiClass aClass)) {
      return chainBuilder.passValue(Preparation.READY);
    }
    PsiClass targetClass = findTargetClass(aClass, optionValues.get(ModPlanPullUpOptions.TARGET_CLASS));
    if (targetClass == null) return chainBuilder.passValue(Preparation.READY);
    List<Duplicate> found = ModPlanJavaDuplicates.findDuplicates(targetClass, findMemberInfos(aClass, optionValues));
    if (found.isEmpty()) return chainBuilder.passValue(Preparation.READY);
    return chainBuilder.ask(new ModPlanJavaDuplicates.Question(found), answeredBuilder -> answeredBuilder.passValue(
      Preparation.ready(ModPlanJavaDuplicates.findChosen(found, answeredBuilder.getRequest().optionValues()))));
  }

  @Override
  public @NotNull Analysis analyze(@NotNull SymbolPointer sourceClassPointer,
                                   @NotNull ModPlanRequest request,
                                   @NotNull Preparation.Ready ready) {
    if (!(sourceClassPointer.element() instanceof PsiClass sourceClass)) {
      return Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
    }
    ModPlanOptionValues optionValues = request.optionValues();
    PsiClass targetClass = findTargetClass(sourceClass, optionValues.get(ModPlanPullUpOptions.TARGET_CLASS));
    if (targetClass == null) return Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
    if (!isModPlanSupported(targetClass.getLanguage())) {
      return Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED);
    }
    List<MemberInfo> memberInfos = findMemberInfos(sourceClass, optionValues);
    if (memberInfos.isEmpty()) return Analysis.createRefusal(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
    MemberInfo[] infos = memberInfos.toArray(new MemberInfo[0]);
    ModPlanJavaPullUpOptions.DocCommentChoice docCommentChoice = optionValues.get(ModPlanJavaPullUpOptions.DOC_COMMENT_POLICY);

    // The analysis collects every physical element that the write changes into one list, and the write gets their copies by index.
    // For example, the field f goes from B to A:
    //   public class A {}
    //   class B extends A {
    //     final String f;
    //     final String foo;
    //     B(String fi, String foo) {
    //       this.foo = foo;
    //       if (fi == foo) { f = foo; } else { f = ""; }
    //     }
    //   }
    // The list is:
    //   0: class B, the source class
    //   1: class A, the target class
    //   2: the field f
    //   3: the if statement, which moves to a new constructor of A
    //   4 and 5: the parameters fi and foo, which the new constructor gets
    //   6: the constructor of B, which gets the call super(fi, foo)
    // The decisions below hold only these indexes, so the edit has no live PSI of the analysis.
    List<PsiElement> editedElements = new ArrayList<>();
    int sourceIndex = addElement(editedElements, sourceClass);
    int targetIndex = addElement(editedElements, targetClass);
    List<MemberWrite> memberWrites = new ArrayList<>();
    for (MemberInfo info : infos) {
      memberWrites.add(createMemberWrite(info, sourceClass, targetClass, editedElements));
    }

    // The legacy processor lets the helper of the target class move the initializers. The helper of Groovy moves none.
    // For example, in the case above the field f moves with its assignment, and the target class gets a constructor. After:
    //   public class A {
    //     final String f;
    //     public A(String fi, String foo) {
    //       if (fi == foo) { f = foo; } else { f = ""; }
    //     }
    //   }
    //   class B extends A {
    //     final String foo;
    //     B(String fi, String foo) {
    //       super(fi, foo);
    //       this.foo = foo;
    //     }
    //   }
    List<ModPlanJavaFieldInitializers.ConstructorInitialization> initializations = targetClass.getLanguage().is(JavaLanguage.INSTANCE)
      ? ModPlanJavaFieldInitializers.findInitializations(sourceClass, targetClass, memberInfos,
                                                         element -> addElement(editedElements, element))
      : List.of();
    // A moved final field loses final if the source class keeps one of its assignments, see JavaPullUpHelper#shouldRemoveFinal.
    // A package-private moved field becomes protected if the source class in another package still uses it, see shouldBeProtected.
    // For example, "f = p;" and "f = q + i;" stay in the two constructors of a.A, so b.B gets "protected String f;".
    // The moved members and the moved statements leave the source class, so their references do not count. A method that moves as
    // abstract keeps its body in the source class, so its references count: "int foo() { return f; }" keeps f used in a.A.
    Set<PsiElement> leavingElements = new HashSet<>(ContainerUtil.map(ContainerUtil.filter(memberInfos, info -> !info.isToAbstract()),
                                                                      MemberInfo::getMember));
    for (ModPlanJavaFieldInitializers.ConstructorInitialization initialization : initializations) {
      for (ModPlanJavaFieldInitializers.FieldInitialization field : initialization.fields()) {
        for (int index : field.statementToRemoveIndexes()) {
          leavingElements.add(editedElements.get(index));
        }
      }
    }
    List<String> fieldsLosingFinal = new ArrayList<>();
    List<String> fieldsBecomingProtected = new ArrayList<>();
    for (MemberInfo info : memberInfos) {
      if (!targetClass.getLanguage().is(JavaLanguage.INSTANCE) || !(info.getMember() instanceof PsiField field)) continue;
      List<PsiElement> references = JavaPullUpHelper.findReferencesInSourceClass(field, sourceClass, leavingElements);
      if (JavaPullUpHelper.shouldRemoveFinal(field, references)) fieldsLosingFinal.add(field.getName());
      if (JavaPullUpHelper.shouldBeProtected(field, sourceClass, targetClass, references)) {
        fieldsBecomingProtected.add(field.getName());
      }
    }

    // The usages of the moved static members: the preview lists each of them, and the edit updates only the ones that the user did not
    // exclude. For example, the static method bar goes from Source to Base:
    //   class First { void m() { Source.bar(); } }     ->  Base.bar()
    //   class Second { void m() { Source.bar(); } }    ->  stays, because the user excluded it in the preview
    List<SmartPsiFileRange> usagePlaces = new ArrayList<>();
    List<Integer> usageIndexes = new ArrayList<>();
    for (UsageInfo usage : new PullUpProcessor(sourceClass, targetClass, infos, docCommentChoice.toPolicy()).findUsages()) {
      PsiElement usageElement = usage.getElement();
      SmartPsiFileRange place = usageElement == null ? null : SmartPointersKt.createSmartFileRange(usageElement, usage.getRangeInElement());
      if (place == null) continue;
      usagePlaces.add(place);
      if (!ModPlanRefactoring.isExcluded(request, place)) usageIndexes.add(addElement(editedElements, usageElement));
    }

    List<ModPlanJavaDuplicates.DuplicateWrite> duplicateWrites = createDuplicateWrites(ready.duplicates(), memberInfos, editedElements);

    WritePlan writePlan =
      new WritePlan(sourceIndex, targetIndex, memberWrites, initializations, fieldsLosingFinal, fieldsBecomingProtected, usageIndexes,
                    duplicateWrites, docCommentChoice);
    // The engine finds the copies of all elements before the first write, as PsiTreeUtil.findSameElementInCopy does. A lookup by
    // findSameElementInCopy inside the write would fail: it follows the path in the tree, and moveMembersToBase changes the copies before
    // the initializers, the usages and the duplicates need theirs.
    ModPlanEdit edit = ModPlanEdit.update(editedElements, copies -> pullUpOnCopies(copies, writePlan));
    // The listeners hear about the moved members after the write. A member of the source class is gone then, so the analysis keeps a
    // key of each member, and the lookup finds the member in the target class after the write.
    SmartPsiElementPointer<PsiClass> targetPointer = SmartPointerManager.createPointer(targetClass);
    List<ModPlanJavaMovedMembers.Key> movedMemberKeys = ModPlanJavaMovedMembers.createKeys(memberInfos, sourceClass, targetClass);
    ModPlanConflicts conflicts = ModPlanJavaMoveUtil.conflictsOf(JavaPullUpHandler.findConflicts(
      infos, sourceClass, targetClass, method -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(infos), method)));
    return new Analysis(new ModPlanAnalysisResult.Found(List.of(edit), conflicts),
                        usagePlaces,
                        new WriteEvents(targetClass,
                                        sourceClass,
                                        ContainerUtil.map(memberInfos, MemberInfo::getMember),
                                        () -> ModPlanJavaMovedMembers.findMembers(targetPointer.getElement(), movedMemberKeys)));
  }

  /**
   * The chosen duplicates as places in the edit. A duplicate whose method is no moved member, or whose place is gone, is dropped.
   */
  private static @NotNull List<ModPlanJavaDuplicates.DuplicateWrite> createDuplicateWrites(@NotNull List<Duplicate> duplicates,
                                                                                         @NotNull List<MemberInfo> memberInfos,
                                                                                         @NotNull List<PsiElement> editedElements) {
    List<ModPlanJavaDuplicates.DuplicateWrite> duplicateWrites = new ArrayList<>();
    for (Duplicate duplicate : duplicates) {
      int memberWriteIndex = -1;
      for (int i = 0; i < memberInfos.size(); i++) {
        if (duplicate.memberKey().equals(ModPlanJavaPullUpOptions.createMemberInfoKey(memberInfos.get(i)))) memberWriteIndex = i;
      }
      PsiElement start = duplicate.start().getElement();
      PsiElement end = duplicate.end().getElement();
      if (memberWriteIndex < 0 || start == null || end == null) continue;
      duplicateWrites.add(new ModPlanJavaDuplicates.DuplicateWrite(
        memberWriteIndex, addElement(editedElements, start), addElement(editedElements, end), duplicate.changedReturnType()));
    }
    return duplicateWrites;
  }

  /**
   * For example, a local class has no qualified name, so the answer names it by its key:
   * <pre>{@code
   * class Outer { void m() { class Base {} class Source extends Base { void foo() {} } } }
   * // target: "Base /src/Outer.java:1:32", the key of the local class Base
   * }</pre>
   *
   * @param target the qualified name of the target class, or its key if it has no qualified name, such as a local class
   * @return the base class of {@code sourceClass} that the dialog lists and that {@code target} names; null if there is none
   */
  private static @Nullable PsiClass findTargetClass(@NotNull PsiClass sourceClass, @NotNull String target) {
    if (target.isEmpty()) return null;
    for (PsiClass base : RefactoringHierarchyUtil.createBasesList(sourceClass, false, true)) {
      if (target.equals(base.getQualifiedName()) || target.equals(ModPlanPullUpOptions.createMemberKey(base))) return base;
    }
    return null;
  }

  /**
   * @return the members of the keys of {@link ModPlanPullUpOptions#MEMBERS}, in the order of the keys, as the dialog gives them to the
   * processor: checked, and to abstract if {@link ModPlanPullUpOptions#ABSTRACT_MEMBERS} names them; no member if a key names none
   */
  private static @NotNull List<MemberInfo> findMemberInfos(@NotNull PsiClass sourceClass, @NotNull ModPlanOptionValues optionValues) {
    Map<String, MemberInfo> candidatesByKey = new HashMap<>();
    for (MemberInfo candidate : JavaPullUpHandler.createMemberInfoStorage(sourceClass).getClassMemberInfos(sourceClass)) {
      String key = ModPlanJavaPullUpOptions.createMemberInfoKey(candidate);
      if (key != null) candidatesByKey.put(key, candidate);
    }
    Set<String> abstractKeys = optionValues.chosenKeys(ModPlanPullUpOptions.ABSTRACT_MEMBERS);
    List<MemberInfo> chosen = new ArrayList<>();
    for (String key : optionValues.chosenKeys(ModPlanPullUpOptions.MEMBERS)) {
      MemberInfo info = candidatesByKey.get(key);
      if (info == null) return List.of();
      info.setChecked(true);
      // The dialog makes the implicit accessor of a record abstract, see PullUpDialog.MyMemberInfoModel#isAbstractWhenDisabled.
      info.setToAbstract(abstractKeys.contains(key) || info.getMember() instanceof LightRecordMethod);
      chosen.add(info);
    }
    return chosen;
  }

  /**
   * Records what the write needs for one chosen member, as indexes into the copies of the edit. The write builds the legacy
   * {@link MemberInfo} again from them, on the copies.
   * <ul>
   *   <li>A field or a method: the index of the member. The write moves its copy.</li>
   *   <li>The implicit accessor of a record component: the index of the component, because a light method has no copy. The write
   *   finds the accessor of the copy of the component.</li>
   *   <li>A super interface: a pointer to the interface, and the index of the reference list of the source class that names it. The
   *   interface itself does not change, and it is often in another file, so the edit has no copy of it. The write removes the entry from
   *   the copy of the list, and the target class gets a reference to the interface.</li>
   *   <li>Each member: the indexes of the overriding methods that lose {@code @Override}, see {@link #findOverridersWithOverride}.</li>
   * </ul>
   * For example, {@code foo} and {@code I<String>} go up from {@code Test} to {@code Base}:
   * <pre>{@code
   * class Base {}
   * class Test extends Base implements I<String> { void foo() {} }
   * }</pre>
   * The write of {@code foo} holds the index of {@code foo}. The write of {@code I<String>} holds a pointer to {@code I} and the index of
   * {@code implements I<String>}. After:
   * <pre>{@code
   * class Base implements I<String> { void foo() {} }
   * class Test extends Base {}
   * }</pre>
   */
  private static @NotNull MemberWrite createMemberWrite(@NotNull MemberInfo info,
                                                        @NotNull PsiClass sourceClass,
                                                        @NotNull PsiClass targetClass,
                                                        @NotNull List<PsiElement> editedElements) {
    PsiMember member = info.getMember();
    boolean isSuperType = member instanceof PsiClass && info.getOverrides() != null;
    PsiReferenceList referenceList = info.getSourceReferenceList();
    PsiElement editedMember = member instanceof LightRecordMethod accessor ? accessor.getRecordComponent() : member;
    int memberIndex = isSuperType ? -1 : addElement(editedElements, editedMember);
    SmartPsiElementPointer<PsiMember> physicalMember = isSuperType ? SmartPointerManager.createPointer(member) : null;
    int referenceListIndex = referenceList == null ? -1 : addElement(editedElements, referenceList);
    List<Integer> overriderIndexes = new ArrayList<>();
    for (PsiMethod overrider : findOverridersWithOverride(info, sourceClass, targetClass)) {
      overriderIndexes.add(addElement(editedElements, overrider));
    }
    return new MemberWrite(memberIndex, physicalMember, referenceListIndex, isSuperType, info.isToAbstract(), overriderIndexes);
  }

  /**
   * The overriding methods that lose {@code @Override}, see {@link JavaPullUpHelper#shouldDeleteOverrideOfOverriders}. It is the search
   * that {@link JavaPullUpHelper#findOverridingMethods} makes during the write. A search finds physical methods, so the analysis makes
   * it, and the edit gets the copies.
   * <p>
   * For example, Java 5 allows no {@code @Override} on a method that implements an interface method.
   * The abstract method {@code get} of {@code Base} goes to the interface {@code Int}, so {@code Impl.get} loses its annotation:
   * <pre>{@code
   * abstract class Base implements Int { public abstract String get(); }
   * class Impl extends Base { @Override public String get() { return "239"; } }   // after: no @Override
   * }</pre>
   */
  private static @NotNull List<PsiMethod> findOverridersWithOverride(@NotNull MemberInfo info,
                                                                     @NotNull PsiClass sourceClass,
                                                                     @NotNull PsiClass targetClass) {
    if (!(info.getMember() instanceof PsiMethod method) ||
        !method.getLanguage().is(JavaLanguage.INSTANCE) ||
        !JavaPullUpHelper.shouldDeleteOverrideOfOverriders(method, info, sourceClass, targetClass)) {
      return List.of();
    }
    List<PsiMethod> overriders = new ArrayList<>();
    for (PsiMethod overrider : OverridingMethodsSearch.search(method).findAll()) {
      if (overrider.isPhysical() && overrider.isWritable()) overriders.add(overrider);
    }
    return overriders;
  }

  /**
   * The write: the steps of {@link PullUpProcessor#moveMembersToBase}, the constructor assignments of the moved fields
   * ({@link ModPlanJavaFieldInitializers}) and {@code updateUsage} on the copies. It captures only indexes, pointers and values.
   */
  private static void pullUpOnCopies(@NotNull List<PsiElement> copies, @NotNull WritePlan writePlan) {
    PsiClass sourceCopy = (PsiClass)copies.get(writePlan.sourceIndex());
    PsiClass targetCopy = (PsiClass)copies.get(writePlan.targetIndex());
    List<MemberInfo> infoCopies = new ArrayList<>();
    Map<PsiMethod, List<PsiMethod>> overriders = new IdentityHashMap<>();
    // The write builds the member infos of the legacy processor again, from the indexes of createMemberWrite. The example of
    // createMemberWrite: foo and I<String> go up from "class Test extends Base implements I<String> { void foo() {} }".
    // memberWriteIndex is the place of the write in the plan. The duplicates of a method name it by this place.
    int memberWriteIndex = -1;
    for (MemberWrite write : writePlan.memberWrites()) {
      memberWriteIndex++;
      // The member: for foo, its copy in the copy of Test. For I<String>, the physical interface I, which the write does not change.
      SmartPsiElementPointer<PsiMember> physicalMember = write.physicalMember();
      PsiElement memberCopy = write.memberIndex() >= 0 ? copies.get(write.memberIndex()) : null;
      PsiMember member = memberCopy instanceof PsiRecordComponent componentCopy
                         ? JavaPsiRecordUtil.getAccessorForRecordComponent(componentCopy)
                         : memberCopy != null ? (PsiMember)memberCopy
                                              : physicalMember == null ? null : physicalMember.getElement();
      // The interface was deleted after the analysis.
      if (member == null) continue;
      // For I<String>: the copy of "implements I<String>". The legacy helper removes the entry from it. For foo: null.
      PsiReferenceList referenceList = write.referenceListIndex() >= 0 ? (PsiReferenceList)copies.get(write.referenceListIndex()) : null;
      MemberInfo infoCopy = new MemberInfo(member, write.isSuperType(), referenceList);
      infoCopy.setChecked(true);
      infoCopy.setToAbstract(write.isToAbstract());
      infoCopies.add(infoCopy);
      if (member instanceof PsiMethod methodCopy) {
        // The legacy helper adds a new copy of foo to the target class and deletes this one. So after the move, nothing links the new
        // foo to its member write, and a name is not enough for overloads. The tag goes with the new copy, and replaceOnCopies reads it.
        ModPlanJavaDuplicates.tagMember(methodCopy, memberWriteIndex);
        // The copies of the methods that lose @Override when foo goes up. The analysis found them, because the write cannot search.
        List<PsiMethod> overriderCopies = new ArrayList<>();
        for (int index : write.overriderIndexes()) {
          overriderCopies.add((PsiMethod)copies.get(index));
        }
        overriders.put(methodCopy, overriderCopies);
      }
    }
    CopyPullUp pullUp = new CopyPullUp(sourceCopy, targetCopy, infoCopies.toArray(new MemberInfo[0]),
                                       writePlan.docCommentChoice().toPolicy(), overriders);
    pullUp.moveMembersToBase(false);
    ModPlanJavaFieldInitializers.writeInitializations(targetCopy, copies, writePlan.initializations());
    for (String fieldName : writePlan.fieldsLosingFinal()) {
      PsiField field = targetCopy.findFieldByName(fieldName, false);
      if (field != null) PsiUtil.setModifierProperty(field, PsiModifier.FINAL, false);
    }
    for (String fieldName : writePlan.fieldsBecomingProtected()) {
      PsiField field = targetCopy.findFieldByName(fieldName, false);
      if (field != null) PsiUtil.setModifierProperty(field, PsiModifier.PROTECTED, true);
    }
    for (int index : writePlan.usageIndexes()) {
      PsiElement usage = copies.get(index);
      if (usage.isValid()) pullUp.updateUsage(usage);
    }
    ModPlanJavaDuplicates.replaceOnCopies(copies, pullUp.getMovedMembers(), writePlan.duplicateWrites());
  }

  /**
   * Adds {@code element} to the elements of the edit, once, in the order of the first use.
   *
   * @return the place of {@code element} among the elements, which is the place of its copy in the edit
   */
  private static int addElement(@NotNull List<PsiElement> editedElements, @NotNull PsiElement element) {
    int index = editedElements.indexOf(element);
    if (index >= 0) return index;
    editedElements.add(element);
    return editedElements.size() - 1;
  }

  /**
   * One member of the write.
   *
   * @param memberIndex          the place of the member among the copies; -1 for a super interface, which stays physical
   * @param physicalMember       the member that stays physical, if {@code memberIndex} is -1
   * @param referenceListIndex   the place of the reference list of a super interface among the copies; -1 if the member has none
   * @param isSuperType          whether the member is a super interface or a super class of the source class
   * @param overriderIndexes     the places of the overriding methods that lose {@code @Override}
   */
  private record MemberWrite(int memberIndex,
                             @Nullable SmartPsiElementPointer<PsiMember> physicalMember,
                             int referenceListIndex,
                             boolean isSuperType,
                             boolean isToAbstract,
                             @NotNull List<Integer> overriderIndexes) {
  }

  /** The decisions of the analysis that the write needs, as indexes into the copies of the edit. */
  private record WritePlan(int sourceIndex,
                           int targetIndex,
                           @NotNull List<MemberWrite> memberWrites,
                           @NotNull List<ModPlanJavaFieldInitializers.ConstructorInitialization> initializations,
                           @NotNull List<String> fieldsLosingFinal,
                           @NotNull List<String> fieldsBecomingProtected,
                           @NotNull List<Integer> usageIndexes,
                           @NotNull List<ModPlanJavaDuplicates.DuplicateWrite> duplicateWrites,
                           @NotNull ModPlanJavaPullUpOptions.DocCommentChoice docCommentChoice) {
  }

  /** The steps of {@link PullUpProcessor} on the copies. It tells no listener, and its Java helper gets the overriders of the analysis. */
  private static final class CopyPullUp extends PullUpProcessor {
    private final @NotNull Map<PsiMethod, List<PsiMethod>> myOverriders;

    private CopyPullUp(@NotNull PsiClass sourceClass,
                       @NotNull PsiClass targetClass,
                       MemberInfo @NotNull [] infos,
                       @NotNull DocCommentPolicy docCommentPolicy,
                       @NotNull Map<PsiMethod, List<PsiMethod>> overriders) {
      super(sourceClass, targetClass, infos, docCommentPolicy);
      myOverriders = overriders;
    }

    @Override
    protected @Nullable PullUpHelper<MemberInfo> createHelper(@NotNull Language language) {
      if (!language.is(JavaLanguage.INSTANCE)) return super.createHelper(language);
      return new JavaPullUpHelper(this) {
        @Override
        protected @NotNull Iterable<PsiMethod> findOverridingMethods(@NotNull PsiMethod method) {
          return myOverriders.getOrDefault(method, List.of());
        }
      };
    }
  }
}
