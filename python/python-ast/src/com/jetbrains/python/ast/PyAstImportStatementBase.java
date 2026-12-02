// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.ast;

import com.intellij.psi.util.QualifiedName;
import com.jetbrains.python.PyElementTypes;
import com.jetbrains.python.PyTokenTypes;
import com.jetbrains.python.ast.impl.PyUtilCore;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;


@ApiStatus.Experimental
public interface PyAstImportStatementBase extends PyAstStatement {
  /**
   * @return elements that constitute the "import" clause
   */
  default PyAstImportElement @NotNull [] getImportElements() {
    return childrenToPsi(PyElementTypes.IMPORT_ELEMENTS, PyAstImportElement.EMPTY_ARRAY);
  }

  /**
   * @return qualified names of imported elements regardless way they were imported.
   * "from bar import foo" or "import bar.foo" or "from bar import foo as spam" are all "bar.foo"
   */
  @NotNull
  List<String> getFullyQualifiedObjectNames();

  /**
   * If this import statement is a <em>syntactically</em> lazy import, i.e. containing the {@code lazy} keyword (PEP 810, Python 3.15+).
   *
   * @see #isEffectivelyLazy()
   * @implNote this method is not stub-safe as for the current name resolution it's not important if an import is lazy
   */
  default boolean isLazy() {
    return getNode().findChildByType(PyTokenTypes.LAZY_KEYWORD) != null;
  }

  /**
   * If this import statement should be treated as lazy.
   * <p>
   * It means that it either contain the {@code lazy} keyword itself (PEP 810, Python 3.15+),
   * or its containing file declares a module-level {@code __lazy_modules__ = [...]} attribute
   * including the module imported here.
   *
   * @see #isLazy()
   * @implNote this method is not stub-safe as for the current name resolution it's not important if an import is lazy
   */
  @ApiStatus.Experimental
  default boolean isEffectivelyLazy() {
    if (isLazy()) return true;
    List<String> lazyModules = PyUtilCore.getLazyModulesNames(getContainingFile());
    if (lazyModules == null || lazyModules.isEmpty()) return false;
    if (this instanceof PyAstFromImportStatement from) {
      QualifiedName source = from.getImportSourceQName();
      return source != null && lazyModules.contains(source.toString());
    }
    for (PyAstImportElement element : getImportElements()) {
      QualifiedName qname = element.getImportedQName();
      if (qname != null && lazyModules.contains(qname.toString())) return true;
    }
    return false;
  }
}
