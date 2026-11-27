// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve;

import com.google.common.collect.Lists;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.codeInsight.completion.CompletionUtilCoreImpl;
import com.intellij.openapi.module.Module;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.codeInsight.typing.PyStubPackages;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyExceptPart;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyImportStatement;
import com.jetbrains.python.psi.PyStatement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import com.jetbrains.python.psi.impl.PyReferenceExpressionImpl;
import com.jetbrains.python.psi.impl.PyResolveResultRater;
import com.jetbrains.python.psi.impl.ResolveResultList;
import com.jetbrains.python.psi.types.PyModuleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiStubSuppressor;
import com.jetbrains.python.pyi.PyiUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.psi.FutureFeature.ABSOLUTE_IMPORT;
import static com.jetbrains.python.psi.resolve.PyFileModuleCacheKt.findModuleForPsiElementCached;

public final class ResolveImportUtil {

  private ResolveImportUtil() {
  }

  public static boolean isAbsoluteImportEnabledFor(PsiElement foothold) {
    if (foothold != null) {
      PsiFile file = foothold.getContainingFile();
      if (file instanceof PyFile pyFile) {
        if (pyFile.getLanguageLevel().isPy3K()) {
          PsiElement originalFoothold = CompletionUtilCoreImpl.getOriginalOrSelf(foothold);
          if (foothold.getManager().isInProject(originalFoothold) && Registry.is("python.explicit.namespace.packages", true)) {
            return false;
          }
          return true;
        }
        return pyFile.hasImportFromFuture(ABSOLUTE_IMPORT);
      }
    }
    // if the relevant import is below the foothold, it is either legal or we've detected the offending statement already
    return false;
  }


  /**
   * Finds a directory that many levels above a given file, making sure that every level has an __init__.py.
   *
   * @param base  file that works as a reference.
   * @param depth must be positive, 1 means the dir that contains base, 2 is one dir above, etc.
   * @return found directory, or null.
   */
  public static @Nullable PsiDirectory stepBackFrom(PsiFile base, int depth) {
    if (depth == 0) {
      return base.getContainingDirectory();
    }
    PsiDirectory result;
    if (base != null) {
      base = base.getOriginalFile(); // just to make sure
      result = base.getContainingDirectory();
      int count = 1;
      while (result != null && PyUtil.isPackage(result, base)) {
        if (count >= depth) return result;
        result = result.getParentDirectory();
        count += 1;
      }
    }
    return null;
  }

  /**
   * @deprecated use {@link #multiResolveImportElement(PyImportElement, QualifiedName)} instead.
   */
  @Deprecated
  public static @Nullable PsiElement resolveImportElement(PyImportElement importElement, final @NotNull QualifiedName qName) {
    final List<RatedResolveResult> resultList = RatedResolveResult.sorted(multiResolveImportElement(importElement, qName));
    return !resultList.isEmpty() ? resultList.get(0).getElement() : null;
  }

  public static @NotNull List<RatedResolveResult> multiResolveImportElement(PyImportElement importElement,
                                                                            final @NotNull QualifiedName qName) {
    PyUtil.verboseOnly(() -> PyPsiUtils.assertValid(importElement));
    final PyStatement importStatement = importElement.getContainingImportStatement();
    if (importStatement instanceof PyFromImportStatement) {
      return resolveNameInFromImport((PyFromImportStatement)importStatement, qName);
    }
    else {
      return resolveNameInImportStatement(importElement, qName);
    }
  }

  public static @NotNull List<RatedResolveResult> resolveNameInImportStatement(PyImportElement importElement,
                                                                               @NotNull QualifiedName qName) {
    final PsiFile file = importElement.getContainingFile().getOriginalFile();
    boolean absoluteImportEnabled = isAbsoluteImportEnabledFor(importElement);
    final List<PsiElement> modules = resolveModule(qName, file, absoluteImportEnabled, 0);
    return rateResults(modules);
  }

  public static @NotNull List<RatedResolveResult> resolveNameInFromImport(PyFromImportStatement importStatement,
                                                                          @NotNull QualifiedName qName) {
    PsiFile file = importStatement.getContainingFile().getOriginalFile();
    String name = qName.getComponents().get(0);

    final List<RatedResolveResult> results = new ArrayList<>();
    final List<PsiElement> candidates = importStatement.resolveImportSourceCandidates();
    for (PsiElement candidate : candidates) {
      if (!candidate.isValid()) {
        throw new PsiInvalidElementAccessException(candidate, "Got an invalid candidate from resolveImportSourceCandidates(): " +
                                                              candidate.getClass());
      }
      if (candidate instanceof PsiDirectory) {
        final var packageElement = PyUtil.getPackageElement((PsiDirectory)candidate, importStatement);
        if (packageElement != importStatement.getContainingFile()) {
          candidate = packageElement;
        }
      }
      results.addAll(resolveChildren(candidate, name, file, false, true, false, false));
    }
    return updateRatedResults(PyStubPackages.removeRuntimeModulesForWhomStubModulesFound(results));
  }

  public static @NotNull List<PsiElement> resolveFromImportStatementSource(@NotNull PyFromImportStatement fromImportStatement,
                                                                           @Nullable QualifiedName qName) {
    final boolean absoluteImportEnabled = isAbsoluteImportEnabledFor(fromImportStatement);
    final PsiFile file = fromImportStatement.getContainingFile();
    return resolveModule(qName, file, absoluteImportEnabled, fromImportStatement.getRelativeLevel());
  }

  /**
   * Resolves a module reference in a general case.
   *
   * @param qualifiedName    qualified name of the module reference to resolve
   * @param sourceFile       where that reference resides; serves as PSI foothold to determine module, project, etc.
   * @param importIsAbsolute if false, try old python 2.x's "relative first, absolute next" approach.
   * @param relativeLevel    if > 0, step back from sourceFile and resolve from there (even if importIsAbsolute is false!).
   * @return list of possible candidates
   */
  public static @NotNull List<PsiElement> resolveModule(@Nullable QualifiedName qualifiedName, @Nullable PsiFile sourceFile,
                                                        boolean importIsAbsolute, int relativeLevel) {
    if (qualifiedName == null || sourceFile == null) {
      return Collections.emptyList();
    }
    final ResolveModuleParams params = new ResolveModuleParams(qualifiedName, sourceFile, importIsAbsolute, relativeLevel);
    return PyUtil.getParameterizedCachedValue(sourceFile, params, ResolveImportUtil::calculateResolveModule);
  }

  private static @NotNull List<PsiElement> calculateResolveModule(@NotNull ResolveModuleParams params) {
    final QualifiedName qualifiedName = params.getName();
    final int relativeLevel = params.getLevel();
    final PsiFile sourceFile = params.getFile();
    final boolean importIsAbsolute = params.isAbsolute();

    return ObjectUtils.notNull(
      RecursionManager.doPreventingRecursion(
        params,
        false,
        () -> {
          final PyQualifiedNameResolveContext initialContext = PyResolveImportUtil.fromFoothold(sourceFile);
          final PyQualifiedNameResolveContext context = relativeLevel > 0 ?
                                                        initialContext.copyWithRelative(relativeLevel).copyWithoutRoots() :
                                                        importIsAbsolute ? initialContext : initialContext.copyWithRelative(0);
          return PyResolveImportUtil.resolveQualifiedName(qualifiedName, context);
        }
      ),
      Collections.emptyList()
    );
  }

  public static @NotNull List<PsiElement> multiResolveModuleInRoots(@NotNull QualifiedName moduleQualifiedName,
                                                                    @Nullable PsiElement foothold) {
    if (foothold == null) return Collections.emptyList();
    return PyResolveImportUtil.resolveQualifiedName(moduleQualifiedName,
                                                    PyResolveImportUtil.fromFoothold(foothold));
  }

  /**
   * @deprecated use {@link #multiResolveModuleInRoots(QualifiedName, PsiElement)}
   */
  @Deprecated
  public static @Nullable PsiElement resolveModuleInRoots(@NotNull QualifiedName moduleQualifiedName, @Nullable PsiElement foothold) {
    final List<PsiElement> results = multiResolveModuleInRoots(moduleQualifiedName, foothold);
    return ContainerUtil.getFirstItem(results);
  }


  static @Nullable PythonPathCache getPathCache(PsiElement foothold) {
    PythonPathCache cache = null;
    final Module module = findModuleForPsiElementCached(foothold);
    if (module != null) {
      cache = PythonPathCache.getInstance(module);
    }
    else {
      final PythonInterpreter interpreter = PyBuiltinCache.findInterpreterForFile(foothold.getContainingFile());
      if (interpreter != null) {
        cache = PythonSdkPathCache.getInstance(foothold.getProject(), interpreter).getPathCache();
      }
    }
    return cache;
  }

  /**
   * @deprecated Use {@link #resolveChildren(PsiElement, String, PsiFile, boolean, boolean, boolean, boolean)} instead.
   */
  @Deprecated(forRemoval = true)
  public static @Nullable PsiElement resolveChild(final @Nullable PsiElement parent,
                                                  final @NotNull String referencedName,
                                                  final @Nullable PsiFile containingFile,
                                                  boolean fileOnly,
                                                  boolean checkForPackage,
                                                  boolean withoutStubs) {
    final List<RatedResolveResult> results = resolveChildren(parent, referencedName, containingFile, fileOnly, checkForPackage,
                                                             withoutStubs, false);
    return results.isEmpty() ? null : RatedResolveResult.sorted(results).get(0).getElement();
  }

  /**
   * Tries to find referencedName under the parent element.
   *
   * @param parent          element under which to look for referenced name; if null empty list is returned
   * @param referencedName  which name to look for.
   * @param containingFile  where we're in.
   * @param fileOnly        if true, considers only a PsiFile child as a valid result; non-file hits are ignored.
   * @param checkForPackage if true, directories are returned only if they contain __init__.py
   * @param withoutForeign  if {@code true} do not use {@link PyReferenceResolveProvider} instances for resolving
   * @return the element the referencedName resolves to
   */
  public static @NotNull List<RatedResolveResult> resolveChildren(@Nullable PsiElement parent,
                                                                  @NotNull String referencedName,
                                                                  @Nullable PsiFile containingFile,
                                                                  boolean fileOnly,
                                                                  boolean checkForPackage,
                                                                  boolean withoutStubs,
                                                                  boolean withoutForeign) {
    if (parent == null) {
      return Collections.emptyList();
    }
    else if (parent instanceof PyFile) {
      return resolveInPackageModule((PyFile)parent, referencedName, containingFile, fileOnly, checkForPackage, withoutStubs,
                                    withoutForeign);
    }
    else if (parent instanceof PsiDirectory parentDir) {
      return resolveInPackageDirectory(parentDir, referencedName, containingFile, fileOnly, checkForPackage, withoutStubs, withoutForeign);
    }
    else {
      return resolveMemberFromReferenceTypeProviders(parent, referencedName);
    }
  }

  private static @NotNull List<RatedResolveResult> resolveInPackageModule(@NotNull PyFile parent,
                                                                          @NotNull String referencedName,
                                                                          @Nullable PsiFile containingFile,
                                                                          boolean fileOnly,
                                                                          boolean checkForPackage,
                                                                          boolean withoutStubs,
                                                                          boolean withoutForeign) {
    final List<RatedResolveResult> moduleMembers = resolveModuleMember(parent, referencedName);
    final List<RatedResolveResult> resolvedInModule = new ArrayList<>();
    final List<RatedResolveResult> results = new ArrayList<>();
    for (RatedResolveResult member : moduleMembers) {
      final PsiElement moduleMember = member.getElement();
      if (!fileOnly || PsiTreeUtil.instanceOf(moduleMember, PsiFile.class, PsiDirectory.class)) {
        results.add(member);
        if (moduleMember != null && !preferResolveInDirectoryOverModule(moduleMember)) {
          resolvedInModule.add(member);
        }
      }
    }
    if (!resolvedInModule.isEmpty()) {
      return resolvedInModule;
    }

    final List<RatedResolveResult> resolvedInDirectory = resolveInPackageDirectory(parent, referencedName, containingFile, fileOnly,
                                                                                   checkForPackage, withoutStubs, withoutForeign);
    if (!resolvedInDirectory.isEmpty()) {
      return resolvedInDirectory;
    }

    return results;
  }

  private static boolean preferResolveInDirectoryOverModule(@NotNull PsiElement resolved) {
    return PsiTreeUtil.getStubOrPsiParentOfType(resolved, PyExceptPart.class) != null ||
           PsiTreeUtil.instanceOf(resolved, PsiFile.class, PsiDirectory.class) ||  // XXX: Workaround for PY-9439
           isDunderAll(resolved);
  }

  private static @NotNull List<RatedResolveResult> resolveModuleMember(@NotNull PyFile file, @NotNull String referencedName) {
    final PyModuleType moduleType = new PyModuleType(file);
    final PyResolveContext resolveContext = PyResolveContext.defaultContext(TypeEvalContext.codeInsightFallback(file.getProject()));
    final List<? extends RatedResolveResult> results = moduleType.resolveMember(referencedName, null, AccessDirection.READ,
                                                                                resolveContext);
    if (results == null) {
      return Collections.emptyList();
    }
    return Lists.newArrayList(results);
  }

  private static @NotNull List<RatedResolveResult> resolveInPackageDirectory(@NotNull PsiFileSystemItem parent,
                                                                             @NotNull String referencedName,
                                                                             @Nullable PsiFile containingFile,
                                                                             boolean fileOnly,
                                                                             boolean checkForPackage,
                                                                             boolean withoutStubs,
                                                                             boolean withoutForeign) {
    final PsiElement parentDir = PyUtil.turnInitIntoDir(parent);
    if (parentDir instanceof PsiDirectory) {
      final List<RatedResolveResult> resolved = resolveInDirectory(referencedName, containingFile, (PsiDirectory)parentDir, fileOnly,
                                                                   checkForPackage, withoutStubs);
      if (!resolved.isEmpty()) {
        for (RatedResolveResult result : resolved) {
          if (result.getRate() > RatedResolveResult.RATE_LOW) {
            return resolved;
          }
        }
      }
      if (!withoutForeign) {
        if (parent instanceof PsiFile) {
          final PsiElement foreign = resolveForeignImports((PsiFile)parent, referencedName);
          if (foreign != null) {
            final ResolveResultList results = new ResolveResultList();
            results.addAll(resolved);
            results.poke(foreign, RatedResolveResult.RATE_NORMAL);
            return results;
          }
        }
        else if (parent instanceof PsiDirectory dir) {
          PsiDirectory skeletonsDir = findCorrespondingSkeletonsDir(dir);
          if (skeletonsDir != null) {
            return ContainerUtil.concat(resolved, resolveInDirectory(referencedName, containingFile, skeletonsDir, fileOnly,
                                                                     checkForPackage, withoutStubs));
          }
        }
      }
      return resolved;
    }
    return Collections.emptyList();
  }

  private static @Nullable PsiElement resolveForeignImports(@NotNull PsiFile foothold, @NotNull String referencedName) {
    final PyQualifiedNameResolveContext context = PyResolveImportUtil.fromFoothold(foothold).copyWithoutRoots();
    final List<PsiElement> results = PyResolveImportUtil.resolveQualifiedName(QualifiedName.fromDottedString(referencedName), context);
    return !results.isEmpty() ? results.get(0) : null;
  }

  @ApiStatus.Internal
  public static @Nullable PsiDirectory findCorrespondingSkeletonsDir(@NotNull PsiDirectory packageDir) {
    final Module module = findModuleForPsiElementCached(packageDir);
    final PythonInterpreter moduleInterpreter = module != null ? MainPythonSdkKt.pythonInterpreterIfReady(module) : null;
    if (moduleInterpreter == null) return null;

    VirtualFile skeletonsDir = PythonInterpreterExtKt.skeletonsDirectory(moduleInterpreter);
    if (skeletonsDir == null) return null;

    boolean isInSkeletons = VfsUtilCore.isAncestor(skeletonsDir, packageDir.getVirtualFile(), false);
    if (isInSkeletons) return null;

    PsiDirectory skeletonsPsiDir = packageDir.getManager().findDirectory(skeletonsDir);
    if (skeletonsPsiDir == null) return null;

    QualifiedName packageName = QualifiedNameFinder.findShortestImportableQName(packageDir);
    if (packageName == null) return null;

    List<@NotNull PsiElement> elements =
      PyResolveImportUtil.resolveModuleAt(packageName, skeletonsPsiDir, PyResolveImportUtil.fromFoothold(skeletonsPsiDir));
    return ContainerUtil.getFirstItem(elements) instanceof PsiDirectory dir ? dir : null;
  }

  private static @NotNull List<RatedResolveResult> resolveMemberFromReferenceTypeProviders(@NotNull PsiElement parent,
                                                                                           @NotNull String referencedName) {
    final var context = TypeEvalContext.codeInsightFallback(parent.getProject());
    final Ref<PyType> refType = PyReferenceExpressionImpl.getReferenceTypeFromProviders(parent, context, null);
    if (refType != null && !refType.isNull()) {
      final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);
      final List<? extends RatedResolveResult> result =
        refType.get().resolveMember(referencedName, null, AccessDirection.READ, resolveContext);
      if (result != null) {
        return Lists.newArrayList(result);
      }
    }
    return Collections.emptyList();
  }

  private static boolean isDunderAll(@NotNull PsiElement element) {
    return (element instanceof PyElement) && PyNames.ALL.equals(((PyElement)element).getName());
  }

  private static @NotNull List<RatedResolveResult> resolveInDirectory(final @NotNull String referencedName,
                                                                      final @Nullable PsiFile containingFile,
                                                                      final PsiDirectory dir,
                                                                      boolean isFileOnly,
                                                                      boolean checkForPackage,
                                                                      boolean withoutStubs) {
    final ResolveResultList result = new ResolveResultList();

    final PsiDirectory subdir = dir.findSubdirectory(referencedName);
    // VFS may be case insensitive on Windows, but resolve is always case sensitive (PEP 235, PY-18958), so we check name here
    if (subdir != null && subdir.getName().equals(referencedName) &&
        (!checkForPackage || PyUtil.isPackage(subdir, containingFile)) &&
        (!withoutStubs || PyUtil.isOrdinaryPackage(subdir) || !PyiUtil.isPyiFileOfPackage(subdir))) {
      result.add(new RatedResolveResult(RatedResolveResult.RATE_NORMAL, PyStubPackages.transferStubPackageMarker(dir, subdir)));
    }

    final var stubPackage = PyStubPackages.findStubPackage(dir, referencedName, checkForPackage, withoutStubs);
    if (stubPackage != null) {
      result.addAll(ContainerUtil.map(stubPackage, it -> new RatedResolveResult(RatedResolveResult.RATE_NORMAL, it)));
    }

    final PsiFile module = findPyFileInDir(dir, referencedName, withoutStubs);
    if (module != null) {
      result.add(new RatedResolveResult(RatedResolveResult.RATE_NORMAL, PyStubPackages.transferStubPackageMarker(dir, module)));
    }

    if (!isFileOnly) {
      final PsiElement packageElement = PyUtil.getPackageElement(dir, containingFile);
      if (packageElement != containingFile && packageElement instanceof PyFile) {
        result.addAll(((PyFile)packageElement).multiResolveName(referencedName));
      }
    }

    return result;
  }

  private static @Nullable PsiFile findPyFileInDir(PsiDirectory dir, String referencedName, boolean withoutStubs) {
    PsiFile file = null;
    if (!withoutStubs) {
      final var stub = dir.findFile(referencedName + PyNames.DOT_PYI);
      if (!PyiStubSuppressor.isIgnoredStub(stub)) {
        file = stub;
      }
    }
    if (file == null) {
      file = dir.findFile(referencedName + PyNames.DOT_PY);
    }
    // TODO: in case of real users need make an extension point out of the following code
    // if (file == null) {
    //  final List<FileNameMatcher> associations = FileTypeManager.getInstance().getAssociations(PythonFileType.INSTANCE);
    //  for (FileNameMatcher association : associations) {
    //    if (association instanceof ExtensionFileNameMatcher) {
    //      file = dir.findFile(referencedName + "." + ((ExtensionFileNameMatcher)association).getExtension());
    //      if (file != null) break;
    //    }
    //  }
    //}
    if (file != null && FileUtilRt.getNameWithoutExtension(file.getName()).equals(referencedName)) {
      return file;
    }
    return null;
  }

  public static ResolveResultList rateResults(List<? extends PsiElement> targets) {
    ResolveResultList ret = new ResolveResultList();
    for (PsiElement target : targets) {
      if (target instanceof PsiDirectory) {
        target = PyUtil.getPackageElement((PsiDirectory)target, null);
      }
      if (target != null) {
        int rate = RatedResolveResult.RATE_HIGH;
        if (target instanceof PyFile) {
          for (PyResolveResultRater rater : PyResolveResultRater.EP_NAME.getExtensionList()) {
            rate += rater.getImportElementRate(target);
          }
        }
        else if (isDunderAll(target)) {
          rate = RatedResolveResult.RATE_NORMAL;
        }
        ret.poke(target, rate);
      }
    }
    return ret;
  }

  private static @NotNull List<RatedResolveResult> updateRatedResults(@NotNull List<? extends RatedResolveResult> results) {
    if (results.isEmpty()) return Collections.emptyList();
    final ResolveResultList result = new ResolveResultList();

    for (RatedResolveResult resolveResult : results) {
      PsiElement element = resolveResult.getElement();
      if (element instanceof PsiDirectory) {
        element = PyUtil.getPackageElement((PsiDirectory)element, element);
      }

      if (element != null) {
        int delta = 0;
        for (PyResolveResultRater rater : PyResolveResultRater.EP_NAME.getExtensionList()) {
          delta += rater.getImportElementRate(element);
        }

        result.poke(element, resolveResult.getRate() + delta);
      }
    }

    return result;
  }

  /**
   * @param element what we test (identifier, reference, import element, etc)
   * @return the how the element relates to an enclosing import statement, if any
   * @see PointInImport
   */
  public static @NotNull PointInImport getPointInImport(@NotNull PsiElement element) {
    final PsiElement parent = PsiTreeUtil.getNonStrictParentOfType(element, PyImportElement.class, PyFromImportStatement.class);
    if (parent instanceof PyFromImportStatement) {
      return PointInImport.AS_MODULE; // from foo ...
    }
    if (parent instanceof PyImportElement) {
      final PsiElement statement = parent.getParent();
      if (statement instanceof PyImportStatement) {
        return PointInImport.AS_MODULE; // import foo,...
      }
      else if (statement instanceof PyFromImportStatement) {
        return PointInImport.AS_NAME;
      }
    }
    return PointInImport.NONE;
  }

  private static final class ResolveModuleParams {
    private final @NotNull QualifiedName myName;
    private final @NotNull PsiFile myFile;
    private final boolean myAbsolute;
    private final int myLevel;

    ResolveModuleParams(@NotNull QualifiedName qualifiedName, @NotNull PsiFile file, boolean importIsAbsolute, int relativeLevel) {
      myName = qualifiedName;
      myFile = file;
      myAbsolute = importIsAbsolute;
      myLevel = relativeLevel;
    }

    public @NotNull QualifiedName getName() {
      return myName;
    }

    public boolean isAbsolute() {
      return myAbsolute;
    }

    public int getLevel() {
      return myLevel;
    }

    public @NotNull PsiFile getFile() {
      return myFile;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (o == null || getClass() != o.getClass()) return false;

      ResolveModuleParams params = (ResolveModuleParams)o;

      if (myAbsolute != params.myAbsolute) return false;
      if (myLevel != params.myLevel) return false;
      if (!myName.equals(params.myName)) return false;
      if (!myFile.equals(params.myFile)) return false;

      return true;
    }

    @Override
    public int hashCode() {
      int result = myName.hashCode();
      result = 31 * result + myFile.hashCode();
      result = 31 * result + (myAbsolute ? 1 : 0);
      result = 31 * result + myLevel;
      return result;
    }
  }
}
