// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.resolve;

import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaResolveResult;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.ResolveState;
import com.intellij.psi.impl.light.LightField;
import com.intellij.psi.infos.ClassCandidateInfo;
import com.intellij.psi.scope.JavaScopeProcessorEvent;
import com.intellij.psi.scope.NameHint;
import com.intellij.psi.scope.PsiScopeProcessor;
import com.intellij.psi.scope.util.PsiScopesUtil;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a short name at a place means once an element has that name, found before the element has it: the code as it is sees the element
 * under its old name only. The walk of the resolve offers the element under the new name, and the processor of Java decides what the name
 * means, in its order: the inner scopes first, a class with its supertypes, then the file with its own classes, its single imports, its
 * package and its imports on demand. Nothing is written.
 */
@ApiStatus.Internal
public final class ResolveAfterChangeUtil {
  private static final int INNER = 0;
  private static final int FILE = 1;
  private static final int PACKAGE = 2;
  private static final int ON_DEMAND = 3;
  private static final int NOWHERE = 4;

  private ResolveAfterChangeUtil() {
  }

  /**
   * What the new name means at a place. The examples rename the class {@code p.Old} to {@code New} and resolve {@code New} at the
   * reference {@code Old o} of {@code q/Use.java}.
   */
  public static final class Target {
    public enum Kind {
      /**
       * The element under its new name.
       * <pre>{@code
       * package q; import p.*; class Use { Old o; }
       * }</pre>
       */
      CHANGED,
      /**
       * Another element, which the resolve finds first, see {@link #element()} and {@link #fileContext()}. Here it is the member class
       * {@code Use.New}:
       * <pre>{@code
       * package q; import p.*; class Use { Old o; class New {} }
       * }</pre>
       */
      OTHER,
      /**
       * Several elements that no one of them hides, see {@link #elements()}. The renamed element may be one of them. Here they are
       * {@code p.Old} and {@code r.New}:
       * <pre>{@code
       * package q; import p.*; import r.*; class Use { Old o; }
       * }</pre>
       */
      AMBIGUOUS,
      /**
       * Nothing: the place does not see the element under the new name, and nothing else has the name there. Here the file has no import
       * of {@code p}:
       * <pre>{@code
       * package q; class Use { p.Old o; }
       * }</pre>
       */
      NONE
    }

    private static final Target NOTHING = new Target(Kind.NONE, Collections.emptyList(), null);

    private final @NotNull Kind myKind;
    private final @NotNull @Unmodifiable List<PsiElement> myElements;
    private final @Nullable PsiElement myFileContext;

    private Target(@NotNull Kind kind, @NotNull @Unmodifiable List<PsiElement> elements, @Nullable PsiElement fileContext) {
      myKind = kind;
      myElements = elements;
      myFileContext = fileContext;
    }

    public @NotNull Kind kind() {
      return myKind;
    }

    /** @return the other element of {@link Kind#OTHER}; null for another kind */
    public @Nullable PsiElement element() {
      return myKind == Kind.OTHER ? myElements.get(0) : null;
    }

    /** @return the elements of {@link Kind#AMBIGUOUS}, the renamed one among them; the one of {@link Kind#OTHER}; none for another kind */
    public @NotNull @Unmodifiable List<PsiElement> elements() {
      return myElements;
    }

    /** @return the import that gives the other element of {@link Kind#OTHER}; null if the place sees it without one */
    public @Nullable PsiElement fileContext() {
      return myFileContext;
    }
  }

  /**
   * The resolve offers {@code view} instead of the class to change and instead of its changed copy. It skips the imports that
   * {@link ChangedClassView#getIgnoredImports} holds: the change deletes them. The rename of {@code pack1.MyList} to {@code List} deletes
   * the single import of {@code java.util.List}, so {@code List} at {@code MyList myList} means the renamed class:
   * <pre>{@code
   * package pack2;
   * import java.util.List;
   * import pack1.*;
   * class Usage { void m() { List list = null; MyList myList = null; } }
   * }</pre>
   * With no ignored import, the result is {@link Target.Kind#OTHER}, {@code java.util.List} of the single import. See {@link Target.Kind}
   * for the other results.
   *
   * @return what a short class reference of the new name of {@code view} at {@code place} resolves to after the change
   */
  @RequiresReadLock
  public static @NotNull Target resolveClass(@NotNull ChangedClassView view, @NotNull PsiElement place) {
    String newName = view.getName();
    PsiJavaCodeReferenceElement reference = referenceAt(newName, place);
    if (reference == null) return Target.NOTHING;
    Collection<? extends PsiImportStatementBase> ignoredImports = view.getIgnoredImports();
    boolean moved = view.isMoved();
    PsiFile placeFile = FileContextUtil.getContextFile(reference);
    Map<PsiElement, Integer> levels = new HashMap<>();
    ClassResolverProcessor processor = new ClassResolverProcessor(newName, reference, reference.getContainingFile()) {
      private PsiElement myFileContext;

      @Override
      public void handleEvent(@NotNull PsiScopeProcessor.Event event, Object associated) {
        super.handleEvent(event, associated);
        if (event == JavaScopeProcessorEvent.SET_CURRENT_FILE_CONTEXT) {
          myFileContext = (PsiElement)associated;
        }
      }

      @Override
      public boolean execute(@NotNull PsiElement element, @NotNull ResolveState state) {
        if (myFileContext != null && ignoredImports.contains(myFileContext)) return true;
        boolean original = view.isOriginalClass(element);
        if (!moved || !(element instanceof PsiClass)) return super.execute(original ? view : element, state);
        if (original && !isOfferedAfterMove(view, element, myFileContext, placeFile)) return true;
        PsiElement offered = original ? view : element;
        levels.putIfAbsent(offered, levelOf(element, myFileContext, placeFile));
        return super.execute(offered, state);
      }

      // The class to rename has its old name yet: without the hint the walk offers it too.
      @Override
      public <T> T getHint(@NotNull Key<T> hintKey) {
        return hintKey == NameHint.KEY ? null : super.getHint(hintKey);
      }
    };
    PsiScopesUtil.resolveAndWalk(processor, reference, null);
    JavaResolveResult[] results = processor.getResult();
    if (moved) results = showMovedClass(view, results, levels, placeFile);
    return targetOf(results, view.getOriginalClass(), view);
  }

  private static boolean isOfferedAfterMove(@NotNull ChangedClassView view,
                                            @NotNull PsiElement element,
                                            @Nullable PsiElement fileContext,
                                            @Nullable PsiFile placeFile) {
    if (fileContext instanceof PsiImportStatementBase) return !((PsiImportStatementBase)fileContext).isOnDemand();
    return fileContext == null && placeFile != null && isOwnClass(element, placeFile) && view.isMovedFile(placeFile);
  }

  private static boolean isOwnClass(@NotNull PsiElement element, @NotNull PsiFile placeFile) {
    PsiFile file = element.getContainingFile();
    return file != null && file.getOriginalFile() == placeFile.getOriginalFile();
  }

  private static int levelOf(@NotNull PsiElement element, @Nullable PsiElement fileContext, @Nullable PsiFile placeFile) {
    if (fileContext instanceof PsiImportStatementBase) return ((PsiImportStatementBase)fileContext).isOnDemand() ? ON_DEMAND : FILE;
    PsiClass aClass = (PsiClass)element;
    if (aClass.getContainingClass() != null) return INNER;
    if (placeFile == null) return ON_DEMAND;
    if (isOwnClass(aClass, placeFile)) return FILE;
    String qualifiedName = aClass.getQualifiedName();
    if (qualifiedName != null && placeFile instanceof PsiJavaFile &&
        StringUtil.getPackageName(qualifiedName).equals(((PsiJavaFile)placeFile).getPackageName())) {
      return PACKAGE;
    }
    return ON_DEMAND;
  }

  private static JavaResolveResult @NotNull [] showMovedClass(@NotNull ChangedClassView view,
                                                              JavaResolveResult @NotNull [] results,
                                                              @NotNull Map<PsiElement, Integer> levels,
                                                              @Nullable PsiFile placeFile) {
    int shown = shownLevel(view, placeFile);
    if (shown == NOWHERE) return results;
    int walked = NOWHERE;
    for (JavaResolveResult result : results) {
      walked = Math.min(walked, levels.getOrDefault(result.getElement(), INNER));
    }
    if (walked < shown || walked == shown && shown == PACKAGE) return results;
    JavaResolveResult movedResult = new ClassCandidateInfo(view, PsiSubstitutor.EMPTY);
    return walked > shown ? new JavaResolveResult[]{movedResult} : ArrayUtil.append(results, movedResult);
  }

  private static int shownLevel(@NotNull ChangedClassView view, @Nullable PsiFile placeFile) {
    if (!(placeFile instanceof PsiJavaFile)) return NOWHERE;
    PsiJavaFile javaFile = (PsiJavaFile)placeFile;
    String packageAfterMove = view.isMovedFile(javaFile) ? view.getTargetPackage() : javaFile.getPackageName();
    if (packageAfterMove.equals(view.getTargetPackage())) return PACKAGE;
    PsiImportList importList = javaFile.getImportList();
    return importList != null && importList.findOnDemandImportStatement(view.getTargetPackage()) != null ? ON_DEMAND : NOWHERE;
  }

  /**
   * @return what a short reference of {@code newName} at {@code place} resolves to as a variable once {@code toRename} has the name
   */
  @RequiresReadLock
  public static @NotNull Target resolveField(@NotNull PsiField toRename, @NotNull String newName, @NotNull PsiElement place) {
    PsiJavaCodeReferenceElement reference = referenceAt(newName, place);
    PsiClass containingClass = toRename.getContainingClass();
    if (reference == null || containingClass == null) return Target.NOTHING;
    PsiField renamedView = new LightField(toRename.getManager(), toRename, containingClass) {
      @Override
      public @NotNull String getName() {
        return newName;
      }
    };
    VariableResolverProcessor processor = new VariableResolverProcessor(reference, reference.getContainingFile()) {
      @Override
      public boolean execute(@NotNull PsiElement element, @NotNull ResolveState state) {
        return super.execute(element == toRename ? renamedView : element, state);
      }

      // The field to rename has its old name yet: without the hint the walk offers it too.
      @Override
      public <T> T getHint(@NotNull Key<T> hintKey) {
        return hintKey == NameHint.KEY ? null : super.getHint(hintKey);
      }
    };
    PsiScopesUtil.resolveAndWalk(processor, reference, null);
    return targetOf(processor.getResult(), toRename, renamedView);
  }

  /**
   * As a call of {@code newName} at {@code place} looks for its method, JLS 15.12.1: in the innermost enclosing class that has a method of
   * the name, its own or inherited. A class that inherits a method to rename has the name too.
   * <pre>{@code
   * class Base { void run() {} }
   * class Outer {
   *   void execute() {}
   *   class Inner extends Base { void f() { run(); } }
   * }
   * // rename Base.run to execute: at run() the result is Inner, not Outer
   * }</pre>
   *
   * @param toRename the methods that get the name
   * @return the innermost enclosing class of {@code place} that has a method of {@code newName} after the rename; null if there is none
   */
  @RequiresReadLock
  public static @Nullable PsiClass findMethodClass(@NotNull Collection<? extends PsiMethod> toRename,
                                                   @NotNull String newName,
                                                   @NotNull PsiElement place) {
    PsiClass aClass = PsiTreeUtil.getContextOfType(place, PsiClass.class, false);
    while (aClass != null && aClass.findMethodsByName(newName, true).length == 0 && !inheritsAny(aClass, toRename)) {
      aClass = PsiTreeUtil.getContextOfType(aClass, PsiClass.class, true);
    }
    return aClass;
  }

  private static boolean inheritsAny(@NotNull PsiClass aClass, @NotNull Collection<? extends PsiMethod> methods) {
    for (PsiMethod method : methods) {
      if (InheritanceUtil.isInheritorOrSelf(aClass, method.getContainingClass(), true)) return true;
    }
    return false;
  }

  private static @Nullable PsiJavaCodeReferenceElement referenceAt(@NotNull String name, @NotNull PsiElement place) {
    try {
      return JavaPsiFacade.getInstance(place.getProject()).getParserFacade().createReferenceFromText(name, place);
    }
    catch (IncorrectOperationException e) {
      return null;
    }
  }

  /**
   * @param renamedView the view of {@code toRename} under the new name, which the resolve offered instead of it
   * @return the target of {@code results}; in {@link Target#elements()} the view is {@code toRename} again
   */
  private static @NotNull Target targetOf(JavaResolveResult @NotNull [] results, @NotNull PsiElement toRename, @NotNull PsiElement renamedView) {
    if (results.length == 0) return Target.NOTHING;
    if (results.length > 1) {
      List<PsiElement> elements = ContainerUtil.map(results, result -> result.getElement() == renamedView ? toRename : result.getElement());
      return new Target(Target.Kind.AMBIGUOUS, elements, null);
    }
    JavaResolveResult result = results[0];
    PsiElement element = result.getElement();
    if (element == renamedView) return new Target(Target.Kind.CHANGED, Collections.emptyList(), null);
    if (element == null) return Target.NOTHING;
    return new Target(Target.Kind.OTHER, Collections.singletonList(element), result.getCurrentFileResolveScope());
  }
}
