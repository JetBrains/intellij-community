// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp;

import com.intellij.codeInsight.AnnotationUtil;
import com.intellij.codeInsight.ChangeContextUtil;
import com.intellij.codeInsight.PsiEquivalenceUtil;
import com.intellij.codeInsight.generation.OverrideImplementUtil;
import com.intellij.lang.Language;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.JVMElementFactories;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaRecursiveElementVisitor;
import com.intellij.psi.JavaRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiAssignmentExpression;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassInitializer;
import com.intellij.psi.PsiCodeBlock;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiExpressionStatement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiReferenceList;
import com.intellij.psi.PsiStatement;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiSuperExpression;
import com.intellij.psi.PsiThisExpression;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.searches.OverridingMethodsSearch;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.MethodSignatureUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.RefactoringChangeUtil;
import com.intellij.refactoring.util.RefactoringHierarchyUtil;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.refactoring.util.classMembers.ClassMemberReferencesVisitor;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.VisibilityUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

public class JavaPullUpHelper implements PullUpHelper<MemberInfo> {
  private static final Logger LOG = Logger.getInstance(JavaPullUpHelper.class);

  private static final Key<Boolean> PRESERVE_QUALIFIER = Key.create("PRESERVE_QUALIFIER");


  private final PsiClass mySourceClass;
  private final PsiClass myTargetSuperClass;
  private final boolean myIsTargetInterface;
  private final DocCommentPolicy myJavaDocPolicy;
  private final Set<PsiMember> myMembersAfterMove;
  /**
   * The references of the source class to each moved field, by the name of the field. {@link #doMoveField} finds them while the field is
   * still in the source class. {@link #moveFieldInitializations} reads them after the assignments move, and gives them to
   * {@link #shouldRemoveFinal} and {@link #shouldBeProtected}. A reference in a moved statement or member is deleted, so it becomes
   * invalid and does not count.
   * <p>
   * For example, in the example of {@link #shouldRemoveFinal} the map holds {@code f} with its references in {@code f = p;} and
   * {@code f = q;}. Both assignments stay in {@code a.A}, so the references stay valid, and {@code b.B} gets {@code protected String f;}.
   * In the test {@code fieldAssignedByConstructor}, {@code f = "";} moves into the constructor of {@code b.B}. Its reference becomes
   * invalid, so {@code f} keeps {@code final} and stays package-private.
   */
  private final Map<String, List<PsiElement>> myFieldReferencesInSource = new HashMap<>();
  private final Set<PsiMember> myMembersToMove;
  private final Project myProject;

  private final QualifiedThisSuperAdjuster myThisSuperAdjuster;
  private final ExplicitSuperDeleter myExplicitSuperDeleter;

  public JavaPullUpHelper(PullUpData data) {
    myProject = data.getProject();
    myMembersToMove = data.getMembersToMove();
    myMembersAfterMove = data.getMovedMembers();
    myTargetSuperClass = data.getTargetClass();
    mySourceClass = data.getSourceClass();
    myJavaDocPolicy = data.getDocCommentPolicy();
    myIsTargetInterface = myTargetSuperClass.isInterface();

    myThisSuperAdjuster = new QualifiedThisSuperAdjuster();
    myExplicitSuperDeleter = new ExplicitSuperDeleter();
  }

  @Override
  public void encodeContextInfo(MemberInfo info) {
    ChangeContextUtil.encodeContextInfo(info.getMember(), true);
  }

  @Override
  public void move(MemberInfo info, PsiSubstitutor substitutor) {
    if (info.getMember() instanceof PsiMethod) {
      doMoveMethod(substitutor, info);
    }
    else if (info.getMember() instanceof PsiField) {
      doMoveField(substitutor, info);
    }
    else if (info.getMember() instanceof PsiClass) {
      doMoveClass(substitutor, info);
    }
    else if (info.getMember() instanceof PsiClassInitializer initializer) {
      PsiClassInitializer copy = (PsiClassInitializer)initializer.copy();
      final PsiMember movedElement = (PsiMember)myTargetSuperClass.add(copy);
      myMembersAfterMove.add(movedElement);
      initializer.delete();
    }
  }

  @Override
  public void postProcessMember(PsiMember member) {
    member.accept(myExplicitSuperDeleter);
    member.accept(myThisSuperAdjuster);

    ChangeContextUtil.decodeContextInfo(member, null, null);

    member.accept(new JavaRecursiveElementWalkingVisitor() {
      @Override
      public void visitReferenceElement(@NotNull PsiJavaCodeReferenceElement reference) {
        final PsiElement qualifierExpression = reference.getQualifier();
        if (qualifierExpression != null) {
          final Boolean preserveQualifier = qualifierExpression.getCopyableUserData(PRESERVE_QUALIFIER);
          if (preserveQualifier != null && !preserveQualifier) {
            PsiElement target = reference.resolve();
            if (target != null) {
              PsiJavaCodeReferenceElement copy = (PsiJavaCodeReferenceElement)reference.copy();
              Objects.requireNonNull(copy.getQualifier()).delete();
              if (copy.resolve() == target) {
                qualifierExpression.delete();
                return;
              }
            }
          }
        }
        super.visitReferenceElement(reference);
      }
    });

  }

  @Override
  public void setCorrectVisibility(MemberInfo info) {
    PsiModifierListOwner modifierListOwner = info.getMember();
    if (myIsTargetInterface) {
      PsiUtil.setModifierProperty(modifierListOwner, PsiModifier.PUBLIC, true);
    }
    else if (modifierListOwner.hasModifierProperty(PsiModifier.PRIVATE)) {
      if (info.isToAbstract() || willBeUsedInSubclass(modifierListOwner, myTargetSuperClass, mySourceClass)) {
        PsiUtil.setModifierProperty(modifierListOwner, PsiModifier.PROTECTED, true);
      }
      if (modifierListOwner instanceof PsiClass) {
        modifierListOwner.accept(new JavaRecursiveElementWalkingVisitor() {
          @Override
          public void visitMethod(@NotNull PsiMethod method) {
            check(method);
          }

          @Override
          public void visitField(@NotNull PsiField field) {
            check(field);
          }

          @Override
          public void visitClass(@NotNull PsiClass aClass) {
            check(aClass);
            super.visitClass(aClass);
          }

          private void check(PsiMember member) {
            if (member.hasModifierProperty(PsiModifier.PRIVATE)) {
              if (willBeUsedInSubclass(member, myTargetSuperClass, mySourceClass)) {
                PsiUtil.setModifierProperty(member, PsiModifier.PROTECTED, true);
              }
            }
          }
        });
      }
    }
    else if (!(modifierListOwner instanceof PsiField) &&
             modifierListOwner.hasModifierProperty(PsiModifier.PACKAGE_LOCAL) &&
             !JavaPsiFacade.getInstance(myProject).arePackagesTheSame(mySourceClass, myTargetSuperClass) &&
             willBeUsedInSubclass(modifierListOwner, myTargetSuperClass, mySourceClass)) {
      // A class of another package can see no package-private member of the target class. For example, foo() goes to b.B:
      //   package a;
      //   public class A extends B {
      //     void foo() {}
      //     void bar() { foo(); }
      //   }
      // The call in bar() stays in a.A, so b.B gets "protected void foo() {}".
      // A field gets this check after its assignments move, see shouldBeProtected.
      PsiUtil.setModifierProperty(modifierListOwner, PsiModifier.PROTECTED, true);
    }
  }

  private void doMoveClass(PsiSubstitutor substitutor, MemberInfo info) {
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(myProject);
    PsiClass aClass = (PsiClass)info.getMember();
    if (Boolean.FALSE.equals(info.getOverrides())) {
      final PsiReferenceList sourceReferenceList = info.getSourceReferenceList();
      PsiJavaCodeReferenceElement ref = sourceReferenceList == null ? null :
                                        mySourceClass.equals(sourceReferenceList.getParent()) ?
                                          RefactoringUtil.removeFromReferenceList(sourceReferenceList, aClass) :
                                          RefactoringUtil.findReferenceToClass(sourceReferenceList, aClass);
      if (ref != null && !myTargetSuperClass.isInheritor(aClass, false)) {
        RefactoringUtil.replaceMovedMemberTypeParameters(ref, PsiUtil.typeParametersIterable(mySourceClass), substitutor, elementFactory);
        final PsiReferenceList referenceList =
          myIsTargetInterface ? myTargetSuperClass.getExtendsList() : myTargetSuperClass.getImplementsList();
        assert referenceList != null;
        referenceList.add(ref);
      }
    }
    else {
      PsiClass copy = (PsiClass)aClass.copy();
      RefactoringUtil.renameConflictingTypeParameters(copy, myTargetSuperClass);
      RefactoringUtil.replaceMovedMemberTypeParameters(copy, PsiUtil.typeParametersIterable(mySourceClass), substitutor, elementFactory);
      fixReferencesToStatic(copy);
      final PsiMember movedElement = (PsiMember)myTargetSuperClass.add(copy);
      myMembersAfterMove.add(movedElement);
      aClass.delete();
    }
  }

  private void doMoveField(PsiSubstitutor substitutor, MemberInfo info) {
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(myProject);
    PsiField field = (PsiField)info.getMember();
    // moveFieldInitializations reads the references after all members move, see myFieldReferencesInSource.
    myFieldReferencesInSource.put(field.getName(), findReferencesInSourceClass(field, mySourceClass, Set.of()));
    field.normalizeDeclaration();
    RefactoringUtil.replaceMovedMemberTypeParameters(field, PsiUtil.typeParametersIterable(mySourceClass), substitutor, elementFactory);
    fixReferencesToStatic(field);
    if (myIsTargetInterface) {
      PsiUtil.setModifierProperty(field, PsiModifier.PUBLIC, true);
    }
    final PsiMember movedElement = (PsiMember)myTargetSuperClass.add(convertFieldToLanguage(field, myTargetSuperClass.getLanguage()));
    myMembersAfterMove.add(movedElement);
    field.delete();
  }

  private void doMoveMethod(PsiSubstitutor substitutor, MemberInfo info) {
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(myProject);
    PsiMethod method = (PsiMethod)info.getMember();
    PsiMethod sibling = method;
    PsiMethod anchor = null;
    while (sibling != null) {
      sibling = PsiTreeUtil.getNextSiblingOfType(sibling, PsiMethod.class);
      if (sibling != null) {
        anchor = MethodSignatureUtil
          .findMethodInSuperClassBySignatureInDerived(method.getContainingClass(), myTargetSuperClass,
                                                      sibling.getSignature(PsiSubstitutor.EMPTY), false);
        if (anchor != null) {
          break;
        }
      }
    }
    PsiMethod methodCopy = (PsiMethod)method.copy();
    RefactoringUtil.renameConflictingTypeParameters(methodCopy, myTargetSuperClass);
    RefactoringUtil.replaceMovedMemberTypeParameters(methodCopy, PsiUtil.typeParametersIterable(mySourceClass), substitutor, elementFactory);

    Language language = myTargetSuperClass.getLanguage();
    final PsiMethod superClassMethod = MethodSignatureUtil.findMethodBySuperSignature(myTargetSuperClass, method.getSignature(substitutor), false);
    if (superClassMethod != null && superClassMethod.findDeepestSuperMethods().length == 0 ||
        method.findSuperMethods(myTargetSuperClass).length == 0) {
      deleteOverrideAnnotationIfFound(methodCopy);
    }
    boolean isOriginalMethodAbstract = method.hasModifierProperty(PsiModifier.ABSTRACT);
    if (myIsTargetInterface || info.isToAbstract()) {
      ChangeContextUtil.clearContextInfo(method);

      if (!info.isToAbstract() && !method.hasModifierProperty(PsiModifier.ABSTRACT) && 
          PsiUtil.isAvailable(JavaFeature.EXTENSION_METHODS, myTargetSuperClass)) {
        //pull as default
        RefactoringUtil.makeMethodDefault(methodCopy);
        isOriginalMethodAbstract = true;
      }
      else {
        if (info.isToAbstract() && method.hasModifierProperty(PsiModifier.DEFAULT)) {
          PsiUtil.setModifierProperty(methodCopy, PsiModifier.DEFAULT, false);
        }
        RefactoringUtil.makeMethodAbstract(myTargetSuperClass, methodCopy);
      }

      myJavaDocPolicy.processCopiedJavaDoc(methodCopy.getDocComment(), method.getDocComment(), isOriginalMethodAbstract);

      final PsiMethod movedElement;
      if (superClassMethod != null && superClassMethod.hasModifierProperty(PsiModifier.ABSTRACT)) {
        movedElement = (PsiMethod)superClassMethod.replace(convertMethodToLanguage(methodCopy, language));
      }
      else {
        movedElement =
          (PsiMethod)(anchor != null ? myTargetSuperClass.addBefore(methodCopy, anchor) : myTargetSuperClass.add(methodCopy));
      }
      OverrideImplementUtil.annotateOnOverrideImplement(method, mySourceClass, movedElement);
      if (shouldDeleteOverrideOfOverriders(method, info, mySourceClass, myTargetSuperClass)) {
        for (PsiMethod oMethod : findOverridingMethods(method)) {
          deleteOverrideAnnotationIfFound(oMethod);
        }
      }
      if (!PsiUtil.isAvailable(JavaFeature.OVERRIDE_INTERFACE, mySourceClass) && myIsTargetInterface) {
        deleteOverrideAnnotationIfFound(method);
      }
      myMembersAfterMove.add(movedElement);
      if (isOriginalMethodAbstract) {
        method.delete();
      }
    }
    else {
      if (isOriginalMethodAbstract) {
        PsiUtil.setModifierProperty(myTargetSuperClass, PsiModifier.ABSTRACT, true);
      }
      RefactoringUtil.replaceMovedMemberTypeParameters(methodCopy, PsiUtil.typeParametersIterable(mySourceClass), substitutor, elementFactory);
      fixReferencesToStatic(methodCopy);

      if (superClassMethod != null && superClassMethod.hasModifierProperty(PsiModifier.ABSTRACT)) {
        superClassMethod.replace(convertMethodToLanguage(methodCopy, language));
      }
      else {
        final PsiMember movedElement =
          anchor != null ? (PsiMember)myTargetSuperClass.addBefore(convertMethodToLanguage(methodCopy,
                                                                                           language), anchor) : (PsiMember)myTargetSuperClass.add(
            convertMethodToLanguage(
              methodCopy, language));
        myMembersAfterMove.add(movedElement);
      }
      method.delete();
    }
  }

  /**
   * For example, {@code get()} is pulled up from {@code Base} into {@code Int} at Java 5, which has no {@code @Override} for interfaces:
   * <pre>{@code
   * class Impl extends Base {
   *   @Override
   *   public String get() { return "239"; }
   * }
   * abstract class Base implements Int {
   *   public abstract String get();
   * }
   * interface Int {}
   * }</pre>
   * The result is true, and {@code Impl.get()} loses {@code @Override}:
   * <pre>{@code
   * class Impl extends Base {
   *   public String get() { return "239"; }
   * }
   * abstract class Base implements Int {}
   * interface Int {
   *   String get();
   * }
   * }</pre>
   *
   * @return whether the methods that override {@code method} lose {@code @Override}: the target class is an interface of a language level
   * with no {@code @Override} for interfaces, and the method becomes abstract or a default method there
   */
  static boolean shouldDeleteOverrideOfOverriders(@NotNull PsiMethod method,
                                                  @NotNull MemberInfo info,
                                                  @NotNull PsiClass sourceClass,
                                                  @NotNull PsiClass targetClass) {
    return targetClass.isInterface() &&
           !PsiUtil.isAvailable(JavaFeature.OVERRIDE_INTERFACE, sourceClass) &&
           (method.hasModifierProperty(PsiModifier.ABSTRACT) ||
            !info.isToAbstract() && PsiUtil.isAvailable(JavaFeature.EXTENSION_METHODS, targetClass));
  }

  /**
   * Finds the methods that override {@code method}. {@link #doMoveMethod} deletes their {@code @Override} if
   * {@link #shouldDeleteOverrideOfOverriders} is true. In the example of that method, the result is {@code Impl.get()}.
   * <p>
   * The ModPlan write runs on copies of the files, and a search finds no copy. So the ModPlan analysis searches first. Its subclass of
   * this helper returns the copies of the methods that the analysis found.
   */
  protected @NotNull Iterable<PsiMethod> findOverridingMethods(@NotNull PsiMethod method) {
    return OverridingMethodsSearch.search(method).findAll();
  }

  private static PsiMethod convertMethodToLanguage(PsiMethod method, Language language) {
    if (method.getLanguage().equals(language)) {
      return method;
    }
    return JVMElementFactories.getFactory(language, method.getProject()).createMethodFromText(method.getText(), null);
  }

  private static PsiField convertFieldToLanguage(PsiField field, Language language) {
    if (field.getLanguage().equals(language)) {
      return field;
    }
    return JVMElementFactories.getFactory(language, field.getProject()).createField(field.getName(), field.getType());
  }

  private static void deleteOverrideAnnotationIfFound(PsiMethod oMethod) {
    final PsiAnnotation annotation = AnnotationUtil.findAnnotation(oMethod, Override.class.getName());
    if (annotation != null) {
      annotation.delete();
    }
  }

  @Override
  public void moveFieldInitializations(LinkedHashSet<PsiField> movedFields) {
    PsiMethod[] constructors = myTargetSuperClass.getConstructors();

    if (constructors.length == 0) {
      constructors = new PsiMethod[]{null};
    }

    HashMap<PsiMethod,HashSet<PsiMethod>> constructorsToSubConstructors = buildConstructorsToSubConstructorsMap(constructors);
    for (PsiMethod constructor : constructors) {
      HashSet<PsiMethod> subConstructors = constructorsToSubConstructors.get(constructor);
      tryToMoveInitializers(constructor, subConstructors, movedFields);
    }
    // The assignments that stay in the source class decide the modifiers of a moved field. For example, "f = p;" and "f = q;" stay
    // in a.A, so b.B gets "protected String f;" with no final. See shouldRemoveFinal.
    for (PsiField field : movedFields) {
      List<PsiElement> references = myFieldReferencesInSource.getOrDefault(field.getName(), List.of());
      if (shouldRemoveFinal(field, references)) {
        PsiUtil.setModifierProperty(field, PsiModifier.FINAL, false);
      }
      if (shouldBeProtected(field, mySourceClass, myTargetSuperClass, references)) {
        PsiUtil.setModifierProperty(field, PsiModifier.PROTECTED, true);
      }
    }
  }

  /**
   * A package-private moved field becomes {@code protected} if the target class is in another package and the source class still uses
   * the field. The check runs after the initializers move, so an assignment that moves does not count.
   * <p>
   * For example, {@code a.A} extends {@code b.B}, and {@code f} goes to {@code B}. The assignment {@code f = p;} stays in {@code A}, so
   * {@code B} gets {@code protected String f;}. If {@code f = "";} moves into the constructor of {@code B}, {@code f} stays
   * package-private.
   *
   * @param references the references of the source class to the field that stay, see {@link #findReferencesInSourceClass}
   */
  static boolean shouldBeProtected(@NotNull PsiField field,
                                   @NotNull PsiClass sourceClass,
                                   @NotNull PsiClass targetClass,
                                   @NotNull List<? extends PsiElement> references) {
    return field.hasModifierProperty(PsiModifier.PACKAGE_LOCAL) &&
           !targetClass.isInterface() &&
           !JavaPsiFacade.getInstance(field.getProject()).arePackagesTheSame(sourceClass, targetClass) &&
           ContainerUtil.exists(references, PsiElement::isValid);
  }

  /**
   * Java lets only a constructor of the target class assign a final field of it. So a moved final field with no initializer loses
   * {@code final} if the source class keeps an assignment of it.
   * <p>
   * For example, {@code f} goes from {@code a.A} to {@code b.B}:
   * <pre>{@code
   * package b;
   * public class B {
   * }
   *
   * package a;
   * public class A extends B {
   *   final String f;
   *   A(String p) { f = p; }
   *   A(String q, int i) { f = q; }
   * }
   * }</pre>
   * The two assignments use the parameters of two different constructors, so they stay in {@code A}. After the move:
   * <pre>{@code
   * package b;
   * public class B {
   *   protected String f;
   * }
   *
   * package a;
   * public class A extends B {
   *   A(String p) { f = p; }
   *   A(String q, int i) { f = q; }
   * }
   * }</pre>
   * {@code f} loses {@code final}, because {@code A} still assigns it. {@link #shouldBeProtected} makes it {@code protected}.
   *
   * @param references the references of the source class to the field that stay, see {@link #findReferencesInSourceClass}
   */
  static boolean shouldRemoveFinal(@NotNull PsiField field, @NotNull List<? extends PsiElement> references) {
    return field.hasModifierProperty(PsiModifier.FINAL) &&
           !field.hasInitializer() &&
           ContainerUtil.exists(references, reference -> reference.isValid() &&
                                                         reference instanceof PsiExpression expression &&
                                                         PsiUtil.isAccessedForWriting(expression));
  }

  /**
   * Finds the references of the source class to a moved field that stay in the source class after the pull up.
   * {@link #shouldRemoveFinal} and {@link #shouldBeProtected} read them: a reference that stays needs a field that the source class can
   * assign and see.
   * <p>
   * In the example of {@link #shouldRemoveFinal}, the result is {@code f} in {@code f = p;} and {@code f} in {@code f = q;}.
   * In the test {@code fieldAssignedByConstructor}, {@code f = "";} moves into the constructor of {@code b.B}, so the result is empty.
   * <p>
   * Legacy calls it before the move with no {@code leavingElements}: the moved statements are deleted later, and their references become
   * invalid. ModPlan does not change the physical PSI, so it passes the moved members and statements.
   *
   * @param leavingElements the elements of the source class that move into the target class; their references do not count
   * @return the references of {@code sourceClass} to {@code field} outside {@code leavingElements}
   */
  static @NotNull List<PsiElement> findReferencesInSourceClass(@NotNull PsiField field,
                                                               @NotNull PsiClass sourceClass,
                                                               @NotNull Set<? extends PsiElement> leavingElements) {
    List<PsiElement> references = new ArrayList<>();
    for (PsiReference reference : ReferencesSearch.search(field, new LocalSearchScope(sourceClass)).findAll()) {
      PsiElement element = reference.getElement();
      if (PsiTreeUtil.findFirstParent(element, leavingElements::contains) == null) references.add(element);
    }
    return references;
  }

  @Override
  public void updateUsage(PsiElement element) {
    if (element instanceof PsiReferenceExpression) {
      PsiExpression qualifierExpression = ((PsiReferenceExpression)element).getQualifierExpression();
      if (qualifierExpression instanceof PsiReferenceExpression && ((PsiReferenceExpression)qualifierExpression).isReferenceTo(mySourceClass)) {
        ((PsiReferenceExpression)qualifierExpression).bindToElement(myTargetSuperClass);
      }
      else if (qualifierExpression == null && myTargetSuperClass.isInterface()) {
        ((PsiReferenceExpression)element).setQualifierExpression(JavaPsiFacade.getElementFactory(myProject).createReferenceExpression(myTargetSuperClass));
      }
    }
  }

  static final class Initializer {
    public final PsiStatement initializer;
    public final Set<PsiField> movedFieldsUsed;
    public final Set<PsiParameter> usedParameters;
    public final List<PsiStatement> statementsToRemove;

    Initializer(PsiStatement initializer,
                Set<PsiField> movedFieldsUsed,
                Set<PsiParameter> usedParameters,
                List<PsiStatement> statementsToRemove) {
      this.initializer = initializer;
      this.movedFieldsUsed = movedFieldsUsed;
      this.statementsToRemove = statementsToRemove;
      this.usedParameters = usedParameters;
    }
  }

  /**
   * Finds the fields that move together with their assignment from the sub constructors into the target constructor. A field qualifies
   * if each sub constructor assigns it once, with the same statement, and the statement uses no member that stays in the source class.
   * <p>
   * For example, {@code f} is pulled up from {@code B} into {@code A}:
   * <pre>{@code
   * public class A {}
   * class B extends A {
   *   final String f;
   *   final String foo;
   *   B(String fi, String foo) {
   *     this.foo = foo;
   *     if (fi == foo) { f = foo; } else { f = ""; }
   *   }
   * }
   * }</pre>
   * The result maps {@code f} to the {@code if} statement, with the used parameters {@code fi} and {@code foo}. The field {@code foo} is not
   * in the result, because it does not move. Then {@link #writeInitializer} gives:
   * <pre>{@code
   * public class A {
   *   final String f;
   *   public A(String fi, String foo) {
   *     if (fi == foo) { f = foo; } else { f = ""; }
   *   }
   * }
   * class B extends A {
   *   final String foo;
   *   B(String fi, String foo) {
   *     super(fi, foo);
   *     this.foo = foo;
   *   }
   * }
   * }</pre>
   *
   * @param membersLeavingSource the members that move to the target class. Legacy passes no members, because it decides after the move.
   * @param takeFirstCandidate   what the first sub constructor gives as the initializer: legacy takes a copy of the statement with the
   *                             context encoded, and the ModPlan write keeps the physical statement
   * @return the initializers of the fields that have one assignment which all sub constructors share
   */
  static @NotNull LinkedHashMap<PsiField, Initializer> findInitializers(@NotNull Collection<PsiMethod> subConstructors,
                                                                        @NotNull PsiClass targetClass,
                                                                        @NotNull Set<PsiField> movedFields,
                                                                        @NotNull Set<PsiMember> membersLeavingSource,
                                                                        @NotNull UnaryOperator<PsiStatement> takeFirstCandidate) {
    final LinkedHashMap<PsiField, Initializer> fieldsToInitializers = new LinkedHashMap<>();
    for (PsiField field : movedFields) {
      PsiStatement commonInitializer = null;
      final ArrayList<PsiStatement> fieldInitializersToRemove = new ArrayList<>();
      for (PsiMethod subConstructor : subConstructors) {
        commonInitializer = hasCommonInitializer(commonInitializer, subConstructor, field, fieldInitializersToRemove, targetClass,
                                                 membersLeavingSource, takeFirstCandidate);
        if (commonInitializer == null) break;
      }
      if (commonInitializer != null) {
        final ParametersAndMovedFieldsUsedCollector visitor = new ParametersAndMovedFieldsUsedCollector(movedFields);
        commonInitializer.accept(visitor);
        fieldsToInitializers.put(field, new Initializer(commonInitializer,
                                                        visitor.getUsedFields(), visitor.getUsedParameters(), fieldInitializersToRemove));
      }
    }
    return fieldsToInitializers;
  }

  /**
   * Removes each initializer that uses a moved field with no initializer in the map, also through other initializers.
   * <p>
   * For example, {@code g} and {@code f} are pulled up from {@code A} into {@code B}:
   * <pre>{@code
   * public class A extends B {
   *   final int g = 1;
   *   final int f;
   *   A() {
   *     f = g + 1;
   *   }
   * }
   * }</pre>
   * {@code g} has an inline initializer, so the map holds only {@code f}, whose statement uses {@code g}. This method removes {@code f}, and
   * the statement stays in {@code A()}:
   * <pre>{@code
   * public class A extends B {
   *   A() {
   *     f = g + 1;
   *   }
   * }
   * public class B {
   *   final int g = 1;
   *   final int f;
   *   public B() {
   *   }
   * }
   * }</pre>
   */
  static void removeUnmovableInitializers(@NotNull Map<PsiField, Initializer> fieldsToInitializers) {
    final Set<PsiField> initializedFields = fieldsToInitializers.keySet();
    Set<PsiField> unmovable = RefactoringUtil.transitiveClosure(
      new RefactoringUtil.Graph<>() {
        @Override
        public Set<PsiField> getVertices() {
          return initializedFields;
        }

        @Override
        public Set<PsiField> getTargets(PsiField source) {
          return fieldsToInitializers.get(source).movedFieldsUsed;
        }
      },
      object -> !initializedFields.contains(object)
    );

    for (PsiField psiField : unmovable) {
      fieldsToInitializers.remove(psiField);
    }
  }

  /**
   * Adds an empty constructor with the visibility of {@code targetClass}.
   * <p>
   * For example, for {@code class B {}} with package-private visibility, the result is {@code B() {}}. For {@code public class B {}}, it is
   * {@code public B() {}}.
   */
  @ApiStatus.Internal
  public static @NotNull PsiMethod addConstructor(@NotNull PsiClass targetClass) {
    final PsiElementFactory factory = JavaPsiFacade.getElementFactory(targetClass.getProject());
    PsiMethod constructor = (PsiMethod) targetClass.add(factory.createConstructor());
    final String visibilityModifier = VisibilityUtil.getVisibilityModifier(targetClass.getModifierList());
    PsiUtil.setModifierProperty(constructor, visibilityModifier, true);
    return constructor;
  }

  private void tryToMoveInitializers(PsiMethod constructor, HashSet<PsiMethod> subConstructors, LinkedHashSet<PsiField> movedFields) throws IncorrectOperationException {
    final LinkedHashMap<PsiField, Initializer> fieldsToInitializers =
      findInitializers(subConstructors, myTargetSuperClass, movedFields, Set.of(), JavaPullUpHelper::copyWithEncodedContext);
    if (fieldsToInitializers.isEmpty()) return;

    removeUnmovableInitializers(fieldsToInitializers);

    if (constructor == null) {
      constructor = addConstructor(myTargetSuperClass);
    }

    ArrayList<PsiField> initializedFields = new ArrayList<>(fieldsToInitializers.keySet());

    initializedFields.sort((field1, field2) -> {
      Initializer i1 = fieldsToInitializers.get(field1);
      Initializer i2 = fieldsToInitializers.get(field2);
      if (i1.movedFieldsUsed.contains(field2)) return 1;
      if (i2.movedFieldsUsed.contains(field1)) return -1;
      if (i1.usedParameters.stream().anyMatch(p -> p.isVarArgs())) return 1;
      if (i2.usedParameters.stream().anyMatch(p -> p.isVarArgs())) return -1;

      return i1.movedFieldsUsed.size() - i2.movedFieldsUsed.size();
    });

    Set<PsiParameter> passedParameters = new HashSet<>();
    for (final PsiField initializedField : initializedFields) {
      Initializer initializer = fieldsToInitializers.get(initializedField);
      writeInitializer(constructor, subConstructors, initializer.usedParameters, passedParameters, initializer.initializer,
                       initializer.statementsToRemove);
    }
  }

  /**
   * Moves one assignment into {@code constructor}: the used parameters are added, the sub constructors pass them to {@code super},
   * and the statements of the sub constructors are deleted.
   * <p>
   * For example, the field {@code f} is already in {@code A}, and {@code A} got a new constructor:
   * <pre>{@code
   * public class A {
   *   final String f;
   *   public A() {}
   * }
   * class B extends A {
   *   B(String fi, String foo) {
   *     f = "";
   *   }
   *   B(String foo) {
   *     f = "";
   *   }
   * }
   * }</pre>
   * With both constructors of {@code B} as the sub constructors, no used parameters, and {@code f = "";} as the statement, the result is:
   * <pre>{@code
   * public class A {
   *   final String f;
   *   public A() {
   *     f = "";
   *   }
   * }
   * class B extends A {
   *   B(String fi, String foo) {
   *     super();
   *   }
   *   B(String foo) {
   *     super();
   *   }
   * }
   * }</pre>
   *
   * @param constructor      a constructor of the target class
   * @param passedParameters the parameters that the earlier calls for {@code constructor} added. The call adds only the other used
   *                         parameters, and then puts them into this set. For example, {@code f = p; g = p;} gives {@code A(String p)},
   *                         not {@code A(String p, String p)}.
   * @param statementToAdd   the statement to add, with the context encoded, see {@link #copyWithEncodedContext}
   */
  static void writeInitializer(@NotNull PsiMethod constructor,
                               @NotNull Collection<PsiMethod> subConstructors,
                               @NotNull Set<PsiParameter> usedParameters,
                               @NotNull Set<PsiParameter> passedParameters,
                               @NotNull PsiStatement statementToAdd,
                               @NotNull Collection<? extends PsiElement> statementsToRemove) {
    Set<PsiParameter> newParameters = new LinkedHashSet<>(usedParameters);
    newParameters.removeAll(passedParameters);
    passedParameters.addAll(newParameters);
    //correct constructor parameters and subConstructors super calls
    final PsiParameterList parameterList = constructor.getParameterList();
    for (final PsiParameter parameter : newParameters) {
      parameterList.add(parameter);
    }

    for (final PsiMethod subConstructor : subConstructors) {
      modifySuperCall(subConstructor, newParameters);
    }

    PsiStatement assignmentStatement = (PsiStatement)constructor.getBody().add(statementToAdd);

    PsiManager manager = constructor.getManager();
    ChangeContextUtil.decodeContextInfo(assignmentStatement, constructor.getContainingClass(),
                                        RefactoringChangeUtil.createThisExpression(manager, null));
    for (PsiElement psiElement : statementsToRemove) {
      psiElement.delete();
    }
  }

  /**
   * Copies {@code statement}, and the copy keeps the targets of its references. The statement itself does not change.
   * <p>
   * For example, {@code this.f = foo;} in {@code B} gives a copy where {@code f} and {@code foo} remember their fields and parameters.
   * {@link #writeInitializer} adds the copy to the target constructor and binds these references again there.
   */
  static @NotNull PsiStatement copyWithEncodedContext(@NotNull PsiStatement statement) {
    ChangeContextUtil.encodeContextInfo(statement, true);
    PsiStatement statementCopy = (PsiStatement)statement.copy();
    ChangeContextUtil.clearContextInfo(statement);
    return statementCopy;
  }

  private static void modifySuperCall(final PsiMethod subConstructor, final Set<PsiParameter> parametersToPassToSuper) {
    final PsiCodeBlock body = subConstructor.getBody();
    if (body != null) {
      PsiMethodCallExpression superCall = null;
      final PsiStatement[] statements = body.getStatements();
      if (statements.length > 0 && statements[0] instanceof PsiExpressionStatement) {
        final PsiExpression expression = ((PsiExpressionStatement)statements[0]).getExpression();
        if (expression instanceof PsiMethodCallExpression methodCall && "super".equals(methodCall.getMethodExpression().getText())) {
          superCall = methodCall;
        }
      }

      final PsiElementFactory factory = JavaPsiFacade.getElementFactory(subConstructor.getProject());
      try {
        if (superCall == null) {
            PsiExpressionStatement statement =
              (PsiExpressionStatement)factory.createStatementFromText("super();", null);
            statement = (PsiExpressionStatement)body.addAfter(statement, null);
            superCall = (PsiMethodCallExpression)statement.getExpression();
        }

        final PsiExpressionList argList = superCall.getArgumentList();
        for (final PsiParameter parameter : parametersToPassToSuper) {
          argList.add(factory.createExpressionFromText(parameter.getName(), null));
        }
      }
      catch (IncorrectOperationException e) {
        LOG.error(e);
      }
    }
  }

  private static @Nullable PsiStatement hasCommonInitializer(PsiStatement commonInitializer,
                                                             PsiMethod subConstructor,
                                                             PsiField field,
                                                             List<? super PsiStatement> statementsToRemove,
                                                             PsiClass targetClass,
                                                             Set<PsiMember> membersLeavingSource,
                                                             UnaryOperator<PsiStatement> takeFirstCandidate) {
    final PsiCodeBlock body = subConstructor.getBody();
    if (body == null) return null;
    final PsiStatement[] statements = body.getStatements();

    // Algorithm: there should be only one write usage of field in a subConstructor,
    // and in that usage field must be a target of top-level assignment, and RHS of assignment
    // should be the same as commonInitializer if latter is non-null.
    //
    // There should be no usages before that initializer, and there should be
    // no write usages afterwards.
    PsiStatement commonInitializerCandidate = null;
    for (PsiStatement statement : statements) {
      final HashSet<PsiStatement> collectedStatements = new HashSet<>();
      collectPsiStatements(statement, collectedStatements);
      boolean doLookup = true;
      for (PsiStatement collectedStatement : collectedStatements) {
        if (collectedStatement instanceof PsiExpressionStatement) {
          final PsiExpression expression = ((PsiExpressionStatement)collectedStatement).getExpression();
          if (expression instanceof PsiAssignmentExpression assignmentExpression &&
              assignmentExpression.getLExpression() instanceof PsiReferenceExpression lRef &&
              (lRef.getQualifierExpression() == null || lRef.getQualifierExpression() instanceof PsiThisExpression) &&
              lRef.resolve() == field) {
            doLookup = false;
            if (commonInitializerCandidate == null) {
              final PsiExpression initializer = assignmentExpression.getRExpression();
              if (initializer == null) return null;
              if (commonInitializer == null) {
                final IsMovableInitializerVisitor visitor = new IsMovableInitializerVisitor(targetClass, membersLeavingSource);
                statement.accept(visitor);
                if (visitor.isMovable()) {
                  PsiStatement firstCandidate = takeFirstCandidate.apply(statement);
                  statementsToRemove.add(statement);
                  commonInitializerCandidate = firstCandidate;
                }
                else {
                  return null;
                }
              }
              else {
                if (PsiEquivalenceUtil.areElementsEquivalent(commonInitializer, statement)) {
                  statementsToRemove.add(statement);
                  commonInitializerCandidate = commonInitializer;
                }
                else {
                  return null;
                }
              }
            }
            else if (!PsiEquivalenceUtil.areElementsEquivalent(commonInitializerCandidate, statement)) {
              return null;
            }
          }
        }
      }
      if (doLookup) {
        final PsiReference[] references =
          ReferencesSearch.search(field, new LocalSearchScope(statement), false).toArray(PsiReference.EMPTY_ARRAY);
        if (commonInitializerCandidate == null && references.length > 0) {
          return null;
        }

        for (PsiReference reference : references) {
          if (RefactoringUtil.isAssignmentLHS(reference.getElement())) return null;
        }
      }
    }
    return commonInitializerCandidate;
  }

  private static void collectPsiStatements(PsiElement root, Set<? super PsiStatement> collected) {
    SyntaxTraverser.psiTraverser(root).filter(PsiStatement.class).addAllTo(collected);
  }

  private static final class ParametersAndMovedFieldsUsedCollector extends JavaRecursiveElementWalkingVisitor {
    private final Set<PsiField> myMovedFields;
    private final Set<PsiField> myUsedFields;

    private final Set<PsiParameter> myUsedParameters = new LinkedHashSet<>();

    ParametersAndMovedFieldsUsedCollector(Set<PsiField> movedFields) {
      myMovedFields = movedFields;
      myUsedFields = new HashSet<>();
    }

    public Set<PsiParameter> getUsedParameters() {
      return myUsedParameters;
    }

    public Set<PsiField> getUsedFields() {
      return myUsedFields;
    }

    @Override public void visitReferenceExpression(@NotNull PsiReferenceExpression expression) {
      final PsiExpression qualifierExpression = expression.getQualifierExpression();
      if (qualifierExpression != null
              && !(qualifierExpression instanceof PsiThisExpression)) {
        return;
      }
      final PsiElement resolved = expression.resolve();
      if (resolved instanceof PsiParameter) {
        myUsedParameters.add((PsiParameter)resolved);
      } else if (myMovedFields.contains(resolved)) {
        myUsedFields.add((PsiField)resolved);
      }
    }
  }

  private static final class IsMovableInitializerVisitor extends JavaRecursiveElementWalkingVisitor {
    private final PsiClass myTargetSuperClass;
    private final Set<PsiMember> myMembersLeavingSource;
    private boolean myIsMovable = true;

    IsMovableInitializerVisitor(PsiClass targetClass, Set<PsiMember> membersLeavingSource) {
      myTargetSuperClass = targetClass;
      myMembersLeavingSource = membersLeavingSource;
    }

    public boolean isMovable() {
      return myIsMovable;
    }

    @Override public void visitReferenceExpression(@NotNull PsiReferenceExpression expression) {
      visitReferenceElement(expression);
    }

    @Override public void visitReferenceElement(@NotNull PsiJavaCodeReferenceElement referenceElement) {
      if (!myIsMovable) return;
      final PsiExpression qualifier;
      if (referenceElement instanceof PsiReferenceExpression) {
        qualifier = ((PsiReferenceExpression) referenceElement).getQualifierExpression();
      } else {
        qualifier = null;
      }
      if (qualifier == null || qualifier instanceof PsiThisExpression || qualifier instanceof PsiSuperExpression) {
        final PsiElement resolved = referenceElement.resolve();
        if (!(resolved instanceof PsiParameter)) {
          if (resolved instanceof PsiClass && (((PsiClass) resolved).hasModifierProperty(PsiModifier.STATIC) || ((PsiClass)resolved).getContainingClass() == null)) {
            return;
          }
          PsiClass containingClass = null;
          if (resolved instanceof PsiMember && !((PsiMember)resolved).hasModifierProperty(PsiModifier.STATIC)) {
            containingClass = myMembersLeavingSource.contains(resolved) ? myTargetSuperClass : ((PsiMember) resolved).getContainingClass();
          }
          myIsMovable = containingClass != null && InheritanceUtil.isInheritorOrSelf(myTargetSuperClass, containingClass, true);
        }
      } else {
        qualifier.accept(this);
      }
    }

    @Override public void visitElement(@NotNull PsiElement element) {
      if (myIsMovable) {
        super.visitElement(element);
      }
    }
  }

  private HashMap<PsiMethod,HashSet<PsiMethod>> buildConstructorsToSubConstructorsMap(final PsiMethod[] constructors) {
    final HashMap<PsiMethod,HashSet<PsiMethod>> constructorsToSubConstructors = new HashMap<>();
    for (PsiMethod constructor : constructors) {
      constructorsToSubConstructors.put(constructor, findSubConstructors(mySourceClass, myTargetSuperClass, constructor));
    }
    return constructorsToSubConstructors;
  }

  /**
   * Finds the constructors of {@code sourceClass} that call {@code constructor} of {@code targetClass}, with an explicit or an implicit
   * {@code super} call.
   * <p>
   * For example, {@code A} is the target class with the constructor {@code A()}:
   * <pre>{@code
   * class B extends A {
   *   B(String fi, String foo) { super(); }
   *   B(String foo) {}
   * }
   * }</pre>
   * The result holds both constructors of {@code B}: the first calls {@code super()}, and the second calls it implicitly.
   *
   * @param constructor null if the target class has no constructor. Then the result holds the constructors with an implicit call.
   */
  static HashSet<PsiMethod> findSubConstructors(PsiClass sourceClass, PsiClass targetClass, PsiMethod constructor) {
    final HashSet<PsiMethod> referencingSubConstructors = new HashSet<>();
    if (constructor != null) {
      // find references
      for (PsiReference reference : ReferencesSearch.search(constructor, new LocalSearchScope(sourceClass), false).asIterable()) {
        final PsiElement element = reference.getElement();
        if ("super".equals(element.getText())) {
          PsiMethod parentMethod = PsiTreeUtil.getParentOfType(element, PsiMethod.class);
          if (parentMethod != null && parentMethod.isConstructor()) {
            referencingSubConstructors.add(parentMethod);
          }
        }
      }
    }

    // check default constructor
    if (constructor == null || constructor.getParameterList().isEmpty()) {
      RefactoringUtil.visitImplicitSuperConstructorUsages(sourceClass, new RefactoringUtil.ImplicitConstructorUsageVisitor() {
        @Override
        public void visitConstructor(PsiMethod constructor, PsiMethod baseConstructor) {
          referencingSubConstructors.add(constructor);
        }

        @Override
        public void visitClassWithoutConstructors(PsiClass aClass) {
        }
      }, targetClass);

    }
    return referencingSubConstructors;
  }

  private void fixReferencesToStatic(PsiElement classMember) throws IncorrectOperationException {
    final StaticReferencesCollector collector = new StaticReferencesCollector();
    classMember.accept(collector);
    ArrayList<PsiJavaCodeReferenceElement> refs = collector.getReferences();
    ArrayList<PsiElement> members = collector.getReferees();
    ArrayList<PsiClass> classes = collector.getRefereeClasses();
    PsiElementFactory factory = JavaPsiFacade.getElementFactory(classMember.getProject());

    for (int i = 0; i < refs.size(); i++) {
      PsiJavaCodeReferenceElement ref = refs.get(i);
      PsiElement namedElement = members.get(i);
      PsiClass aClass = classes.get(i);

      if (namedElement instanceof PsiNamedElement) {
        PsiElement oldQualifier = ref.getQualifier();
        if (oldQualifier != null) {
          oldQualifier.delete();
        }
        String template = aClass.getQualifiedName() + "." + ref.getText();
        PsiJavaCodeReferenceElement newRef = ref instanceof PsiReferenceExpression ?
                                             (PsiReferenceExpression)factory.createExpressionFromText(template, null) :
                                             factory.createReferenceFromText(template, null);
        Objects.requireNonNull(newRef.getQualifier()).putCopyableUserData(PRESERVE_QUALIFIER, oldQualifier != null);
        ref.replace(newRef);
      }
    }
  }

  private final class StaticReferencesCollector extends ClassMemberReferencesVisitor {
    private final ArrayList<PsiJavaCodeReferenceElement> myReferences;
    private final ArrayList<PsiElement> myReferees;
    private final ArrayList<PsiClass> myRefereeClasses;

    private StaticReferencesCollector() {
      super(mySourceClass);
      myReferees = new ArrayList<>();
      myRefereeClasses = new ArrayList<>();
      myReferences = new ArrayList<>();
    }

    public ArrayList<PsiElement> getReferees() {
      return myReferees;
    }

    public ArrayList<PsiClass> getRefereeClasses() {
      return myRefereeClasses;
    }

    public ArrayList<PsiJavaCodeReferenceElement> getReferences() {
      return myReferences;
    }

    @Override
    protected void visitClassMemberReferenceElement(PsiMember classMember, PsiJavaCodeReferenceElement classMemberReference) {
      if (classMember.hasModifierProperty(PsiModifier.STATIC)) {
        if (!myMembersToMove.contains(classMember) &&
            RefactoringHierarchyUtil.isMemberBetween(myTargetSuperClass, mySourceClass, classMember)) {
          myReferences.add(classMemberReference);
          myReferees.add(classMember);
          myRefereeClasses.add(classMember.getContainingClass());
        }
        else if (myMembersToMove.contains(classMember) || myMembersAfterMove.contains(classMember)) {
          myReferences.add(classMemberReference);
          myReferees.add(classMember);
          myRefereeClasses.add(myTargetSuperClass);
        }
      }
    }
  }

  private class QualifiedThisSuperAdjuster extends JavaRecursiveElementVisitor {
    @Override public void visitThisExpression(@NotNull PsiThisExpression expression) {
      super.visitThisExpression(expression);
      final PsiJavaCodeReferenceElement qualifier = expression.getQualifier();
      if (qualifier != null && qualifier.isReferenceTo(mySourceClass)) {
        try {
          qualifier.bindToElement(myTargetSuperClass);
        }
        catch (IncorrectOperationException e) {
          LOG.error(e);
        }
      }
    }

    @Override public void visitSuperExpression(@NotNull PsiSuperExpression expression) {
      super.visitSuperExpression(expression);
      final PsiJavaCodeReferenceElement qualifier = expression.getQualifier();
      if (qualifier != null && qualifier.isReferenceTo(mySourceClass)) {
        try {
          expression.replace(JavaPsiFacade.getElementFactory(myProject).createExpressionFromText(myTargetSuperClass.getName() + ".this", null));
        }
        catch (IncorrectOperationException e) {
          LOG.error(e);
        }
      }
    }
  }

  private class ExplicitSuperDeleter extends JavaRecursiveElementWalkingVisitor {
    @Override
    public void visitReferenceExpression(@NotNull PsiReferenceExpression expression) {
      super.visitReferenceExpression(expression);
      if(expression.getQualifierExpression() instanceof PsiSuperExpression) {
        PsiElement resolved = expression.resolve();
        if (resolved == null || resolved instanceof PsiMethod && shouldFixSuper((PsiMethod) resolved)) {
          expression.getQualifierExpression().delete();
        }
      }
    }


    @Override
    public void visitClass(@NotNull PsiClass aClass) {
      // do nothing
    }

    private boolean shouldFixSuper(PsiMethod method) {
      for (PsiMember element : myMembersAfterMove) {
        if (element instanceof PsiMethod member) {
          // if there is such member among moved members, super qualifier
          // should not be removed
          final PsiManager manager = method.getManager();
          if (manager.areElementsEquivalent(member.getContainingClass(), method.getContainingClass()) &&
              MethodSignatureUtil.areSignaturesEqual(member, method)) {
            return false;
          }
        }
      }

      final PsiMethod methodFromSuper = myTargetSuperClass.findMethodBySignature(method, false);
      return methodFromSuper == null;
    }
  }

  private boolean willBeUsedInSubclass(PsiElement member, PsiClass superclass, PsiClass subclass) {
    return ReferencesSearch.search(member, new LocalSearchScope(subclass), false)
      .anyMatch(ref -> !RefactoringHierarchyUtil.willBeInTargetClass(ref.getElement(), myMembersToMove, superclass, false));
  }
}
