// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.copy;

import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.java.refactoring.JavaRefactoringBundle;
import com.intellij.modcommand.FutureVirtualFile;
import com.intellij.model.SymbolPointer;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.JavaProjectRootsUtil;
import com.intellij.openapi.roots.PackageIndex;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.JavaRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStatement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNameHelper;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiReference;
import com.intellij.psi.SyntheticElement;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.psi.impl.file.JavaUpdateAddedFileProcessor;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.impl.source.SourceTreeToPsiMap;
import com.intellij.psi.impl.source.tree.ChangeUtil;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.templateLanguages.TemplateLanguageFileViewProvider;
import com.intellij.psi.util.PsiUtil;
import com.intellij.refactoring.MoveDestination;
import com.intellij.refactoring.PackageWrapper;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanConflicts;
import com.intellij.refactoring.modplan.ModPlanEdit;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.refactoring.modplan.ModPlanOption;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions;
import com.intellij.refactoring.modplan.copy.ModPlanCopyProvider;
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring;
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFilesQuestion;
import com.intellij.refactoring.move.moveClassesOrPackages.AutocreatingSingleSourceRootMoveDestination;
import com.intellij.util.CommonJavaRefactoringUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.jps.model.java.JavaModuleSourceRootTypes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * The copy of Java files and classes on the ModPlan engine: the steps of {@link CopyClassesHandler#doCopyClasses} on a non-physical copy of
 * each file. The copy gets the package of its target, the classes that are not copied are deleted, and the references to every copied
 * class point to its copy. The copy of a class is not indexed, so a reference finds the class to rebind by its qualified name.
 * <p>
 * The rename of the copy and the rebind are the ones of {@link CopyClassesHandler}. The deletion of the classes that are not copied is
 * written again: the legacy one is in the write action of {@link CopyClassesHandler#doCopyClasses}, with the write of the file. The package
 * of the copy is computed here: the legacy copy takes it from the physical target directory, which the engine may not have created yet.
 * <p>
 * It is dumb aware, as {@link CopyClassesHandler}: the rebind runs with the alternative resolve.
 * <p>
 * The steps work on any {@link PsiClassOwner}, as the legacy ones do: a subclass owns the files of another JVM language, such as Groovy,
 * and removes their unused imports in {@link #removeUnusedImports}.
 * <p>
 * For example, {@code p1.Foo} and {@code p1.User} are copied into {@code p2}. Each copy is a text of its own file, and each reference
 * of it points to the copy of the class, also a reference in a javadoc and a qualified one:
 * <pre>{@code
 * // p1/User.java                  ->  p2/User.java
 * package p1;                      ->  package p2;
 * Foo foo;                         ->  Foo foo;       // now p2.Foo
 * p1.Foo qualified;                ->  Foo qualified; // rebound to p2.Foo and shortened
 * }</pre>
 */
@ApiStatus.Experimental
public class ModPlanJavaCopyProvider implements ModPlanCopyProvider, DumbAware {
  /**
   * A JSP file is a {@link PsiJavaFile} of a template language. Its class is synthetic, so the legacy copy of classes does not take it, and
   * it has no package to update: the generic provider copies its text.
   */
  @Override
  public boolean isOwner(@NotNull PsiFile file) {
    return file instanceof PsiJavaFile && !(file instanceof PsiCompiledElement) &&
           !(file.getViewProvider() instanceof TemplateLanguageFileViewProvider);
  }

  /**
   * Asks the questions of {@link CopyClassesHandler#doCopy}: the dialog of the copy of a class, for one class or for a file with one class,
   * else the dialog of the files of the classes, also of the files of a copied directory. A copy that starts out of a source root asks the
   * question of the files, as the legacy copy of files does.
   */
  @Override
  public @NotNull ModPlanChain<@Nullable Target> prepareRequest(@NotNull ModPlanChainBuilder chainBuilder) {
    ModPlanRequest request = chainBuilder.getRequest();
    List<PsiElement> elements = ContainerUtil.mapNotNull(request.subjects(), SymbolPointer::element);
    PsiClass copiedClass = elements.size() == 1 ? findSingleCopiedClass(elements.getFirst()) : null;
    if (copiedClass == null) {
      return askFilesOfClasses(chainBuilder, elements);
    }
    Project project = request.project();
    VirtualFile initialDirectory = findInitialDirectory(copiedClass.getContainingFile(), request.optionValues());
    VirtualFile sourceRoot = initialDirectory == null ? null : ProjectFileIndex.getInstance(project).getSourceRootForFile(initialDirectory);
    if (sourceRoot == null) {
      return ModPlanCopyRefactoring.askTarget(chainBuilder);
    }
    return chainBuilder.ask(new CopyClassQuestion(SymbolPointer.of(copiedClass), initialDirectory.getUrl()),
                            answered -> answered.passValue(findAnsweredTarget(project, answered.getRequest().optionValues())));
  }

  /** @return the only class of a file, or the top-level class of a class or a member; null for a directory */
  private static @Nullable PsiClass findSingleCopiedClass(@NotNull PsiElement element) {
    if (element instanceof PsiClassOwner classOwner) return findSingleClass(classOwner);
    if (element instanceof PsiFileSystemItem) return null;
    return PsiUtil.getTopLevelClass(element.getNavigationElement());
  }

  /**
   * The dialog of the files of the classes, which the legacy copy of several classes or of a directory shows. It starts in the directory of
   * the first file. With one file, the new name names the file and its class: {@link Target#newFileName}.
   */
  private static @NotNull ModPlanChain<@Nullable Target> askFilesOfClasses(@NotNull ModPlanChainBuilder chainBuilder,
                                                                           @NotNull List<PsiElement> elements) {
    List<PsiFile> files = new ArrayList<>();
    for (PsiElement element : elements) {
      collectFilesOfClasses(element, files);
    }
    ModPlanRequest request = chainBuilder.getRequest();
    VirtualFile initialDirectory = files.isEmpty() ? null : findInitialDirectory(files.getFirst(), request.optionValues());
    if (initialDirectory == null || ProjectFileIndex.getInstance(request.project()).getSourceRootForFile(initialDirectory) == null) {
      return ModPlanCopyRefactoring.askTarget(chainBuilder);
    }
    ModPlanCopyFilesQuestion question = new ModPlanCopyFilesQuestion(ContainerUtil.map(files, SymbolPointer::of), initialDirectory.getUrl());
    return chainBuilder.ask(question, answered -> {
      ModPlanOptionValues optionValues = answered.getRequest().optionValues();
      String newName = optionValues.get(ModPlanCopyOptions.NEW_NAME);
      String directoryUrl = ModPlanCopyOptions.findAnsweredDirectoryUrl(request.project(), optionValues);
      return answered.passValue(directoryUrl == null ? null : new Target(directoryUrl, null, newName.isEmpty() ? null : newName));
    });
  }

  /** Adds the file of {@code element}, or the files of a directory and of its subdirectories, as the legacy copy of classes collects them. */
  private static void collectFilesOfClasses(@NotNull PsiElement element, @NotNull List<PsiFile> files) {
    if (element instanceof PsiDirectory directory) {
      files.addAll(List.of(directory.getFiles()));
      for (PsiDirectory subdirectory : directory.getSubdirectories()) {
        collectFilesOfClasses(subdirectory, files);
      }
    }
    else {
      PsiFile file = element.getContainingFile();
      if (file != null && !files.contains(file)) files.add(file);
    }
  }

  /**
   * The answer of the dialog of the copy of one class or declaration, or of its fallback form.
   *
   * @return the directory of {@link ModPlanCopyOptions#findAnsweredDirectoryUrl} with {@link ModPlanCopyOptions#NEW_NAME}; null if the
   * directory is not answered
   */
  public static @Nullable Target findAnsweredTarget(@NotNull Project project, @NotNull ModPlanOptionValues optionValues) {
    String directoryUrl = ModPlanCopyOptions.findAnsweredDirectoryUrl(project, optionValues);
    String newName = optionValues.get(ModPlanCopyOptions.NEW_NAME);
    return StringUtil.isEmpty(directoryUrl) ? null : new Target(directoryUrl, null, newName.isEmpty() ? null : newName);
  }

  /**
   * @return the qualified name of each class that the copy keeps, with the qualified name of its copy. The new name of the copy names the
   * class only if the copy has one class.
   * <p>
   * For example, {@code p1.Foo} is copied into {@code p2} under the name {@code Bar}: {@code {p1.Foo=p2.Bar}}. Without the new name, the
   * copy of {@code p1.Foo} and {@code p1.User} is {@code {p1.Foo=p2.Foo, p1.User=p2.User}}.
   */
  @Override
  public @NotNull Map<String, String> getCopiedQualifiedNames(@NotNull Copy copy) {
    if (!(copy.original().getElement() instanceof PsiClassOwner original)) return Map.of();
    List<PsiClass> copiedClasses = collectCopiedClasses(original, copy);
    String newPackage = getPackageOfCopy(original, copy);
    Map<String, String> newQualifiedNames = new LinkedHashMap<>();
    for (PsiClass copiedClass : copiedClasses) {
      String qualifiedName = copiedClass.getQualifiedName();
      if (qualifiedName == null) continue;
      String newName = copy.newName() != null && copiedClasses.size() == 1 ? copy.newName() : copiedClass.getName();
      if (newName == null) continue;
      newQualifiedNames.put(qualifiedName, StringUtil.getQualifiedName(newPackage, newName));
    }
    return newQualifiedNames;
  }

  @Override
  public @NotNull ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> analyze(@NotNull ModPlanChainBuilder chainBuilder,
                                                                                 @NotNull Copy copy,
                                                                                 @NotNull @Unmodifiable
                                                                                 Map<String, String> newQualifiedNames) {
    return chainBuilder.finish(request -> {
      if (!(copy.original().getElement() instanceof PsiClassOwner original)) {
        return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
      }
      if (copy.newName() != null && !PsiNameHelper.getInstance(request.project()).isIdentifier(copy.newName())) {
        return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
      }
      ModPlanEdit edit = copy.writeText(buildCopyText(original, copy, newQualifiedNames));
      if (edit == null) return new ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE);
      return new ModPlanAnalysisResult.Found(List.of(edit), ModPlanConflicts.EMPTY);
    });
  }

  /** @return the text of the copy of {@code original}: in its new package, with the copied classes only, which point to their copies */
  private @NotNull String buildCopyText(@NotNull PsiClassOwner original, @NotNull Copy copyInfo,
                                        @NotNull Map<String, String> newQualifiedNames) {
    PsiClassOwner copy = (PsiClassOwner)original.copy();
    Project project = copy.getProject();
    PostprocessReformattingAspect formattingAspect = PostprocessReformattingAspect.getInstance(project);
    // As CopyClassesHandler: the resolve works in dumb mode where it can. The copy is not physical, so its edits are formatted on demand.
    DumbService.getInstance(project).runWithAlternativeResolveEnabled(() -> formattingAspect.forcePostprocessFormatInside(
      copy, () -> formattingAspect.postponeFormattingInside(() -> editCopy(original, copy, copyInfo, newQualifiedNames))));
    return copy.getText();
  }

  /**
   * The steps of {@link CopyClassesHandler#doCopyClasses}, in its order. A file that is copied as a file, see {@link #isCopiedAsFile}, gets
   * only its new package, as the legacy copy of files gives it.
   */
  private void editCopy(@NotNull PsiClassOwner original, @NotNull PsiClassOwner copy, @NotNull Copy copyInfo,
                        @NotNull Map<String, String> newQualifiedNames) {
    boolean isCopiedAsFile = isCopiedAsFile(original);
    if (!isCopiedAsFile) {
      keepCopiedClasses(original, copy, copyInfo);
    }
    String newPackage = getPackageOfCopy(original, copyInfo);
    if (!newPackage.equals(copy.getPackageName())) {
      // A reference to a class of the old package has no import, so it would not find the class in the new package. Encode it before
      // the new package is set, and decode it after, as UpdateAddedFileProcessor.updateAddedFiles does.
      //   package p1; class S1 { S2 s2; }   copied into p2  -> S2 keeps pointing to p1.S2, until the rebind gives it p2.S2
      TreeElement tree = (TreeElement)SourceTreeToPsiMap.psiElementToTree(copy);
      if (tree != null) {
        ChangeUtil.encodeInformation(tree);
      }
      copy.setPackageName(newPackage);
      if (tree != null) {
        ChangeUtil.decodeInformation(tree);
      }
    }
    if (isCopiedAsFile) return;
    Set<PsiElement> reboundReferences = rebindReferences(copy, original.getPackageName(), newQualifiedNames);
    removeUnusedImports(copy);
    // As CopyClassesHandler: only the rebound references are shortened, the other ones stay as they are written.
    JavaCodeStyleManager codeStyleManager = JavaCodeStyleManager.getInstance(copy.getProject());
    for (PsiElement reboundReference : reboundReferences) {
      if (reboundReference.isValid()) {
        codeStyleManager.shortenClassReferences(reboundReference);
      }
    }
  }

  /**
   * Deletes the classes of {@code copy} that are not copied, and renames the only copied class to the new name of the copy.
   * <p>
   * For example, the file {@code class AnotherFoo {} public class Foo {...}} is copied with the class {@code Foo} under the name
   * {@code Bar}: the copy keeps only {@code public class Bar {...}}.
   */
  private static void keepCopiedClasses(@NotNull PsiClassOwner original, @NotNull PsiClassOwner copy, @NotNull Copy copyInfo) {
    Map<String, PsiClass> copiedClassByName = new HashMap<>();
    for (PsiClass copiedClass : collectCopiedClasses(original, copyInfo)) {
      copiedClassByName.put(copiedClass.getName(), copiedClass);
    }
    int keptCount = 0;
    PsiClass keptOriginal = null;
    PsiClass keptCopy = null;
    for (PsiClass aClass : copy.getClasses()) {
      PsiClass copiedClass = copiedClassByName.get(aClass.getName());
      if (copiedClass != null) {
        keptCount++;
        keptOriginal = copiedClass;
        keptCopy = aClass;
      }
      else {
        aClass.delete();
      }
    }
    if (copyInfo.newName() != null && keptCount == 1) {
      keptCopy.replace(CopyClassesHandler.copy(keptOriginal, copyInfo.newName()));
    }
  }

  /**
   * Deletes the imports that the copy does not need after the rebind: the redundant imports of a Java file, as
   * {@link CopyClassesHandler#doCopyClasses} does. A subclass removes the unused imports of its language, which the legacy copy removes
   * with the optimization of the imports of the created files.
   */
  protected void removeUnusedImports(@NotNull PsiClassOwner copy) {
    if (copy instanceof PsiJavaFile javaFile) {
      JavaCodeStyleManager.getInstance(copy.getProject()).removeRedundantImports(javaFile);
    }
  }

  /**
   * As {@link CopyClassesHandler#canCopyClass}: a file with a synthetic class, such as a Groovy script, is not a copy of classes. The legacy
   * copy of files copies it, and {@link JavaUpdateAddedFileProcessor} sets its package. Only a subclass owns such a file: the synthetic class
   * of a JSP file keeps it out of {@link #isOwner}. A file with an implicit class is copied as a file too, as
   * {@code CopyClassesHandler.getTopLevelClasses} gives no classes for it: such a class has no name to change.
   * <p>
   * For example, the file {@code p1/Main.java} with the text {@code void main() {}} is copied as {@code Second.java} with the same text:
   * the file gets the new name, and no package.
   */
  private static boolean isCopiedAsFile(@NotNull PsiClassOwner original) {
    return ContainerUtil.exists(original.getClasses(), aClass -> aClass instanceof SyntheticElement || aClass instanceof PsiImplicitClass);
  }

  /**
   * @return the classes of {@code original} that the copy keeps: the copied ones, or all for the copy of the whole file; none for a file that
   * is {@linkplain #isCopiedAsFile copied as a file}
   * <p>
   * For example, {@code p1/SomeCopyFile.java} has the classes {@code SomeCopyFile} and {@code A}. When the copied declaration is the white
   * space between them, it is in no class, so both classes are copied. When it is {@code SomeCopyFile}, only that class is.
   */
  private static @NotNull List<PsiClass> collectCopiedClasses(@NotNull PsiClassOwner original, @NotNull Copy copyInfo) {
    if (isCopiedAsFile(original)) return List.of();
    List<PsiClass> classes = new ArrayList<>();
    for (PsiClass aClass : original.getClasses()) {
      if (!CopyClassesHandler.isSynthetic(aClass)) classes.add(aClass);
    }
    List<SymbolPointer> declarations = copyInfo.declarations();
    if (declarations.isEmpty()) return classes;
    Set<PsiClass> copiedClasses = new HashSet<>();
    for (SymbolPointer declaration : declarations) {
      PsiElement element = declaration.element();
      PsiClass topLevelClass = element == null ? null : PsiUtil.getTopLevelClass(element);
      // As CopyClassesHandler.getTopLevelClasses: an element out of the classes, such as the white space at the caret, copies the whole file
      if (element != null && topLevelClass == null) return classes;
      if (topLevelClass != null) copiedClasses.add(topLevelClass);
    }
    classes.retainAll(copiedClasses);
    return classes;
  }

  /**
   * @return the package of the copy: the package of its target directory, or the package of {@code original} out of a source root, and for
   * a module file or an implicit class, as {@link JavaUpdateAddedFileProcessor} does
   * <p>
   * For example, {@code p1.Foo} copied into the directory {@code <source root>/p3/sub}, which does not exist yet, gets the package
   * {@code p3.sub}. Copied into a directory out of a source root, it keeps {@code p1}.
   */
  private static @NotNull String getPackageOfCopy(@NotNull PsiClassOwner original, @NotNull Copy copyInfo) {
    if (PsiUtil.isModuleFile(original) || original.getClasses().length > 0 && original.getClasses()[0] instanceof PsiImplicitClass) {
      return original.getPackageName();
    }
    String targetPackage = findPackageOfDirectory(original.getProject(), copyInfo.target().getParent());
    return targetPackage == null ? original.getPackageName() : targetPackage;
  }

  /**
   * @return the package of {@code directory}, also of one that the copy creates; null out of a Java source root, such as in a resource
   * root, as {@link JavaProjectRootsUtil#isOutsideJavaSourceRoot} tells for {@link JavaUpdateAddedFileProcessor}
   */
  private static @Nullable String findPackageOfDirectory(@NotNull Project project, @NotNull VirtualFile directory) {
    if (directory instanceof FutureVirtualFile futureDirectory) {
      String parentPackage = findPackageOfDirectory(project, futureDirectory.getParent());
      return parentPackage == null ? null : StringUtil.getQualifiedName(parentPackage, futureDirectory.getName());
    }
    ProjectFileIndex fileIndex = ProjectFileIndex.getInstance(project);
    if (!fileIndex.isUnderSourceRootOfType(directory, JavaModuleSourceRootTypes.SOURCES) && !fileIndex.isInLibrary(directory)) return null;
    return PackageIndex.getInstance(project).getPackageNameByDirectory(directory);
  }

  /**
   * @return the URL of the directory of {@code packageName} in {@code sourceRoot}, as {@link CommonJavaRefactoringUtil#createPackageDirectoryInSourceRoot}
   * takes it; null if the package is not in the root or is invalid
   */
  public static @Nullable String findPackageDirectoryUrl(@NotNull Project project,
                                                         @NotNull VirtualFile sourceRoot,
                                                         @NotNull String packageName) {
    if (!packageName.isEmpty() && !PsiNameHelper.getInstance(project).isQualifiedName(packageName)) return null;
    String relativePackage;
    try {
      relativePackage =
        CommonJavaRefactoringUtil.qNameToCreateInSourceRoot(new PackageWrapper(PsiManager.getInstance(project), packageName), sourceRoot);
    }
    catch (IncorrectOperationException e) {
      return null;
    }
    return relativePackage.isEmpty() ? sourceRoot.getUrl() : sourceRoot.getUrl() + "/" + relativePackage.replace('.', '/');
  }

  /** @return the initial directory of the request, else the directory of {@code original} */
  public static @Nullable VirtualFile findInitialDirectory(@NotNull PsiFile original, @NotNull ModPlanOptionValues optionValues) {
    String initialUrl = optionValues.get(ModPlanCopyOptions.INITIAL_DIRECTORY);
    if (!initialUrl.isEmpty()) {
      VirtualFile initialDirectory = VirtualFileManager.getInstance().findFileByUrl(initialUrl);
      if (initialDirectory != null) return initialDirectory;
    }
    PsiDirectory directory = original.getContainingDirectory();
    return directory == null ? null : directory.getVirtualFile();
  }

  private static @Nullable PsiClass findSingleClass(@NotNull PsiClassOwner file) {
    PsiClass[] classes = file.getClasses();
    if (classes.length != 1 || CopyClassesHandler.isSynthetic(classes[0]) || classes[0] instanceof PsiImplicitClass) return null;
    return classes[0];
  }

  /**
   * Binds the references of {@code copy} to the copied classes to their copies with {@link CopyClassesHandler#decodeRefs}, as the legacy
   * copy does: it calls {@link PsiJavaCodeReferenceElement#bindToElement} on each Java reference, and
   * {@link PsiReference#bindToElement} on the other references of the copy, such as those of injections. The walk here
   * only maps each class to its copy, which the legacy copy takes from the files it created. A class of the copy itself is in the new
   * package already, so its original name has {@code originalPackage}. The copy of a class of another file is not created yet, so the
   * references bind to {@link #createCopyOfClass}.
   * <p>
   * For example, {@code p1.Foo} is copied into {@code p2}. Its class {@code Foo} has the nested class {@code Inner} with the field
   * {@code Foo outer;}, and the javadoc {@code See {@link Foo.Inner}}. The class of the copy is {@code p2.Foo} already, so its
   * original name {@code p1.Foo} is made with {@code originalPackage}, and {@code newQualifiedNames} gives {@code p2.Foo}: the class of
   * the copy itself. The references of the copy are rebound to it:
   * <pre>{@code
   * See {@link Foo.Inner}.   ->   See {@link Inner}.
   * Foo outer;               ->   Foo outer;   // p2.Foo
   * }</pre>
   *
   * @return the rebound references
   */
  private static @NotNull Set<PsiElement> rebindReferences(@NotNull PsiClassOwner copy, @NotNull String originalPackage,
                                                           @NotNull Map<String, String> newQualifiedNames) {
    Map<String, PsiClass> newClassByQualifiedName = new HashMap<>();
    for (PsiClass aClass : copy.getClasses()) {
      if (aClass.getQualifiedName() != null) newClassByQualifiedName.put(aClass.getQualifiedName(), aClass);
    }
    Map<PsiClass, PsiClass> oldToNewMap = new HashMap<>();
    String copyPackage = copy.getPackageName();
    for (PsiClass aClass : collectReferencedClasses(copy)) {
      if (aClass.getQualifiedName() == null) continue;
      String qualifiedName = aClass.getQualifiedName();
      // A class of the copy is in the new package already, but the map has it by its original name.
      //   p1.Foo copied into p2: the class of the copy is p2.Foo  -> the key is p1.Foo
      if (aClass.getContainingFile() == copy && !copyPackage.equals(originalPackage)) {
        String nameInPackage = copyPackage.isEmpty() ? qualifiedName : qualifiedName.substring(copyPackage.length() + 1);
        qualifiedName = StringUtil.getQualifiedName(originalPackage, nameInPackage);
      }
      String newQualifiedName = newQualifiedNames.get(qualifiedName);
      if (newQualifiedName == null) continue;
      PsiClass newClass = newClassByQualifiedName.get(newQualifiedName);
      if (newClass == null) newClass = createCopyOfClass(aClass, newQualifiedName);
      if (newClass != null) oldToNewMap.put(aClass, newClass);
    }
    Set<PsiElement> reboundReferences = new HashSet<>();
    CopyClassesHandler.decodeRefs(copy, oldToNewMap, reboundReferences);
    // removeRedundantImports keeps an import that does not resolve, and the copies do not resolve. For example, for the copy of
    // p1.A and p1.B into p2, the copy of A in p2 gets `import p1.B;` from setPackageName, and decodeRefs rebinds it to
    // `import p2.B;`: B is in the package of the copy, but its copy does not exist yet, so the import is deleted here.
    // Another example: a.A with `import b.B;` and b.B with `import a.A;` are copied into c. The copy of A has `import b.B;`, then
    // `import c.B;`, and then no import, as B is in its package.
    PsiImportList importList = copy instanceof PsiJavaFile javaFile ? javaFile.getImportList() : null;
    if (importList != null) {
      for (PsiImportStatement importStatement : importList.getImportStatements()) {
        String importedName = importStatement.getQualifiedName();
        if (!importStatement.isOnDemand() && importedName != null && newQualifiedNames.containsValue(importedName) &&
            StringUtil.getPackageName(importedName).equals(copyPackage)) {
          importStatement.delete();
        }
      }
    }
    return reboundReferences;
  }

  /**
   * @return the classes that the references of {@code copy} resolve to: of its Java references, as {@link CopyClassesHandler#decodeRefs}
   * binds them, else of all its references, which {@link CopyClassesHandler#decodeRefs} binds by a search, such as those of a Groovy file
   */
  private static @NotNull Set<PsiClass> collectReferencedClasses(@NotNull PsiClassOwner copy) {
    Set<PsiClass> referencedClasses = new LinkedHashSet<>();
    if (copy instanceof PsiJavaFile) {
      copy.accept(new JavaRecursiveElementWalkingVisitor() {
        @Override
        public void visitReferenceElement(@NotNull PsiJavaCodeReferenceElement reference) {
          super.visitReferenceElement(reference);
          if (reference.resolve() instanceof PsiClass aClass) referencedClasses.add(aClass);
        }
      });
    }
    else {
      copy.accept(new PsiRecursiveElementWalkingVisitor() {
        @Override
        public void visitElement(@NotNull PsiElement element) {
          super.visitElement(element);
          for (PsiReference reference : element.getReferences()) {
            if (reference.resolve() instanceof PsiClass aClass) referencedClasses.add(aClass);
          }
        }
      });
    }
    return referencedClasses;
  }

  /**
   * The class that another copy of the run makes is not created yet, and it is in no index: a reference that binds to it gets an import,
   * see {@link PsiJavaCodeReferenceElement#bindToElement}.
   *
   * @return the non-physical copy of {@code originalClass} in its new package and with its new name; for a class of a compiled file, also
   * a light class of Kotlin, a class of the new name alone, since a compiled file does not change its package. A class of another
   * language, such as Groovy, is also a Java class of the new name: a Java reference binds only to a class of a Java file that is in no
   * index, see {@code PsiJavaCodeReferenceElementImpl.isUnindexedTopLevelClass}.
   * <p>
   * For example, {@code p1.Foo} and {@code p1.User} are copied into {@code p2}. While the copy of {@code User} is made, the copy of
   * {@code Foo} is not written yet, so the reference {@code Foo foo;} binds to {@code createCopyOfClass(Foo, "p2.Foo")}: the class
   * {@code Foo} of a copy of {@code Foo.java} with the package {@code p2}.
   */
  public static @Nullable PsiClass createCopyOfClass(@NotNull PsiClass originalClass, @NotNull String newQualifiedName) {
    String newPackage = StringUtil.getPackageName(newQualifiedName);
    String newName = StringUtil.getShortName(newQualifiedName);
    PsiFile originalFile = originalClass.getContainingFile();
    if (originalFile instanceof PsiCompiledElement || !(originalFile instanceof PsiJavaFile)) {
      String text = (newPackage.isEmpty() ? "" : "package " + newPackage + ";") + "class " + newName + " {}";
      PsiFileFactory fileFactory = PsiFileFactory.getInstance(originalClass.getProject());
      return ((PsiJavaFile)fileFactory.createFileFromText("_Dummy_.java", JavaFileType.INSTANCE, text)).getClasses()[0];
    }
    if (!(originalFile.copy() instanceof PsiJavaFile fileCopy)) return null;
    fileCopy.setPackageName(newPackage);
    for (PsiClass copiedClass : fileCopy.getClasses()) {
      if (Objects.equals(copiedClass.getName(), originalClass.getName())) {
        if (!newName.equals(copiedClass.getName())) copiedClass.setName(newName);
        return copiedClass;
      }
    }
    return null;
  }

  /**
   * The dialog of the legacy copy of one class. The answer is {@link ModPlanCopyOptions#TARGET_PATH}, the URL of the directory of the
   * chosen package in the chosen source root, with {@link ModPlanCopyOptions#NEW_NAME} and {@link ModPlanCopyOptions#OPEN_IN_EDITOR}.
   */
  private static final class CopyClassQuestion implements ModPlanQuestion.Custom {
    private final @NotNull SymbolPointer myClass;
    private final @NotNull String myInitialDirectoryUrl;

    private CopyClassQuestion(@NotNull SymbolPointer aClass, @NotNull String initialDirectoryUrl) {
      myClass = aClass;
      myInitialDirectoryUrl = initialDirectoryUrl;
    }

    @Override
    public @NotNull @Unmodifiable List<ModPlanOption<?>> options() {
      return List.of(ModPlanCopyOptions.TARGET_PATH, ModPlanCopyOptions.NEW_NAME, ModPlanCopyOptions.OPEN_IN_EDITOR);
    }

    @Override
    public boolean isAnswered(@NotNull ModPlanOptionValues currentValues) {
      return currentValues.has(ModPlanCopyOptions.TARGET_PATH);
    }

    @RequiresEdt
    @Override
    public @Nullable ModPlanOptionValues ask(@NotNull Project project, @NotNull ModPlanOptionValues currentValues) {
      if (!(myClass.element() instanceof PsiClass aClass)) return null;
      VirtualFile initialDirectory = VirtualFileManager.getInstance().findFileByUrl(myInitialDirectoryUrl);
      PsiDirectory initialPsiDirectory = initialDirectory == null ? null : PsiManager.getInstance(project).findDirectory(initialDirectory);
      if (initialPsiDirectory == null) return null;
      CopyClassDialog dialog = new CopyClassDialog(aClass, initialPsiDirectory, project, false);
      dialog.setTitle(JavaRefactoringBundle.message("copy.handler.copy.class"));
      if (!dialog.showAndGet()) return null;
      MoveDestination destination = dialog.getTargetDirectory();
      VirtualFile sourceRoot = destination instanceof AutocreatingSingleSourceRootMoveDestination singleRootDestination
                               ? singleRootDestination.getSourceRoot()
                               : ProjectFileIndex.getInstance(project).getSourceRootForFile(initialDirectory);
      if (sourceRoot == null) return null;
      String targetUrl = findPackageDirectoryUrl(project, sourceRoot, destination.getTargetPackage().getQualifiedName());
      if (targetUrl == null) return null;
      return currentValues
        .with(ModPlanCopyOptions.TARGET_PATH, targetUrl)
        .with(ModPlanCopyOptions.NEW_NAME, dialog.getClassName())
        .with(ModPlanCopyOptions.OPEN_IN_EDITOR, dialog.isOpenInEditor());
    }

    /**
     * The form has no {@link ModPlanCopyOptions#OPEN_IN_EDITOR}: the client decides it in the request, and LSP always opens the copy.
     */
    @Override
    public @NotNull Form fallback() {
      return createFallbackForm(myClass, myInitialDirectoryUrl);
    }
  }

  /**
   * The fallback form of the dialog of the copy of one class or declaration: the new name and the path of the target directory, which start
   * with the name of {@code declaration} and the path of the initial directory. A path, unlike a package, also chooses the source root.
   */
  public static @NotNull ModPlanQuestion.Form createFallbackForm(@NotNull SymbolPointer declaration, @NotNull String initialDirectoryUrl) {
    return ModPlanQuestion.Form.of(List.of(ModPlanCopyOptions.NEW_NAME, ModPlanCopyOptions.TARGET_PATH), new ModPlanQuestion.Storage() {
      @Override
      public @NotNull ModPlanOptionValues load(@NotNull ModPlanOptionValues optionValues) {
        if (!(declaration.element() instanceof PsiNamedElement namedElement)) return optionValues;
        ModPlanOptionValues loaded = optionValues;
        if (!loaded.has(ModPlanCopyOptions.NEW_NAME) && namedElement.getName() != null) {
          loaded = loaded.with(ModPlanCopyOptions.NEW_NAME, namedElement.getName());
        }
        if (!loaded.has(ModPlanCopyOptions.TARGET_PATH)) {
          loaded = loaded.with(ModPlanCopyOptions.TARGET_PATH,
                               ModPlanCopyOptions.getTargetPath(namedElement.getProject(), initialDirectoryUrl));
        }
        return loaded;
      }

      @Override
      public void store(@NotNull ModPlanOptionValues answers) {
      }
    });
  }
}
