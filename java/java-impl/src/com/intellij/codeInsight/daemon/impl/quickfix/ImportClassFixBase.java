// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.quickfix;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.CodeInsightUtil;
import com.intellij.codeInsight.CodeInsightWorkspaceSettings;
import com.intellij.codeInsight.FileModificationService;
import com.intellij.codeInsight.ImportFilter;
import com.intellij.codeInsight.completion.JavaCompletionUtil;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings;
import com.intellij.codeInsight.daemon.QuickFixBundle;
import com.intellij.codeInsight.daemon.impl.ShowAutoImportPass;
import com.intellij.codeInsight.daemon.impl.SilentChangeVetoer;
import com.intellij.codeInsight.daemon.impl.actions.AddImportAction;
import com.intellij.codeInsight.hint.HintManager;
import com.intellij.codeInsight.hint.QuestionAction;
import com.intellij.codeInsight.intention.IntentionActionWithModCommandFallback;
import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInsight.intention.impl.BaseIntentionAction;
import com.intellij.codeInspection.HintAction;
import com.intellij.ide.IdeBundle;
import com.intellij.lang.ImportOptimizer;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.Presentation;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packageDependencies.DependencyRule;
import com.intellij.packageDependencies.DependencyValidationManager;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaResolveResult;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportModuleStatement;
import com.intellij.psi.PsiImportStatement;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiJavaCodeReferenceCodeFragment;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaModuleReference;
import com.intellij.psi.PsiJavaModuleReferenceElement;
import com.intellij.psi.PsiJavaReference;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodReferenceExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiNameHelper;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameterListOwner;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiShortNamesCache;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.util.ThreeState;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.psiutils.ImportUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public abstract class ImportClassFixBase<T extends PsiElement, R extends PsiReference> extends ExpensivePsiIntentionAction
  implements HintAction, PriorityAction, IntentionActionWithModCommandFallback {
  private final @NotNull T myReferenceElement;
  private final @NotNull R myReference;
  private final PsiClass[] myClassesToImport;
  private final boolean myHasUnresolvedImportWhichCanImport;
  private final PsiFile myContainingPsiFile;
  private final boolean myInContent;
  private final ThreeState extensionsAllowToChangeFileSilently;
  private final boolean myNarrowByUsage;

  @RequiresBackgroundThread
  @RequiresReadLock
  protected ImportClassFixBase(@NotNull T referenceElement, @NotNull R reference) {
    this(referenceElement, reference, false);
  }

  /**
   * @param narrowByUsage whether {@link #filterByContext} may also narrow by how the code uses the
   *                      type.
   */
  @RequiresBackgroundThread
  @RequiresReadLock
  protected ImportClassFixBase(@NotNull T referenceElement, @NotNull R reference, boolean narrowByUsage) {
    super(referenceElement.getProject());
    ThreadingAssertions.assertBackgroundThread();
    ThreadingAssertions.assertReadAccess();
    myNarrowByUsage = narrowByUsage;
    myReferenceElement = referenceElement;
    myReference = reference;
    myContainingPsiFile = referenceElement.getContainingFile();
    CalcInfo calcInfo = calcClassesToImport();
    myClassesToImport = calcInfo.classesToImport();
    myInContent = calcInfo.inContent();
    extensionsAllowToChangeFileSilently = calcInfo.extensionsAllowToChangeFileSilently();
    String firstName;
    myHasUnresolvedImportWhichCanImport = myClassesToImport.length != 0
                                          && (firstName = myClassesToImport[0].getName()) != null
                                          && myContainingPsiFile != null
                                          && hasUnresolvedImportWhichCanImport(myContainingPsiFile, firstName);
  }

  @Override
  public @NotNull Priority getPriority() {
    return PriorityAction.Priority.TOP;
  }

  @Override
  public boolean isAvailable(@NotNull Project project, Editor editor, @NotNull PsiFile psiFile) {
    return isAvailable(project, psiFile);
  }

  public boolean isAvailable(@NotNull Project project, @NotNull PsiFile psiFile) {
    if (myClassesToImport.length == 0) return false;
    return isStillAvailable() && !getClassesToImport(true).isEmpty();
  }

  protected boolean isStillAvailable() {
    if (!isPsiModificationStampChanged()) {
      // optimization: we know nothing was changed since the last isAvailable() call
      return true;
    }
    // ok, something did change. but can we still import? (in case of auto-import there maybe multiple fixes wanting to be executed)
    List<? extends PsiClass> classesToImport = getClassesToImport(true);
    return myContainingPsiFile.isValid() && !classesToImport.isEmpty() && 
           !isClassDefinitelyPositivelyImportedAlready(myContainingPsiFile, classesToImport.getFirst());
  }

  /**
   * @return true if the class candidate name to be imported already present in the import list (maybe some auto-import-fix for another reference did it?)
   * This method is intended to be cheap and resolve-free, because it might be called in EDT.
   * This method is used as an optimization against trying to import the same class several times,
   * so false negatives are fine (returning false even when the class already imported is OK) whereas false positives are bad (don't return true when the class wasn't imported).
   */
  protected boolean isClassDefinitelyPositivelyImportedAlready(@NotNull PsiFile containingFile, @NotNull PsiClass classToImport) {
    return false;
  }

  protected abstract @Nullable String getReferenceName(@NotNull R reference);
  protected abstract PsiElement getReferenceNameElement(@NotNull R reference);
  protected abstract boolean hasTypeParameters(@NotNull R reference);

  public @Unmodifiable @NotNull List<? extends PsiClass> getClassesToImport() {
    return getClassesToImport(false);
  }

  public @Unmodifiable @NotNull List<? extends PsiClass> getClassesToImport(boolean acceptWrongNumberOfTypeParams) {
    if (!acceptWrongNumberOfTypeParams && hasTypeParameters(myReference)) {
      return ContainerUtil.findAll(myClassesToImport, PsiTypeParameterListOwner::hasTypeParameters);
    }
    return Arrays.asList(myClassesToImport);
  }

  protected @NotNull R getReference() {
    return myReference;
  }

  private record CalcInfo(@NotNull PsiClass @NotNull [] classesToImport, ThreeState extensionsAllowToChangeFileSilently, boolean inContent) {}
  @RequiresBackgroundThread
  private CalcInfo calcClassesToImport() {
    PsiFile psiFile = myContainingPsiFile;
    VirtualFile virtualFile = psiFile == null ? null : psiFile.getVirtualFile();
    Project project = psiFile == null ? null : psiFile.getProject();
    boolean myInContent = virtualFile != null && ModuleUtilCore.projectContainsFile(project, virtualFile, false);
    ThreeState extensionsAllowToChangeFileSilently = virtualFile == null ? ThreeState.UNSURE : SilentChangeVetoer.extensionsAllowToChangeFileSilently(project, virtualFile);
    CalcInfo empty = new CalcInfo(PsiClass.EMPTY_ARRAY, extensionsAllowToChangeFileSilently, myInContent);
    if (psiFile == null) {
      return empty;
    }
    PsiElement referenceElement;
    if (!myReferenceElement.isValid() || (referenceElement = myReference.getElement()) != myReferenceElement && !referenceElement.isValid()) {
      return empty;
    }
    if (myReference instanceof PsiJavaReference ref) {
      JavaResolveResult result = ref.advancedResolve(true);
      PsiElement element = result.getElement();
      // already imported
      // can happen when e.g., class name happened to be in a method position
      if (element instanceof PsiClass && (result.isValidResult() || result.getCurrentFileResolveScope() instanceof PsiImportStatement)) {
        return empty;
      }
    }

    String name = getReferenceName(myReference);
    PsiElement parent = myReferenceElement.getParent();
    if (name == null ||
        !canReferenceClass(myReference) ||
        parent instanceof PsiNewExpression newExpression && newExpression.getQualifier() != null) {
      return empty;
    }

    if (parent instanceof PsiReferenceExpression ref) {
      PsiExpression expression = ref.getQualifierExpression();
      if (expression != null && expression != myReferenceElement) {
        return empty;
      }
    }

    if (psiFile instanceof PsiJavaCodeReferenceCodeFragment ref && !ref.isClassesAccepted()) {
      return empty;
    }

    GlobalSearchScope scope = psiFile.getResolveScope();
    PsiClass[] classes = PsiShortNamesCache.getInstance(project).getClassesByName(name, scope);
    if (classes.length == 0) {
      return empty;
    }
    List<PsiClass> classList = new ArrayList<>(classes.length);
    boolean isAnnotationReference = myReferenceElement.getParent() instanceof PsiAnnotation;
    for (PsiClass aClass : classes) {
      if (isAnnotationReference && !aClass.isAnnotationType()) continue;
      if (qualifiedNameAllowsAutoImport(psiFile, aClass)) {
        classList.add(aClass);
      }
    }
    boolean anyAccessibleFound = ContainerUtil.exists(classList, aClass -> isAccessible(aClass, myReferenceElement));
    JavaPsiFacade facade = JavaPsiFacade.getInstance(project);
    classList.removeIf(aClass -> (anyAccessibleFound ||
                                  !BaseIntentionAction.canModify(aClass) ||
                                  facade.arePackagesTheSame(aClass, myReferenceElement) ||
                                  PsiTreeUtil.getParentOfType(aClass, PsiImplicitClass.class) != null) &&
                                 !isAccessible(aClass, myReferenceElement));
    boolean needsStatic = !(parent instanceof PsiMethodReferenceExpression);
    filterByRequiredMemberName(classList, needsStatic);

    Collection<PsiClass> filtered = filterByContext(classList, myReferenceElement);
    if (!filtered.isEmpty()) {
      classList = new ArrayList<>(filtered);
    }

    filterByPackageName(classList, psiFile);

    filterAlreadyImportedButUnresolved(classList, psiFile);

    if (classList.isEmpty() || isReferenceNameForbiddenForAutoImport()) {
      classes = PsiClass.EMPTY_ARRAY;
    }
    else {
      if (classList.size() > 1) {
        reduceSuggestedClassesBasedOnDependencyRuleViolation(classList, psiFile);
      }

      classes = classList.toArray(PsiClass.EMPTY_ARRAY);
      CodeInsightUtil.sortIdenticalShortNamedMembers(classes, myReference);
    }
    return new CalcInfo(classes, extensionsAllowToChangeFileSilently, myInContent);
  }

  public static boolean qualifiedNameAllowsAutoImport(@NotNull PsiFile placeFile, @NotNull PsiClass aClass) {
    if (JavaCompletionUtil.isInExcludedPackage(aClass, false)) {
      return false;
    }
    String qName = aClass.getQualifiedName();
    if (qName != null) { //filter local classes
      if (qName.indexOf('.') == -1 || !PsiNameHelper.getInstance(placeFile.getProject()).isQualifiedName(qName)) return false;
      return ImportFilter.shouldImport(placeFile, qName);
    }
    return false;
  }

  private void filterByPackageName(@NotNull Collection<? extends PsiClass> classList, @NotNull PsiFile psiFile) {
    String qualifiedName = getQualifiedName(myReferenceElement);
    String packageName = StringUtil.getPackageName(qualifiedName);
    if (!packageName.isEmpty() &&
        psiFile instanceof PsiJavaFile javaFile &&
        !ImportUtils.createImplicitImportChecker(javaFile).isImplicitlyImported(qualifiedName, false)) {
      classList.removeIf(aClass -> {
        String classQualifiedName = aClass.getQualifiedName();
        return classQualifiedName != null && !packageName.equals(StringUtil.getPackageName(classQualifiedName));
      });
    }
  }

  protected boolean canReferenceClass(@NotNull R ref) {
    return true;
  }

  private void filterByRequiredMemberName(@NotNull List<PsiClass> classList, boolean needsStatic) {
    String memberName = getRequiredMemberName(myReferenceElement);
    if (memberName == null) {
      return;
    }
    List<PsiClass> toRemove = new ArrayList<>();
    for (PsiClass aClass : classList) {
      if (!hasMember(needsStatic, aClass, memberName)) {
        toRemove.add(aClass);
      }
    }
    //if all of them don't contain member, let's keep as is to create this member in the future
    if (classList.size() != toRemove.size()) {
      classList.removeAll(toRemove);
    }
  }

  private boolean hasMember(boolean needsStatic, @NotNull PsiClass psiClass, @NotNull String memberName) {
    PsiField field = psiClass.findFieldByName(memberName, true);
    if (field != null && (!needsStatic || field.hasModifierProperty(PsiModifier.STATIC)) && isAccessible(field, myReferenceElement)) {
      return true;
    }

    PsiClass inner = psiClass.findInnerClassByName(memberName, true);
    if (inner != null && isAccessible(inner, myReferenceElement)) return true;

    for (PsiMethod method : psiClass.findMethodsByName(memberName, true)) {
      if ((!needsStatic || method.hasModifierProperty(PsiModifier.STATIC)) && isAccessible(method, myReferenceElement)) return true;
    }
    return false;
  }

  private static void filterAlreadyImportedButUnresolved(@NotNull Collection<? extends PsiClass> list, @NotNull PsiFile containingFile) {
    if (!(containingFile instanceof PsiJavaFile javaFile)) return;
    PsiImportList importList = javaFile.getImportList();
    PsiImportStatementBase[] importStatements = importList == null ? PsiImportStatementBase.EMPTY_ARRAY : importList.getAllImportStatements();
    Set<String> unresolvedImports = new HashSet<>(importStatements.length);
    for (PsiImportStatementBase statement : importStatements) {
      if (statement instanceof PsiImportModuleStatement importModuleStatement) {
        PsiJavaModuleReferenceElement refElement = importModuleStatement.getModuleReference();
        if (refElement != null) {
          PsiJavaModuleReference ref = refElement.getReference();
          if (ref != null && ref.resolve() == null) unresolvedImports.add(importModuleStatement.getReferenceName());
        }
      } else {
        PsiJavaCodeReferenceElement ref = statement.getImportReference();
        String name = ref == null ? null : ref.getReferenceName();
        if (name != null && ref.resolve() == null) unresolvedImports.add(name);
      }
    }
    if (unresolvedImports.isEmpty()) return;
    list.removeIf(aClass -> {
      String className = aClass.getName();
      return className != null && unresolvedImports.contains(className);
    });
  }

  protected @Nullable String getRequiredMemberName(@NotNull T referenceElement) {
    return null;
  }

  protected @Unmodifiable @NotNull Collection<PsiClass> filterByContext(@NotNull Collection<PsiClass> candidates, @NotNull T referenceElement) {
    return candidates;
  }

  /** Whether the fix was built to narrow its candidates by how the code uses the type as well. */
  protected final boolean isNarrowByUsage() {
    return myNarrowByUsage;
  }

  protected abstract boolean isAccessible(@NotNull PsiMember member, @NotNull T referenceElement);

  protected abstract String getQualifiedName(@NotNull T referenceElement);

  protected static @Unmodifiable @NotNull Collection<PsiClass> filterAssignableFrom(@NotNull PsiType type, @NotNull Collection<PsiClass> candidates) {
    PsiClass actualClass = PsiUtil.resolveClassInClassTypeOnly(type);
    if (actualClass != null) {
      return ContainerUtil.findAll(candidates, psiClass -> InheritanceUtil.isInheritorOrSelf(actualClass, psiClass, true));
    }
    return candidates;
  }

  protected static @NotNull Collection<PsiClass> filterBySuperMethods(@NotNull PsiParameter parameter, @NotNull Collection<PsiClass> candidates) {
    PsiElement parent = parameter.getParent();
    if (parent instanceof PsiParameterList) {
      PsiElement granny = parent.getParent();
      if (granny instanceof PsiMethod method && method.getModifierList().hasAnnotation(CommonClassNames.JAVA_LANG_OVERRIDE)) {
        PsiClass aClass = method.getContainingClass();
        Set<PsiClass> probableTypes = new HashSet<>();
        InheritanceUtil.processSupers(aClass, false, psiClass -> {
          for (PsiMethod psiMethod : psiClass.findMethodsByName(method.getName(), false)) {
            for (PsiParameter psiParameter : psiMethod.getParameterList().getParameters()) {
              ContainerUtil.addIfNotNull(probableTypes, PsiUtil.resolveClassInClassTypeOnly(psiParameter.getType()));
            }
          }
          return true;
        });
        List<PsiClass> filtered = ContainerUtil.filter(candidates, psiClass -> probableTypes.contains(psiClass));
        if (!filtered.isEmpty()) {
          return filtered;
        }
      }
    }
    return candidates;
  }

  /**
   * The result of the import class operation
   */
  public enum Result {
    /**
     * The class import popup was shown (because e.g., the reference was ambiguous)
     */
    POPUP_SHOWN,
    /**
     * The class was auto-imported silently, no popup was shown
     */
    CLASS_AUTO_IMPORTED,
    /**
     * The popup was not shown for some reason (e.g., the referenced class was not found) and the class was not imported
     */
    POPUP_NOT_SHOWN
  }

  @RequiresEdt
  public @NotNull Result doFix(@NotNull Editor editor, boolean allowPopup, boolean allowCaretNearRef, boolean mayAddUnambiguousImportsSilently) {
    ThreadingAssertions.assertEventDispatchThread();
    List<? extends PsiClass> result = getClassesToImport();
    PsiClass[] classes = result.toArray(PsiClass.EMPTY_ARRAY);
    if (classes.length == 0) return Result.POPUP_NOT_SHOWN;

    PsiFile psiFile = myContainingPsiFile;
    if (psiFile == null || !psiFile.isValid()) return Result.POPUP_NOT_SHOWN;
    Project project = psiFile.getProject();
    if (!isStillAvailable()) return Result.POPUP_NOT_SHOWN;

    QuestionAction action = createAddImportAction(classes, project, editor);

    boolean canImportHere = true;
    if (classes.length == 1 &&
        (canImportHere = canImportHere(allowCaretNearRef, editor)) &&
        mayAddUnambiguousImportsSilently &&
        !autoImportWillInsertUnexpectedCharacters(classes[0])) {
      CommandProcessor.getInstance().runUndoTransparentAction(() -> action.execute());
      return Result.CLASS_AUTO_IMPORTED;
    }

    if (allowPopup && canImportHere) {
      String referenceName = getReferenceName(myReference);
      if (ImportHintDismissalTracker.isDismissed(editor, myReferenceElement, referenceName)) {
        return Result.POPUP_NOT_SHOWN;
      }
      if (!ApplicationManager.getApplication().isUnitTestMode() && !HintManager.getInstance().hasShownHintsThatWillHideByOtherHint(true)) {
        String hintText = ShowAutoImportPass.getMessage(classes.length > 1, IdeBundle.message("go.to.class.kind.text"), classes[0].getQualifiedName());
        ImportHintDismissalTracker.showHint(editor, hintText, getStartOffset(myReferenceElement, myReference),
                                            getEndOffset(myReferenceElement, myReference), action, myReferenceElement, referenceName);
      }
      return Result.POPUP_SHOWN;
    }
    return Result.POPUP_NOT_SHOWN;
  }

  private boolean isReferenceNameForbiddenForAutoImport() {
    try {
      String name = getQualifiedName(myReferenceElement);
      if (name != null) {
        DaemonCodeAnalyzerSettings settings = DaemonCodeAnalyzerSettings.getInstance();
        if (settings == null) return false;
        Pattern pattern = Pattern.compile(settings.NO_AUTO_IMPORT_PATTERN);
        Matcher matcher = pattern.matcher(name);
        if (matcher.matches()) {
          return true;
        }
      }
    }
    catch (PatternSyntaxException e) {
      //ignore
    }
    return false;
  }

  protected int getStartOffset(@NotNull T element, @NotNull R ref) {
    return element.getTextOffset();
  }

  protected int getEndOffset(@NotNull T element, @NotNull R ref) {
    return element.getTextRange().getEndOffset();
  }

  private boolean autoImportWillInsertUnexpectedCharacters(@NotNull PsiClass aClass) {
    PsiClass containingClass = aClass.getContainingClass();
    // when importing inner class, the reference might be qualified with the outer class name, and it can be confusing
    return containingClass != null &&
           !CodeStyle.getSettings(myContainingPsiFile).getCustomSettings(JavaCodeStyleSettings.class).INSERT_INNER_CLASS_IMPORTS;
  }

  private boolean canImportHere(boolean allowCaretNearRef, @NotNull Editor editor) {
    return (allowCaretNearRef || !isCaretNearRef(editor, myReference)) && !myHasUnresolvedImportWhichCanImport;
  }

  protected abstract boolean isQualified(@NotNull R reference);

  @Override
  public boolean showHint(@NotNull Editor editor) {
    if (isQualified(myReference)) {
      return false;
    }
    PsiFile psiFile = myReferenceElement.isValid() && myContainingPsiFile != null && myContainingPsiFile.isValid() ? myContainingPsiFile : null;
    if (psiFile == null) return false;

    boolean mayAddUnambiguousImportsSilently = ShowAutoImportPass.mayAutoImportNow(psiFile, myInContent, extensionsAllowToChangeFileSilently);
    Result result = doFix(editor, true, false, mayAddUnambiguousImportsSilently);
    return result == Result.POPUP_SHOWN || result == Result.CLASS_AUTO_IMPORTED;
  }

  @Override
  public @NotNull String getText() {
    return QuickFixBundle.message("import.class.fix");
  }

  @Override
  public @NotNull String getFamilyName() {
    return QuickFixBundle.message("import.class.fix");
  }

  @Override
  public boolean startInWriteAction() {
    return false;
  }

  protected abstract boolean hasUnresolvedImportWhichCanImport(@NotNull PsiFile psiFile, @NotNull String name);

  private static void reduceSuggestedClassesBasedOnDependencyRuleViolation(@NotNull List<? extends PsiClass> classes, @NotNull PsiFile psiFile) {
    Project project = psiFile.getProject();
    DependencyValidationManager validationManager = DependencyValidationManager.getInstance(project);
    for (int i = classes.size() - 1; i >= 0; i--) {
      PsiClass psiClass = classes.get(i);
      PsiFile targetFile = psiClass.getContainingFile();
      if (targetFile == null) continue;
      DependencyRule[] violated = validationManager.getViolatorDependencyRules(psiFile, targetFile);
      // remove class with violated dependency except the only remaining
      if (violated.length != 0 && (i!=0 || classes.size()>1)) {
        classes.remove(i);
      }
    }
  }

  private boolean isCaretNearRef(@NotNull Editor editor, @NotNull R ref) {
    PsiElement nameElement = getReferenceNameElement(ref);
    if (nameElement == null) return false;
    TextRange range = nameElement.getTextRange();
    int offset = editor.getCaretModel().getOffset();

    return offset == range.getEndOffset();
  }

  @Override
  public void invoke(@NotNull Project project, Editor editor, PsiFile psiFile) {
    if (!FileModificationService.getInstance().prepareFileForWrite(psiFile)) return;
    ApplicationManager.getApplication().runWriteAction(() -> {
      if (!isStillAvailable()) return;
      PsiClass[] classes = getClassesToImport(true).toArray(PsiClass.EMPTY_ARRAY);
      if (classes.length == 0) return;

      AddImportAction action = createAddImportAction(classes, project, editor);
      action.execute();
    });
  }

  protected void bindReference(@NotNull PsiReference reference, @NotNull PsiClass targetClass) {
    reference.bindToElement(targetClass);
  }

  /**
   * @return ImportOptimizer that is ModCommand friendly (can be run from ModCommandAction) if available or null otherwise.
   */
  protected @Nullable ImportOptimizer getModCommandFriendlyImportOptimizer() {
    return null;
  }

  private @NotNull AddImportAction createAddImportAction(PsiClass @NotNull [] classes, @NotNull Project project, @NotNull Editor editor) {
    return new AddImportAction(project, myReference, editor, classes) {
      @Override
      protected void bindReference(@NotNull PsiReference ref, @NotNull PsiClass targetClass) {
        ImportClassFixBase.this.bindReference(ref, targetClass);
      }

      @Override
      protected @Nullable ImportOptimizer getModCommandFriendlyImportOptimizer() {
        ImportOptimizer importOptimizer = super.getModCommandFriendlyImportOptimizer();
        return importOptimizer != null ? importOptimizer : ImportClassFixBase.this.getModCommandFriendlyImportOptimizer();
      }
    };
  }

  @Override
  public @Nullable ModCommandAction getFallbackModCommandAction() {
    return new ImportClassModCommand();
  }

  private class ImportClassModCommand implements ModCommandAction {
    @Override
    public @Nullable Presentation getPresentation(@NotNull ActionContext context) {
      if (myClassesToImport.length == 0) return null;
      return Presentation.of(getText());
    }

    @Override
    public @NotNull ModCommand perform(@NotNull ActionContext context) {
      ImportOptimizer importOptimizer = getModCommandFriendlyImportOptimizer();
      List<? extends PsiClass> classes = getClassesToImport();
      List<ModCommandAction> actions = classes.stream()
        .limit(25)
        .map(cls -> ModCommand.psiUpdateStep(myReferenceElement, Objects.requireNonNull(cls.getQualifiedName()), (ref, updater) -> {
          PsiReference reference = ref.getReference();
          if (reference == null) {
            return;
          }
          bindReference(reference, cls);
          if (importOptimizer != null &&
              CodeInsightWorkspaceSettings.getInstance(myProject).isOptimizeImportsOnTheFly()) {
            importOptimizer.processFile(updater.getPsiFile()).run();
          }
        }))
        .toList();
      return ModCommand.chooseAction(QuickFixBundle.message("class.to.import.chooser.title"), actions);
    }

    @Override
    public @NotNull String getFamilyName() {
      return ImportClassFixBase.this.getFamilyName();
    }
  }
}
