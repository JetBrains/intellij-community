// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.introduceField;

import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStaticStatement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiNameHelper;
import com.intellij.psi.PsiResolveHelper;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.HelpID;
import com.intellij.refactoring.ModPlanOptimizeImportsListener;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.refactoring.introduceField.JavaIntroduceFieldModCommandService.InitializationPlace;
import com.intellij.refactoring.introduceField.JavaIntroduceFieldModCommandService.ToFieldContext;
import com.intellij.refactoring.modplan.ModPlan;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.ConflictsUtil;
import com.intellij.refactoring.util.RefactoringMessageUtil;
import com.intellij.refactoring.util.RefactoringUIUtil;
import com.intellij.refactoring.util.RefactoringUtil;
import com.intellij.refactoring.util.occurrences.BaseOccurrenceManager;
import com.intellij.refactoring.util.occurrences.OccurrenceManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/**
 * Introduce Constant of expressions in several files on the ModPlan engine, for the fix "Introduce constant across the project" of the
 * duplicate string literal inspection. The subjects of the request are the expressions to replace; the first one is the selected
 * expression. The constant is created in the class of the selected expression, with the options of the constant fix
 * {@code com.siyeh.ig.fixes.IntroduceConstantFix}: {@code static final}, the visibility that the legacy dialog preselects for all the
 * expressions, see {@link IntroduceConstantHelper#getVisibility}, the type of the expression, {@code @NonNls} as the legacy dialog
 * remembers it. The one question is the name, see {@link #CONSTANT_NAME}. A conflict is reported for an expression that cannot refer
 * to the class of the constant, see {@link #canReferToClass}; such an expression of another file stays.
 * <p>
 * The file of the selected expression is written as {@link JavaIntroduceFieldModCommandService} writes it: the constant and the
 * expressions of that file. An expression of another file gets a reference to the constant, qualified by the class if the simple name
 * does not reach the constant there, as the legacy handler replaces it.
 * <p>
 * For example, for {@code "several files text"} selected in {@code A} and found in {@code B} and {@code C}
 * <pre>{@code
 * class A { void a() { System.out.println("several files text"); } }
 * class B { void b() { System.out.println("several files text"); } }
 * class C extends A { String c = "several files text"; }
 * }</pre>
 * the plan writes the constant into {@code A}, and the subclass {@code C} reaches it by the simple name:
 * <pre>{@code
 * class A {
 *   public static final String SEVERAL_FILES_TEXT = "several files text";
 *   void a() { System.out.println(SEVERAL_FILES_TEXT); }
 * }
 * class B { void b() { System.out.println(A.SEVERAL_FILES_TEXT); } }
 * class C extends A { String c = SEVERAL_FILES_TEXT; }
 * }</pre>
 */
@ApiStatus.Internal
public final class ModPlanIntroduceConstantRefactoring implements ModPlanRefactoring {
  /** The name of the constant. Not answered, it is the first name that the legacy dialog suggests. */
  public static final @NotNull ModPlanOption<String> CONSTANT_NAME =
    ModPlanOption.text("constantName", "", RefactoringBundle.messagePointer("name.prompt"));

  private static final @NotNull IntroduceConstantHelper CONSTANT_HELPER = new IntroduceConstantHelper();
  private static final @NotNull FieldExtractor CONSTANT_EXTRACTOR = new FieldExtractor(CONSTANT_HELPER);

  private final @Nullable Function<@NotNull PsiExpression, PsiExpression @NotNull []> myDuplicateFinder;

  /** The refactoring of the expressions of the request: the selected one first, then the other occurrences. */
  public ModPlanIntroduceConstantRefactoring() {
    this(null);
  }

  /**
   * @param duplicateFinder finds the occurrences of the selected expression, the only subject of the request, when the plan is built, so
   *                        that an action offers the refactoring before the search, such as the fix of a duplicate string literal
   */
  public ModPlanIntroduceConstantRefactoring(@Nullable Function<@NotNull PsiExpression, PsiExpression @NotNull []> duplicateFinder) {
    myDuplicateFinder = duplicateFinder;
  }

  @Override
  public @NotNull String id() {
    return HelpID.INTRODUCE_CONSTANT;
  }

  @Override
  public @NotNull String title() {
    return IntroduceConstantHelper.getRefactoringNameText();
  }

  @Override
  public boolean isSupported(@NotNull ModPlanRequest request) {
    return ModPlanRefactoring.super.isSupported(request) && findContext(request) != null;
  }

  @Override
  public @NotNull ModPlanChain<ModPlanFinalStep<ModPlan>> chain(@NotNull ModPlanChainBuilder chainBuilder) {
    ToFieldContext.ExpressionContext context = findContext(chainBuilder.getRequest());
    String suggestedName = context == null ? "" : suggestName(context);
    ModPlanQuestion.Form nameQuestion = ModPlanQuestion.Form.of(List.of(CONSTANT_NAME), new ModPlanQuestion.Storage() {
      @Override
      public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
        return optionValues.with(CONSTANT_NAME, suggestedName);
      }

      @Override
      public void store(@NotNull ModPlanOptionValues answers) {
      }
    });
    return chainBuilder.ask(nameQuestion, answered -> answered.finish(this::buildPlan));
  }

  /**
   * The plan of the subjects of {@code request} that are not excluded, see {@link ModPlanRefactoring#isExcluded}; an excluded expression
   * stays, also the selected one, and the constant is created anyway.
   * <p>
   * For example, for {@code "excluded literal text"} selected in {@code Main} and found in {@code Other}
   * <pre>{@code
   * class Main { String main = "excluded literal text"; }
   * class Other { String other = "excluded literal text"; }
   * }</pre>
   * with the name {@code GREETING} and the literal of {@code Other} excluded, the plan writes
   * <pre>{@code
   * class Main {
   *   public static final String GREETING = "excluded literal text";
   *   String main = GREETING;
   * }
   * }</pre>
   * and {@code Other} stays.
   */
  private @NotNull ModPlan buildPlan(@NotNull ModPlanRequest request) {
    ToFieldContext.ExpressionContext context = findContext(request);
    if (context == null) return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, (PsiElement)null, null);
    PsiExpression selectedExpression = context.selectedExpr();
    Project project = request.project();
    ModPlanOptionValues values = request.optionValues();
    String name = values.has(CONSTANT_NAME) ? values.get(CONSTANT_NAME) : suggestName(context);
    String nameError = findNameError(project, name);
    if (nameError != null) {
      return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, selectedExpression, nameError);
    }

    PsiClass targetClass = context.parentClass();
    ModPlanConflicts.Builder conflicts = ModPlanConflicts.builder();
    PsiField existingField = targetClass.findFieldByName(name, true);
    if (existingField != null) {
      PsiClass aClass = existingField.getContainingClass();
      if (aClass == null) {
        return new ModPlan.RefusedPlan(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, selectedExpression, null);
      }
      String className = aClass.getQualifiedName();
      conflicts.broken(existingField, RefactoringBundle.message("field.exists", name, className));
    }

    SmartPsiElementPointer<PsiClass> targetClassPointer = SmartPointerManager.createPointer(targetClass);
    PsiFile targetFile = selectedExpression.getContainingFile();
    List<PsiElement> targetFileExpressions = new ArrayList<>(List.of(selectedExpression));
    boolean replacesSelectedExpression = true;
    List<ModPlanEdit> otherFileEdits = new ArrayList<>();
    Set<PsiImportStaticStatement> keptImports = new HashSet<>();
    List<SmartPsiFileRange> usages = new ArrayList<>();
    List<PsiExpression> replacedExpressions = new ArrayList<>();
    List<PsiElement> subjects = findSubjectElements(request);
    if (myDuplicateFinder != null) {
      for (PsiExpression duplicate : myDuplicateFinder.apply(selectedExpression)) {
        if (duplicate != selectedExpression) subjects.add(duplicate);
      }
    }
    for (PsiElement subject : subjects) {
      SmartPsiFileRange usage = SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(subject.getContainingFile(),
                                                                                                        subject.getTextRange());
      if (ModPlanRefactoring.isExcluded(request, usage)) {
        if (subject == selectedExpression) replacesSelectedExpression = false;
        continue;
      }
      usages.add(usage);
      replacedExpressions.add((PsiExpression)subject);
      if (subject == selectedExpression) continue;
      boolean referable = canReferToClass(subject, targetClass);
      if (!referable) {
        conflicts.broken(subject, StringUtil.capitalize(JavaRefactoringBundle.message(
          "0.will.be.inaccessible.from.1", RefactoringUIUtil.getDescription(targetClass, true),
          RefactoringUIUtil.getDescription(ConflictsUtil.getContainer(subject), true))));
      }
      if (subject.getContainingFile() == targetFile) {
        targetFileExpressions.add(subject);
      }
      else if (referable) {
        boolean qualified = !isReachedBySimpleName(subject, name, targetClass);
        // The name resolves to nothing in the copy, where the constant does not exist, so the import cleanup takes the import for unused.
        PsiImportStaticStatement staticImport = qualified ? null : findStaticImport(subject, name, targetClass);
        if (staticImport != null && keptImports.add(staticImport)) {
          otherFileEdits.add(ModPlanOptimizeImportsListener.keepImportEdit(staticImport));
        }
        otherFileEdits.add(ModPlanEdit.update(subject, copy -> {
          PsiClass physicalTargetClass = targetClassPointer.getElement();
          if (physicalTargetClass == null) return;
          JavaIntroduceFieldModCommandServiceImpl.markForReplacement(copy);
          RefactoringUtil.replaceOccurenceWithFieldRef((PsiExpression)copy, name, true, qualified, physicalTargetClass);
        }));
      }
    }

    String visibility = CONSTANT_HELPER.getVisibility(replacedExpressions.toArray(PsiExpression.EMPTY_ARRAY), targetClass);
    List<ModPlanEdit> edits = new ArrayList<>();
    boolean finalReplacesSelectedExpression = replacesSelectedExpression;
    edits.add(ModPlanEdit.update(targetFileExpressions, copies -> {
      if (!(CONSTANT_EXTRACTOR.getContext(copies.getFirst().getContainingFile(), (PsiExpression)copies.getFirst())
              instanceof ToFieldContext.ExpressionContext copyContext)) {
        return;
      }
      PsiExpression[] occurrences = (finalReplacesSelectedExpression ? copies : copies.subList(1, copies.size()))
        .toArray(PsiExpression.EMPTY_ARRAY);
      JavaIntroduceFieldModCommandServiceImpl.markForReplacement(copyContext);
      //noinspection MagicConstant
      CONSTANT_EXTRACTOR.extractField(copyContext, InitializationPlace.IN_FIELD_DECLARATION, true, createOccurrenceManager(occurrences),
                                      name, visibility);
    }));
    edits.addAll(otherFileEdits);
    return ModPlan.createPlan(edits, conflicts.build(), IntroduceConstantHelper.getRefactoringNameText(), HelpID.INTRODUCE_CONSTANT,
                              selectedExpression, false, usages);
  }

  /** @return the context of the selected expression, the first subject; null if a subject is gone or the constant cannot be introduced */
  private static @Nullable ToFieldContext.ExpressionContext findContext(@NotNull ModPlanRequest request) {
    List<PsiElement> subjects = findSubjectElements(request);
    if (subjects.size() != request.subjects().size() || !(subjects.getFirst() instanceof PsiExpression selectedExpression)) return null;
    return CONSTANT_EXTRACTOR.getContext(selectedExpression.getContainingFile(), selectedExpression)
             instanceof ToFieldContext.ExpressionContext context ? context : null;
  }

  private static @NotNull List<PsiElement> findSubjectElements(@NotNull ModPlanRequest request) {
    List<PsiElement> elements = new ArrayList<>();
    request.subjects().forEach(subject -> {
      if (subject.element() instanceof PsiExpression expression) elements.add(expression);
    });
    return elements;
  }

  /** @return the first name that {@link IntroduceConstantDialog} suggests for the constant of {@code context} */
  private static @NotNull String suggestName(@NotNull ToFieldContext.ExpressionContext context) {
    PsiExpression expression = context.selectedExpr();
    String[] names = IntroduceConstantDialog.createNameSuggestionGenerator(
        null, expression, JavaCodeStyleManager.getInstance(expression.getProject()), null, context.parentClass())
      .getSuggestedNameInfo(context.tempType()).names;
    return names.length > 0 ? names[0] : "";
  }

  /** @return the error that {@link IntroduceConstantDialog} shows for {@code name}; null if the name is valid */
  private static @Nullable String findNameError(@NotNull Project project, @NotNull String name) {
    if (name.isEmpty()) return RefactoringBundle.message("no.field.name.specified");
    if (!PsiNameHelper.getInstance(project).isIdentifier(name)) return RefactoringMessageUtil.getIncorrectIdentifierMessage(name);
    return null;
  }

  /**
   * @return whether {@code name} at {@code expression} will resolve to the new constant of {@code targetClass}, as
   * {@link RefactoringUtil#replaceOccurenceWithFieldRef(PsiExpression, PsiField, PsiClass)} checks after the constant is created: nothing
   * else of the name is visible there, and a class around {@code expression} inherits the constant, or a static import of the file
   * imports it.
   * <p>
   * For example, with the new constant {@code STATIC_IMPORT_TEXT} of {@code p.A}, both literals of
   * <pre>{@code
   * import static p.A.*;
   * class OnDemand { String onDemand = "static import text"; }
   *
   * import static p.A.STATIC_IMPORT_TEXT;
   * class ByName { String byName = "static import text"; }
   * }</pre>
   * are reached by the simple name and become {@code STATIC_IMPORT_TEXT}; a subclass of {@code A} is reached by inheritance, as
   * {@code C} of the class example.
   */
  private static boolean isReachedBySimpleName(@NotNull PsiElement expression, @NotNull String name, @NotNull PsiClass targetClass) {
    PsiResolveHelper resolveHelper = JavaPsiFacade.getInstance(expression.getProject()).getResolveHelper();
    if (resolveHelper.resolveAccessibleReferencedVariable(name, expression) != null) return false;
    for (PsiClass aClass = PsiTreeUtil.getParentOfType(expression, PsiClass.class); aClass != null;
         aClass = PsiTreeUtil.getParentOfType(aClass, PsiClass.class)) {
      if (aClass.isInheritor(targetClass, true)) return true;
    }
    return findStaticImport(expression, name, targetClass) != null;
  }

  /**
   * @return whether the code at {@code expression} can refer to {@code targetClass}: from inside it, or by its qualified name, which
   * resolves to it there and is accessible; an anonymous, local or implicit class has no such name
   * <p>
   * For example, the literal of {@code q.B} cannot refer to the package-private {@code p.A}, and the literal of {@code B} cannot refer to
   * the anonymous class of {@code A}:
   * <pre>{@code
   * package p; class A { String a = "text"; }
   * package q; class B { String b = "text"; }
   *
   * class A { Runnable r = new Runnable() { public void run() { System.out.println("text"); } }; }
   * class B { String b = "text"; }
   * }</pre>
   */
  private static boolean canReferToClass(@NotNull PsiElement expression, @NotNull PsiClass targetClass) {
    if (PsiTreeUtil.isAncestor(targetClass, expression, false)) return true;
    String qualifiedName = targetClass.getQualifiedName();
    if (qualifiedName == null || targetClass instanceof PsiImplicitClass) return false;
    JavaPsiFacade facade = JavaPsiFacade.getInstance(expression.getProject());
    if (!targetClass.getManager().areElementsEquivalent(facade.findClass(qualifiedName, expression.getResolveScope()), targetClass)) {
      return false;
    }
    for (PsiClass aClass = targetClass; aClass != null; aClass = aClass.getContainingClass()) {
      if (!facade.getResolveHelper().isAccessible(aClass, expression, null)) return false;
    }
    return true;
  }

  /**
   * @return the static import of the file of {@code expression} that will import the new constant {@code name} of {@code targetClass}:
   * on demand from the class or an inheritor, or by the name; null if there is none
   */
  private static @Nullable PsiImportStaticStatement findStaticImport(@NotNull PsiElement expression,
                                                                     @NotNull String name,
                                                                     @NotNull PsiClass targetClass) {
    PsiImportList importList = expression.getContainingFile() instanceof PsiJavaFile javaFile ? javaFile.getImportList() : null;
    if (importList == null) return null;
    for (PsiImportStaticStatement staticImport : importList.getImportStaticStatements()) {
      if (!staticImport.isOnDemand() && !name.equals(staticImport.getReferenceName())) continue;
      PsiClass importedClass = staticImport.resolveTargetClass();
      if (importedClass != null && InheritanceUtil.isInheritorOrSelf(importedClass, targetClass, true)) return staticImport;
    }
    return null;
  }

  /** @return the occurrence manager of exactly {@code occurrences}, as the legacy fix gave the handler the duplicates it found */
  private static @NotNull OccurrenceManager createOccurrenceManager(PsiExpression @NotNull [] occurrences) {
    return new BaseOccurrenceManager(_ -> true) {
      @Override
      protected PsiExpression @NotNull [] defaultOccurrences() {
        return occurrences;
      }

      @Override
      protected PsiExpression @NotNull [] findOccurrences() {
        return occurrences;
      }
    };
  }
}
