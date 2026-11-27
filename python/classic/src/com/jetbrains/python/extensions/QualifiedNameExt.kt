// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.extensions

import com.intellij.openapi.module.Module
import com.intellij.python.sdk.backend.languageLevel
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.QualifiedName
import com.intellij.python.pyproject.model.evolution.findEvoPyProjectIfReady
import com.intellij.python.sdk.backend.PythonInterpreterRoots
import com.jetbrains.python.PyNames
import com.jetbrains.python.project.asPyProjectWithoutJpsSync
import com.jetbrains.python.project.contentRoots
import com.jetbrains.python.project.sourceRoots
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.resolve.PyQualifiedNameResolveContext
import com.jetbrains.python.psi.resolve.fromModule
import com.jetbrains.python.psi.resolve.fromInterpreter
import com.jetbrains.python.psi.resolve.resolveModuleAt
import com.jetbrains.python.psi.resolve.resolveQualifiedName
import com.jetbrains.python.psi.stubs.PyModuleNameIndex
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus
import java.util.Collections


/** Where a qualified name is resolved: the project, the interpreter, the roots and the scope. */
@ApiStatus.Internal
interface ContextAnchor {
  /** The interpreter whose roots and language level the resolve uses, or `null` without one. */
  val interpreter: PythonInterpreter?
  val project: Project
  val qualifiedNameResolveContext: PyQualifiedNameResolveContext?
  val scope: GlobalSearchScope

  /** The class roots of [interpreter]. An anchor adds its own content and source roots. */
  fun getRoots(): Array<VirtualFile> =
    interpreter?.let { PythonInterpreterRoots.getInstance(project).classRoots(it).toTypedArray() } ?: emptyArray()
}

@ApiStatus.Internal
class ModuleBasedContextAnchor(val module: Module) : ContextAnchor {
  override val interpreter: PythonInterpreter? = module.findEvoPyProjectIfReady()?.interpreter
  override val project: Project = module.project
  override val qualifiedNameResolveContext: PyQualifiedNameResolveContext = fromModule(module)
  override val scope: GlobalSearchScope = module.moduleContentScope
  override fun getRoots(): Array<VirtualFile> {
    val pyProject = module.asPyProjectWithoutJpsSync()
    return super.getRoots() + pyProject?.contentRoots.orEmpty() + pyProject?.sourceRoots().orEmpty()
  }
}

/** The anchor of a run configuration without a module: its project and its [interpreter]. */
@ApiStatus.Internal
class ProjectContextAnchor(override val project: Project, override val interpreter: PythonInterpreter?) : ContextAnchor {
  override val qualifiedNameResolveContext: PyQualifiedNameResolveContext? = interpreter?.let { fromInterpreter(project, it) }
  override val scope: GlobalSearchScope = GlobalSearchScope.projectScope(project) //TODO: Check if project scope includes SDK
  override fun getRoots(): Array<VirtualFile> {
    val manager = ProjectRootManager.getInstance(project)
    return super.getRoots() + manager.contentRoots + manager.contentSourceRoots
  }
}


@ApiStatus.Internal
data class QNameResolveContext(
  val contextAnchor: ContextAnchor,
  /** The interpreter whose language level the resolve uses. */
  val interpreter: PythonInterpreter? = contextAnchor.interpreter,

  val evalContext: TypeEvalContext,
  /**
   * If not provided resolves against roots only. Resolved also against this folder otherwise
   */
  val folderToStart: VirtualFile? = null,
  /**
   * Use index, plain dirs with Py2 and so on. May resolve names unresolvable in other cases, but may return false results.
   */
  val allowInaccurateResult: Boolean = false,
)

/**
 * @return qname part relative to root
 */
fun QualifiedName.getRelativeNameTo(root: QualifiedName): QualifiedName? {
  if (Collections.indexOfSubList(components, root.components) == -1) {
    return null
  }
  return subQualifiedName(root.componentCount, componentCount)
}

/**
 * Resolves qname of any symbol to appropriate PSI element.
 * Shortcut for [getElementAndResolvableName]
 * @see [getElementAndResolvableName]
 */
@ApiStatus.Internal
fun QualifiedName.resolveToElement(context: QNameResolveContext, stopOnFirstFail: Boolean = false): PsiElement? {
  return getElementAndResolvableName(context, stopOnFirstFail)?.element
}


data class NameAndElement(val name: QualifiedName, val element: PsiElement)

/**
 * Resolves qname of any symbol to PSI element popping tail until element becomes resolved or only one time if stopOnFirstFail
 * @return element and longest name that was resolved successfully.
 * @see [resolveToElement]
 */
@ApiStatus.Internal
fun QualifiedName.getElementAndResolvableName(context: QNameResolveContext, stopOnFirstFail: Boolean = false): NameAndElement? {
  var currentName = QualifiedName.fromComponents(this.components)


  var element: PsiElement? = null


  var lastElement: String? = null
  var psiDirectory: PsiDirectory? = null

  var resolveContext = context.contextAnchor.qualifiedNameResolveContext?.copyWithMembers() ?: return null
  val languageLevel = context.interpreter?.languageLevel ?: LanguageLevel.getDefault()
  if (languageLevel.isPy3K || context.allowInaccurateResult) {
    resolveContext = resolveContext.copyWithPlainDirectories()
  }

  if (context.folderToStart != null) {
    psiDirectory = PsiManager.getInstance(context.contextAnchor.project).findDirectory(context.folderToStart)
  }


  // Drill as deep, as we can
  while (currentName.componentCount > 0 && element == null) {
    // A folder that matches only a prefix of the name drops the module, class and method parts (PY-93409)
    val isPrefix = currentName.componentCount < componentCount
    val acceptable: (PsiElement) -> Boolean = { !(isPrefix && it is PsiDirectory) }

    if (psiDirectory != null) { // Resolve against folder
      // There could be folder and module on the same level. Empty folder should be ignored in this case.
      element = resolveModuleAt(currentName, psiDirectory, resolveContext).filterNot {
        it is PsiDirectory && it.children.filterIsInstance<PyFile>().isEmpty()
      }.firstOrNull(acceptable)
    }

    if (element == null) { // Resolve against roots
      element = resolveQualifiedName(currentName, resolveContext).firstOrNull(acceptable)
    }

    if (element != null || stopOnFirstFail) {
      break
    }
    lastElement = currentName.lastComponent!!
    currentName = currentName.removeLastComponent()
  }

  if (lastElement != null && element is PyClass) {
    // Drill in class

    // First try to find nested class
    val nestedClass = element.findNestedClass(lastElement, true)
    if (nestedClass != null) {
      val newName = currentName.append(lastElement)
      // If this is the last component, return the nested class
      if (newName.componentCount == this.componentCount) {
        return NameAndElement(newName, nestedClass)
      }
      // If there are more components, try to resolve them starting from the nested class
      val remainingName = subQualifiedName(newName.componentCount, componentCount)

      // Try to find a method in the nested class if this is the last component
      if (remainingName.componentCount == 1) {
        val method = nestedClass.findMethodByName(remainingName.lastComponent!!, true, context.evalContext)
        if (method != null) {
          return NameAndElement(this, method)
        }
      }

      // Try to find next level nested class
      val nextComponent = remainingName.firstComponent
      if (nextComponent != null) {
        val nextNestedClass = nestedClass.findNestedClass(nextComponent, true)
        if (nextNestedClass != null) {
          // If we found a nested class, continue resolving from it
          val remainingAfterNext = remainingName.subQualifiedName(1, remainingName.componentCount)
          if (remainingAfterNext.componentCount == 0) {
            return NameAndElement(this, nextNestedClass)
          }
          if (remainingAfterNext.componentCount == 1) {
            val method = nextNestedClass.findMethodByName(remainingAfterNext.lastComponent!!, true, context.evalContext)
            if (method != null) {
              return NameAndElement(this, method)
            }
          }
        }
      }
    }

    // If not a nested class or nested resolution failed, try to find method in current class
    val method = element.findMethodByName(lastElement, true, context.evalContext)
    if (method != null) {
      return NameAndElement(currentName.append(lastElement), method)
    }
  }

  if (element == null && this.firstComponent != null && context.allowInaccurateResult) {
    // If name starts with file which is not in root nor in folders -- use index.
    val nameToFind = this.firstComponent!!
    // A module that resolves only a prefix of the name does not stop the search: another module may resolve all of it
    var best: NameAndElement? = null
    for (pyFile in PyModuleNameIndex.find(nameToFind, context.contextAnchor.project, false)) {
      val folder =
        (if (pyFile.name == PyNames.INIT_DOT_PY) { // We are in folder
          pyFile.virtualFile.parent.parent
        }
        else {
          pyFile.virtualFile.parent
        }) ?: continue
      if (folder == context.folderToStart) continue
      // allowInaccurateResult = false: a second index lookup returns the same files and recurses without end
      val result = getElementAndResolvableName(context.copy(folderToStart = folder, allowInaccurateResult = false)) ?: continue
      if (result.name.componentCount == componentCount) return result
      if (best == null || result.name.componentCount > best.name.componentCount) best = result
    }
    return best
  }
  return if (element != null) NameAndElement(currentName, element) else null
}
