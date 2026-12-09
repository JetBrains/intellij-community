// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.quickfix;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.intention.impl.AddSingleMemberStaticImportAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiPackageStatement;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.codeStyle.PackageEntryTable;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Adds the imports that a Java file is missing, as the editor quick fixes do, but with no editor and no caret.
 */
@ApiStatus.Internal
public final class JavaMissingImports {
  private JavaMissingImports() {
  }

  /**
   * What {@link #addMissingImports} found and did.
   * <p>
   * {@code foundNames} describes the file as it came in, so every offset points into that file.
   * {@code remainingNames} holds the short names that still do not resolve after the change.
   */
  public record Result(@NotNull List<FoundName> foundNames, @NotNull ModCommand command, @NotNull Set<String> remainingNames) {
  }

  /**
   * A name that does not resolve, with the offset of its first reference and the declarations that an import binds to.
   * A {@link PsiClass} takes a class import, any other member an {@code import static}.
   */
  public record FoundName(@NotNull String name, int offset, @NotNull List<PsiMember> targets) {
  }

  /**
   * Finds the names of {@code file} that do not resolve, and builds one change that imports every name it can:
   * a name with one candidate, or the first candidate with {@code takeBestCandidate}.
   */
  @RequiresReadLock
  public static @NotNull Result addMissingImports(@NotNull PsiJavaFile file, boolean takeBestCandidate, boolean optimize) {
    Project project = file.getProject();
    CodeStyleSettings projectSettings = CodeStyle.getCustomSettings(file, JavaCodeStyleSettings.class).getContainer();
    Map<String, FoundName> foundNames = new LinkedHashMap<>();
    Set<String> remainingNames = new HashSet<>();
    ModCommand command = ModCommand.psiUpdate(file, copy -> {
      // psiUpdate runs its consumer right away and on this thread, so the local settings cover it.
      CodeStyle.runWithLocalSettings(project, projectSettings, settings -> {
        keepEveryImportExplicit(settings);
        importAll(copy, takeBestCandidate, foundNames);
      });
      if (optimize) JavaCodeStyleManager.getInstance(project).optimizeImports(copy);
      for (PsiJavaCodeReferenceElement reference : collectUnresolvedReferences(copy)) {
        remainingNames.add(reference.getReferenceName());
      }
    });
    return new Result(new ArrayList<>(foundNames.values()), command, remainingNames);
  }

  /** Tells whether {@code file} has a name that an import could fix, with no search for the candidates. */
  @RequiresReadLock
  public static boolean hasUnresolvedNames(@NotNull PsiJavaFile file) {
    return collectUnresolvedReferences(file).iterator().hasNext();
  }

  private static @NotNull Set<String> collectImports(@NotNull PsiJavaFile javaFile) {
    PsiImportList importList = javaFile.getImportList();
    if (importList == null) return Set.of();

    Set<String> imports = new HashSet<>();
    for (PsiImportStatementBase statement : importList.getAllImportStatements()) {
      PsiJavaCodeReferenceElement reference = statement.getImportReference();
      if (reference == null) continue;
      String qualifiedName = reference.getQualifiedName();
      imports.add(statement.isOnDemand() ? qualifiedName + ".*" : qualifiedName);
    }
    return imports;
  }

  private static void importAll(@NotNull PsiJavaFile file, boolean takeBestCandidate, @NotNull Map<String, FoundName> foundNames) {
    Project project = file.getProject();
    SmartPointerManager pointerManager = SmartPointerManager.getInstance(project);
    Set<String> importsBefore;
    do {
      importsBefore = collectImports(file);
      List<SmartPsiElementPointer<PsiJavaCodeReferenceElement>> pending = new ArrayList<>();
      // The offsets are taken before the pass changes anything, so the first pass keeps the offsets of the file.
      List<Integer> offsets = new ArrayList<>();
      for (PsiJavaCodeReferenceElement reference : collectUnresolvedReferences(file)) {
        pending.add(pointerManager.createSmartPsiElementPointer(reference));
        offsets.add(reference.getTextRange().getStartOffset());
      }
      Set<String> undecidedNames = new HashSet<>();
      for (int i = 0; i < pending.size(); i++) {
        PsiJavaCodeReferenceElement reference = pending.get(i).getElement();
        if (reference == null || reference.resolve() != null) continue;
        String name = reference.getReferenceName();
        if (name == null || undecidedNames.contains(name)) continue;

        List<PsiMember> targets = collectImportTargets(project, file, reference);
        foundNames.putIfAbsent(name, new FoundName(name, offsets.get(i), targets));
        if (targets.isEmpty() || targets.size() > 1 && !takeBestCandidate) {
          undecidedNames.add(name);
          continue;
        }
        bindReference(file, reference, targets.getFirst());
      }
    }
    while (!importsBefore.equals(collectImports(file)));
  }

  /**
   * Collects the declarations that an import of one unresolved reference can bind to.
   * <p>
   * A call takes a static method. Any other reference takes a class first, because a class import is
   * the common case, and a static field only when no class matches the name.
   */
  private static @NotNull List<PsiMember> collectImportTargets(@NotNull Project project,
                                                    @NotNull PsiJavaFile file,
                                                    @NotNull PsiJavaCodeReferenceElement reference) {
    PsiMethodCallExpression call = findCall(reference);
    if (call == null) {
      // The fix narrows by how the code uses the type too, a filter that the editor does not run yet.
      ImportClassFix classFix = new ImportClassFix(reference, true);
      if (classFix.isAvailable(project, file)) {
        List<PsiMember> classes = keepImportableMembers(classFix.getClassesToImport());
        if (!classes.isEmpty()) return classes;
      }
    }
    StaticImportMemberFix<? extends PsiMember, ?> staticFix = createStaticFix(file, reference, call);
    if (!staticFix.isAvailable(project, file)) return List.of();
    return keepImportableMembers(staticFix.getHintCandidates());
  }

  /** Keeps the declarations that an import statement can name. */
  private static @NotNull List<PsiMember> keepImportableMembers(@NotNull List<? extends PsiMember> members) {
    List<PsiMember> importable = new ArrayList<>();
    for (PsiMember member : members) {
      if (member instanceof PsiClass psiClass ? psiClass.getQualifiedName() != null : hasQualifiedName(member)) {
        importable.add(member);
      }
    }
    return importable;
  }

  private static boolean hasQualifiedName(@NotNull PsiMember member) {
    PsiClass containingClass = member.getContainingClass();
    return member.getName() != null && containingClass != null && containingClass.getQualifiedName() != null;
  }

  private static void bindReference(@NotNull PsiJavaFile file, @NotNull PsiJavaCodeReferenceElement reference, @NotNull PsiMember target) {
    if (target instanceof PsiClass psiClass) {
      reference.bindToElement(psiClass);
    }
    else {
      AddSingleMemberStaticImportAction.bindAllClassRefs(file, target, target.getName(), target.getContainingClass());
    }
  }

  private static @NotNull Iterable<PsiJavaCodeReferenceElement> collectUnresolvedReferences(@NotNull PsiJavaFile file) {
    return SyntaxTraverser.psiTraverser(file)
      .filter(PsiJavaCodeReferenceElement.class)
      .filter(reference -> reference.getReferenceName() != null && canTakeImport(reference) && reference.resolve() == null);
  }

  /**
   * Raises the code style counters that turn a group of imports into an import on demand.
   * <p>
   * {@code ImportHelper} collapses the group and then adds an explicit import for each name that the
   * wildcard would shadow. It resolves that name in a file that still has missing imports, so it can
   * keep the wrong class. A static member counts on its own path, which is why both counters go up.
   * <p>
   * One case stays: when the package of the file holds a class of the same short name,
   * {@code ImportHelper} takes the import on demand whatever the counters say.
   */
  private static void keepEveryImportExplicit(@NotNull CodeStyleSettings settings) {
    JavaCodeStyleSettings javaSettings = settings.getCustomSettings(JavaCodeStyleSettings.class);
    javaSettings.USE_SINGLE_CLASS_IMPORTS = true;
    // Without it, the fix binds an inner class as Outer.Inner and so rewrites the code, not the imports.
    javaSettings.INSERT_INNER_CLASS_IMPORTS = true;
    javaSettings.CLASS_COUNT_TO_USE_IMPORT_ON_DEMAND = Integer.MAX_VALUE;
    javaSettings.NAMES_COUNT_TO_USE_IMPORT_ON_DEMAND = Integer.MAX_VALUE;
    javaSettings.PACKAGES_TO_USE_IMPORT_ON_DEMAND = new PackageEntryTable();
  }

  /** A call takes a static method, any other reference a static field. */
  private static @NotNull StaticImportMemberFix<? extends PsiMember, ?> createStaticFix(@NotNull PsiJavaFile file,
                                                                                    @NotNull PsiJavaCodeReferenceElement reference,
                                                                                    @Nullable PsiMethodCallExpression call) {
    return call != null ? new StaticImportMethodFix(file, call) : new StaticImportConstantFix(file, reference);
  }

  private static @Nullable PsiMethodCallExpression findCall(@NotNull PsiJavaCodeReferenceElement reference) {
    if (!(reference instanceof PsiReferenceExpression referenceExpression)) return null;
    if (!(referenceExpression.getParent() instanceof PsiMethodCallExpression call)) return null;
    return call.getMethodExpression() == referenceExpression ? call : null;
  }

  /**
   * Tells whether an import can fix {@code reference}.
   * <p>
   * A qualified reference already names its package. An import statement, a package statement and a
   * doc comment need a fix of their own.
   */
  private static boolean canTakeImport(@NotNull PsiJavaCodeReferenceElement reference) {
    if (reference.getQualifier() != null) return false;
    if (PsiTreeUtil.getParentOfType(reference, PsiImportStatementBase.class, false) != null) return false;
    if (PsiTreeUtil.getParentOfType(reference, PsiPackageStatement.class, false) != null) return false;
    return PsiTreeUtil.getParentOfType(reference, PsiDocComment.class, false) == null;
  }
}
