// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.navigation.impl

import com.intellij.ide.util.PsiNavigationSupport
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.contextNavigationEditor
import com.intellij.openapi.fileEditor.history.IdeDocumentHistory
import com.intellij.openapi.fileEditor.history.NavigationHistoryContext
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.navigation.impl.RawNavigationRequest
import com.intellij.platform.ide.navigation.AsyncNavigatable
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.RequestedEditor
import com.intellij.pom.Navigatable
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.PsiElementBase
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.CompositePsiElement
import com.intellij.psi.impl.source.tree.LazyParseablePsiElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.util.ReflectionUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus

@Service(Service.Level.PROJECT)
class IdeNavigationServiceExecutor {
  companion object {
    fun getInstance(project: Project): IdeNavigationServiceExecutor = project.service<IdeNavigationServiceExecutor>()
    suspend fun getInstanceAsync(project: Project): IdeNavigationServiceExecutor = project.serviceAsync<IdeNavigationServiceExecutor>()
  }

  suspend fun navigate(request: RawNavigationRequest, options: NavigationOptions) {
    navigate(request.navigatable, options)
  }

  /**
   * The same as `navigatable.navigate(options.requestFocus)`.
   * A descriptor, and a PSI element that navigates through its descriptor, do not wait for the editors on the EDT.
   */
  suspend fun navigate(navigatable: Navigatable, options: NavigationOptions) {
    options as NavigationOptions.Impl
    when (navigatable) {
      is OpenFileDescriptor if navigatable.keepsBaseNavigation() -> {
        navigate(navigatable, options)
      }
      is AsyncNavigatable -> {
        navigatable.navigateAsync(options)
      }
      else -> {
        val descriptor = platformDescriptor(navigatable)
        if (descriptor == null) {
          withContext(Dispatchers.EDT) {
            navigatable.navigate(options.requestFocus)
          }
          return
        }

        try {
          navigate(descriptor, options)
        }
        finally {
          descriptor.dispose()
        }
      }
    }
  }

  private suspend fun navigate(descriptor: OpenFileDescriptor, options: NavigationOptions.Impl) {
    val editor = when (val requestedEditor = options.requestedEditor) {
      is RequestedEditor.Specific -> requestedEditor.editor
      RequestedEditor.Unspecified -> withContext(Dispatchers.EDT) {
        contextNavigationEditor()
      }
      RequestedEditor.None -> null
    }
    serviceAsync<FileNavigator>().navigate(descriptor, options.requestFocus, editor)
  }
}

/**
 * @return the descriptor that the `navigate` of [navigatable] navigates to, for a PSI element that keeps the `navigate` of the platform;
 * `null` for any other navigatable. The caller disposes the descriptor.
 */
private suspend fun platformDescriptor(navigatable: Navigatable): OpenFileDescriptor? {
  if (navigatable !is PsiElement) {
    return null
  }
  return readAction {
    if (navigatable.isValid && navigatesThroughDescriptor(navigatable)) {
      (PsiNavigationSupport.getInstance().getDescriptor(navigatable) as? OpenFileDescriptor)?.takeIf { it.keepsBaseNavigation() }
    }
    else {
      null
    }
  }
}

private fun navigatesThroughDescriptor(element: PsiElement): Boolean {
  val declaringClass = ReflectionUtil.getMethodDeclaringClass(element.javaClass, "navigate", Boolean::class.javaPrimitiveType)
  return declaringClass == PsiFileImpl::class.java ||
         declaringClass == PsiElementBase::class.java ||
         declaringClass == CompositePsiElement::class.java ||
         declaringClass == LeafPsiElement::class.java ||
         declaringClass == LazyParseablePsiElement::class.java
}

/**
 * Runs [action] and records its navigation side effect in [IdeDocumentHistory]:
 * the current place is captured before the action starts and is committed as a back-history entry
 * after the action completes.
 *
 * NB: failed and no-op navigation leaves no history entry.
 * Command-based history recording is suppressed only for commands executed by [action], so unrelated
 * navigation commands may still contribute their own history entries while [action] is suspended.
 */
@ApiStatus.Internal
suspend fun <T> performNavigationHistoryAware(project: Project, action: suspend () -> T): T {
  // Keep creation and processing atomic with respect to caller cancellation
  val commitAfterNavigation = withContext(Dispatchers.EDT + NonCancellable) {
    project.serviceAsync<IdeDocumentHistory>().prepareHistorySnapshot()
  }

  return try {
    withContext(NavigationHistoryContext.withContextElement(commitAfterNavigation)) {
      action()
    }
  } finally {
    withContext(Dispatchers.EDT + NonCancellable) {
      commitAfterNavigation.commitIfChanged()
    }
  }
}
