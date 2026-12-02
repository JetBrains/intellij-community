/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.python.pyi;

import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.ObjectUtils;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner;
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil;
import com.jetbrains.python.codeInsight.typing.PyTypeShed;
import com.jetbrains.python.psi.AccessDirection;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyKnownDecorator;
import com.jetbrains.python.psi.PyKnownDecoratorUtil;
import com.jetbrains.python.psi.PyQualifiedNameOwner;
import com.jetbrains.python.psi.PyTypedElement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.resolve.PyQualifiedNameResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveContext;
import com.jetbrains.python.psi.resolve.PyResolveImportUtil;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.types.PyClassLikeType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.sdk.PythonSdkUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class PyiUtil {
  private PyiUtil() { }

  public static boolean isInsideStub(@NotNull PsiElement element) {
    return PyiUtilCore.isInsideStub(element);
  }

  public static @Nullable PsiElement getPythonStub(@NotNull PyElement element) {
    final PsiFile file = element.getContainingFile();
    if (pyButNotPyiFile(file)) {
      final PyiFile pythonStubFile = getPythonStubFile((PyFile)file);
      if (pythonStubFile != null) {
        return findSimilarElement(element, pythonStubFile);
      }
    }
    return null;
  }

  public static @Nullable PsiElement getOriginalElement(@NotNull PyElement element) {
    final PsiFile file = element.getContainingFile();
    if (!(file instanceof PyiFile)) return null;

    // PY-38169 special case definitions in typing.pyi as stubs for definitions in `_collections_abc`/`_collections`
    final String typingRedirection = findTypingRedirection(element);
    if (typingRedirection != null) {
      final PsiElement redirected = ContainerUtil.getFirstItem(PyResolveImportUtil.resolveQualifiedName(
        QualifiedName.fromDottedString(typingRedirection),
        PyResolveImportUtil.fromFoothold(element).copyWithoutStubs().copyWithMembers()
      ));
      if (redirected != null && !isInSkeleton(redirected)) return redirected;
    }

    final PyFile originalFile = getOriginalFile((PyiFile)file);
    if (originalFile == null) return null;

    PsiElement result = findSimilarElement(element, originalFile);

    // If a name is defined in a .pyi stub and the corresponding .py module in a different manner, e.g.
    // it's exported through an assignment to a top-level attribute in a .pyi stub, but though a regular
    // "from" import in .py file, we might end up in another stub file again. It happens because resolving 
    // an imported name in a .py file in findSimilarElement() still prioritizes .pyi stubs over implementations
    // as PyResolveContext doesn't retain the PyQualifiedNameResolveContext.getWithoutStubs flag.
    // TODO propagate "without stubs" property through PyResolveContext
    if (result instanceof PyElement && isInsideStub(result) && result.getContainingFile() != file) {
      result = getOriginalElement((PyElement)result);
    }

    if (result != null) return result;

    if (element instanceof PyFunction) {
      PyClass containingClass = PyUtil.turnConstructorIntoClass((PyFunction)element);
      if (containingClass != null) {
        result = findSimilarElement(containingClass, originalFile);
      }
    }

    return result;
  }

  /**
   * Returns the qualified name of the real definition of a {@code typing.pyi} declaration that {@code element} is in.
   * A member of a class gives the redirection of its class. A top-level declaration, such as {@code typing.Callable}, gives its own.
   */
  private static @Nullable String findTypingRedirection(@NotNull PyElement element) {
    // Not getParentOfType: it walks the PSI parents and loads the AST of the .pyi file
    final PyClass pyClass = element instanceof PyClass elementClass
                            ? elementClass
                            : PsiTreeUtil.getStubOrPsiParentOfType(element, PyClass.class);
    final PyQualifiedNameOwner owner = pyClass != null ? pyClass : ObjectUtils.tryCast(element, PyQualifiedNameOwner.class);
    if (owner == null) return null;
    final String qualifiedName = owner.getQualifiedName();
    return qualifiedName != null ? PyTypeShed.INSTANCE.getTypingRedirections().get(qualifiedName) : null;
  }

  /**
   * Finds the element that navigation from {@code source} to {@code target} must open.
   * <p>
   * A stub target maps to its implementation when {@code source} is outside of a stub.
   * The stub target stays when it has no implementation, or when the implementation is in a generated skeleton.
   */
  public static @NotNull PsiElement getNavigationTarget(@NotNull PsiElement target, @NotNull PsiElement source) {
    if (!(target instanceof PyElement pyTarget) || !isInsideStub(target) || isInsideStub(source)) return target;
    final PsiElement original = getOriginalElement(pyTarget);
    return original == null || isInSkeleton(original) ? target : original;
  }

  private static boolean isInSkeleton(@NotNull PsiElement element) {
    if (!(element.getContainingFile() instanceof PyFile file) || file instanceof PyiFile) return false;
    final VirtualFile virtualFile = file.getVirtualFile();
    if (virtualFile == null) return false;
    final Sdk sdk = PythonSdkUtil.findPythonSdk(file);
    if (sdk == null) return false;
    final VirtualFile skeletonsDir = PythonSdkUtil.findSkeletonsDir(sdk);
    return skeletonsDir != null && VfsUtilCore.isAncestor(skeletonsDir, virtualFile, false);
  }

  /**
   * @param function function whose scope is used to look for implementation
   * @param context  context to be used in determining if some function is overload
   * @return implementation in the scope owner of {@code function} with the same name as {@code function} has.
   * <i>Note: returns {@code null} if {@code function} is located in pyi-file.</i>
   */
  public static @Nullable PyFunction getImplementation(@NotNull PyFunction function, @NotNull TypeEvalContext context) {
    final PsiFile file = function.getContainingFile();
    if (file instanceof PyiFile) return null;
    return ContainerUtil.getLastItem(collectImplementationsOrOverloads(function, true, context));
  }

  /**
   * @param function function whose scope is used to look for overloads
   * @param context  context to be used in determining if some function is overload
   * @return overloads in the scope owner of {@code function} with the same name as {@code function} has.
   */
  public static @NotNull List<PyFunction> getOverloads(@NotNull PyFunction function, @NotNull TypeEvalContext context) {
    return collectImplementationsOrOverloads(function, false, context);
  }

  public static boolean isOverload(@NotNull PsiElement element, @NotNull TypeEvalContext context) {
    final PyKnownDecorator overload = PyKnownDecorator.TYPING_OVERLOAD;

    return element instanceof PyFunction &&
           PyKnownDecoratorUtil.getKnownDecorators((PyFunction)element, context).contains(overload);
  }

  /**
   * @param element element whose original element should be found
   * @param cls     class of original element's type
   * @param <T>     expected type of original element
   * @return original element or {@code element} if original is not instance of {@code cls} or does not exist.
   */
  public static @NotNull <T extends PyElement> T getOriginalElementOrLeaveAsIs(@NotNull T element, @NotNull Class<T> cls) {
    return ObjectUtils.notNull(PyUtil.as(getOriginalElement(element), cls), element);
  }

  public static boolean isPyiFileOfPackage(@NotNull PsiElement element) {
    return element instanceof PyiFile || PyUtil.turnDirIntoInitPyi(element) instanceof PyiFile;
  }

  private static boolean pyButNotPyiFile(@Nullable PsiFile file) {
    return file instanceof PyFile && !(file instanceof PyiFile);
  }

  private static @Nullable PyiFile getPythonStubFile(@NotNull PyFile file) {
    final QualifiedName name = QualifiedNameFinder.findCanonicalImportPath(file, file);
    if (name == null) {
      return null;
    }
    final PyQualifiedNameResolveContext context = PyResolveImportUtil.fromFoothold(file);
    return PyUtil.as(PyResolveImportUtil.resolveQualifiedName(name, context)
                       .stream()
                       .findFirst()
                       .map(PyUtil::turnDirIntoInitPyi)
                       .orElse(null), PyiFile.class);
  }

  private static @Nullable PyFile getOriginalFile(@NotNull PyiFile file) {
    QualifiedName name = QualifiedNameFinder.findCanonicalImportPath(file, file);
    if (name == null) {
      return null;
    }
    String moduleRedirect = PyTypeShed.INSTANCE.getTypeshedModuleRedirections().get(name.toString());
    if (moduleRedirect != null) {
      name = QualifiedName.fromDottedString(moduleRedirect);
    }
    final PyQualifiedNameResolveContext context = PyResolveImportUtil.fromFoothold(file).copyWithoutStubs();
    return PyUtil.as(PyResolveImportUtil.resolveQualifiedName(name, context)
                       .stream()
                       .findFirst()
                       .map(PyUtil::turnDirIntoInitPy)
                       .orElse(null), PyFile.class);
  }

  private static @Nullable PsiElement findSimilarElement(@NotNull PyElement element, @NotNull PyFile file) {
    if (element instanceof PyFile) {
      return file;
    }
    final ScopeOwner owner = ScopeUtil.getScopeOwner(element);
    final String name = element.getName();
    if (owner != null && name != null) {
      assert owner != element;
      final PsiElement originalOwner = findSimilarElement(owner, file);
      if (originalOwner instanceof PyTypedElement) {
        final TypeEvalContext context = TypeEvalContext.codeInsightFallback(file.getProject());
        final PyType type = context.getType((PyTypedElement)originalOwner);
        final PsiElement result = resolveSimilarMember(type, name, context);
        return result == element ? null : result;
      }
    }
    return null;
  }

  private static @Nullable PsiElement resolveSimilarMember(@Nullable PyType similarOwnerType,
                                                           @NotNull String name,
                                                           @NotNull TypeEvalContext context) {
    if (similarOwnerType == null) return null;

    final PyResolveContext resolveContext = PyResolveContext.defaultContext(context);

    final List<? extends RatedResolveResult> results =
      similarOwnerType instanceof PyClassLikeType
      ? ((PyClassLikeType)similarOwnerType).resolveMember(name, null, AccessDirection.READ, resolveContext, false)
      : similarOwnerType.resolveMember(name, null, AccessDirection.READ, resolveContext);

    return takeTopPriorityElement(results);
  }

  private static @NotNull List<PyFunction> collectImplementationsOrOverloads(@NotNull PyFunction function,
                                                                             boolean implementations,
                                                                             @NotNull TypeEvalContext context) {
    final ScopeOwner owner = ScopeUtil.getScopeOwner(function);
    final String name = function.getName();

    final List<PyFunction> result = new ArrayList<>();

    final Processor<PyFunction> overloadsProcessor = f -> {
      if (name != null && name.equals(f.getName()) && implementations ^ isOverload(f, context)) {
        result.add(f);
      }
      return true;
    };

    if (owner instanceof PyClass cls) {
      if (name != null) {
        cls.visitMethods(overloadsProcessor, false, context);
      }
    }
    else if (owner instanceof PyFile file) {
      for (PyFunction f : file.getTopLevelFunctions()) {
        if (!overloadsProcessor.process(f)) {
          break;
        }
      }
    }

    return result;
  }

  private static @Nullable PsiElement takeTopPriorityElement(@Nullable List<? extends RatedResolveResult> resolveResults) {
    if (!ContainerUtil.isEmpty(resolveResults)) {
      return Collections.max(resolveResults, Comparator.comparingInt(RatedResolveResult::getRate)).getElement();
    }
    return null;
  }
}
