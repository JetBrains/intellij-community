// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.java.JavaLanguage
import com.intellij.lang.jvm.DefaultJvmElementVisitor
import com.intellij.lang.jvm.JvmElementVisitor
import com.intellij.lang.jvm.JvmMethod
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTypes
import com.intellij.psi.util.InheritanceUtil
import org.jetbrains.annotations.Nls
import org.jetbrains.idea.devkit.DevKitBundle

private const val OPEN_FILE_DESCRIPTOR = "com.intellij.openapi.fileEditor.OpenFileDescriptor"
private const val ASYNC_NAVIGATABLE = "com.intellij.platform.ide.navigation.AsyncNavigatable"
private const val STATE_PRESERVING_NAVIGATABLE = "com.intellij.pom.StatePreservingNavigatable"
private const val NAVIGATE_ASYNC: @NlsSafe String = "navigateAsync"

internal class NavigateWithoutNavigateAsyncInspection : DevKitJvmInspection() {
  override fun isAllowed(holder: ProblemsHolder): Boolean {
    return super.isAllowed(holder) && DevKitInspectionUtil.isClassAvailable(holder, ASYNC_NAVIGATABLE)
  }

  override fun buildVisitor(project: Project, sink: HighlightSink, isOnTheFly: Boolean): JvmElementVisitor<Boolean?> {
    return object : DefaultJvmElementVisitor<Boolean> {
      override fun visitMethod(method: JvmMethod): Boolean {
        val problem = (method as? PsiMethod)?.let(::navigateOverrideProblem)
        if (problem != null) {
          sink.highlight(problem)
        }
        return true
      }
    }
  }
}

/**
 * @return the problem of [method] when it is a `navigate` override that the suspending callers of the platform do not reach
 */
private fun navigateOverrideProblem(method: PsiMethod): @Nls String? {
  if (method.name != "navigate") return null
  val parameterTypes = method.parameterList.parameters.map { it.type }
  if (parameterTypes.isEmpty() || parameterTypes.size > 2 || parameterTypes.any { it != PsiTypes.booleanType() }) return null
  val psiClass = method.containingClass ?: return null
  // only `StatePreservingNavigatable` has `navigate(requestFocus, preserveState)`
  if (parameterTypes.size == 2 && !InheritanceUtil.isInheritor(psiClass, STATE_PRESERVING_NAVIGATABLE)) return null

  val superClass = psiClass.superClass
  if (superClass != null && InheritanceUtil.isInheritor(superClass, ASYNC_NAVIGATABLE)) {
    if (psiClass.findMethodsByName(NAVIGATE_ASYNC, false).isNotEmpty()) return null
    return DevKitBundle.message("inspections.navigate.without.navigate.async.inherited.async.message")
  }
  if (InheritanceUtil.isInheritor(psiClass, ASYNC_NAVIGATABLE)) {
    // the class implements the interface itself, so `navigateAsync` is its own
    return null
  }
  if (parameterTypes.size == 1 && psiClass.qualifiedName != OPEN_FILE_DESCRIPTOR && InheritanceUtil.isInheritor(psiClass, OPEN_FILE_DESCRIPTOR)) {
    // Java code cannot implement a suspending function
    val key = if (method.language == JavaLanguage.INSTANCE) "inspections.navigate.without.navigate.async.java.message"
    else "inspections.navigate.without.navigate.async.message"
    return DevKitBundle.message(key)
  }
  return null
}
