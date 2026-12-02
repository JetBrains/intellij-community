// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing.pyMock

import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.util.QualifiedName
import com.jetbrains.python.PyNames
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyTargetExpression
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.fromFoothold
import com.jetbrains.python.psi.resolve.resolveModuleAt
import com.jetbrains.python.psi.types.PyClassType
import com.jetbrains.python.psi.types.PyImportedModuleType
import com.jetbrains.python.psi.types.PyModuleType
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeChecker
import com.jetbrains.python.psi.types.PyUnionType
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.psi.types.isNoneType

/**
 * Looks up [name] as an attribute, method, or nested class of [element].
 * Supports [PyFile] (module members), [PyClass] (methods/attributes), and [com.intellij.psi.PsiDirectory]
 * (converted to `__init__.py` via [PyUtil.turnDirIntoInit]).
 */
internal fun findMemberByName(element: PsiElement, name: String): PsiElement? {
  val target = PyUtil.turnDirIntoInit(element) ?: element
  return when (target) {
    is PyFile -> target.findTopLevelAttribute(name)
                 ?: target.findTopLevelFunction(name)
                 ?: target.findTopLevelClass(name)
                 ?: findSubmodule(target, name)
    is PyClass -> target.findMethodByName(name, false, null)
                  ?: target.findInstanceAttribute(name, false)
                  ?: target.findClassAttribute(name, false, null)
    else -> null
  }
}

/** Any import of a submodule, also a transitive one, makes it an attribute of its package at runtime. */
private fun findSubmodule(module: PyFile, name: String): PsiElement? {
  if (!PyUtil.isPackage(module)) return null
  val submodule = resolveModuleAt(QualifiedName.fromComponents(name), module.containingDirectory, fromFoothold(module))
    .firstOrNull()
    ?: return null
  return PyUtil.turnDirIntoInit(submodule) ?: submodule
}

/** Looks up [name] through the type of [owner], so inherited, star-imported and instance attributes resolve too. */
internal fun resolvePatchedMember(owner: PsiElement, name: String, context: TypeEvalContext): PsiElement? {
  val ownerType = typeOfOwner(owner, context)
  return ownerType?.let { resolveMemberOfType(it, name, context) } ?: findMemberByName(owner, name)
}

/** [location] lets the lookup see the submodules that its file imports. */
internal fun resolveMemberOfType(type: PyType, name: String, context: TypeEvalContext, location: PyExpression? = null): PsiElement? {
  val resolveContext = PyResolveContext.defaultContext(context)
  return type.resolveMember(name, location, AccessDirection.READ, resolveContext)
    ?.firstNotNullOfOrNull { it.element }
}

internal fun typeOfOwner(owner: PsiElement, context: TypeEvalContext): PyType? {
  val target = PyUtil.turnDirIntoInit(owner) ?: owner
  val typedTarget = target as? PyTypedElement ?: return null
  return context.getType(typedTarget)
}

/** A module-level name of type `None` that an unresolved import also defines, as `x = None` after `except ImportError`. */
internal fun isNoneFallbackOfUnresolvedImport(element: PsiElement, type: PyType?): Boolean {
  if (!type.isNoneType) return false
  val target = element as? PyTargetExpression ?: return false
  val name = target.name ?: return false
  val module = ScopeUtil.getScopeOwner(target) as? PyFile ?: return false
  val fromImportElements = module.fromImports.flatMap { it.importElements.asList() }
  return (module.importTargets + fromImportElements).any { it.visibleName == name && it.multiResolve().isEmpty() }
}

/** Whether [type] is a module or a class whose attributes are all known, so a missing [name] is an error. */
internal fun canCheckMembersOf(type: PyType?, name: String, anchor: PsiElement, context: TypeEvalContext): Boolean = when (type) {
  is PyUnionType -> type.members.all { canCheckMembersOf(it, name, anchor, context) }
  is PyModuleType -> !PyTypeChecker.definesGetAttr(type.module, context)
  is PyImportedModuleType -> canCheckMembersOfImportedModule(type, context)
  is PyClassType -> !standsForAnyClass(type, anchor) &&
                    !PyUtil.hasUnresolvedAncestors(type.pyClass, context) &&
                    !PyTypeChecker.overridesGetAttr(type, context, name)
  else -> false
}

private fun canCheckMembersOfImportedModule(type: PyImportedModuleType, context: TypeEvalContext): Boolean {
  val resolved = type.importedModule.resolve() ?: return false
  // A namespace package has no `__init__.py`, and all its attributes are its submodules
  if (resolved is PsiDirectory && PyUtil.turnDirIntoInit(resolved) == null) return true
  val module = PyUtil.turnDirIntoInit(resolved) ?: resolved
  return module is PyFile && !PyTypeChecker.definesGetAttr(module, context)
}

/** An instance of `object`, or of `type` as for `type[Any]`, can be an instance of any class or any class. */
private fun standsForAnyClass(type: PyType?, anchor: PsiElement): Boolean {
  if (type !is PyClassType || type.isDefinition || type.name != PyNames.OBJECT && type.name != PyNames.TYPE) return false
  val builtins = PyBuiltinCache.getInstance(anchor)
  return type == builtins.objectType || type == builtins.typeType
}

/**
 * Returns all members of [element] suitable for completion.
 * Supports [PyFile] (module members) and [PyClass] (methods/attributes).
 */
internal fun collectMemberVariants(element: PsiElement): List<PsiElement> {
  val target = PyUtil.turnDirIntoInit(element) ?: element
  return when (target) {
    is PyFile -> target.topLevelClasses + target.topLevelFunctions + target.topLevelAttributes.orEmpty()
    is PyClass -> target.getMethods().toList() + (target.classAttributes + target.instanceAttributes).filterNotNull()
    else -> emptyList()
  }
}
