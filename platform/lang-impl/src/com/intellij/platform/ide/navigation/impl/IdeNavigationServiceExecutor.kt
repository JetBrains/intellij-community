// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.navigation.impl

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.fileEditor.FileNavigator
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.contextNavigationEditor
import com.intellij.openapi.fileEditor.ex.IdeDocumentHistory
import com.intellij.openapi.fileEditor.impl.NavigationHistoryContext
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.navigation.impl.RawNavigationRequest
import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.RequestedEditor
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

  suspend fun navigate(request: RawNavigationRequest, options: NavigationOptions.Impl) {
    val navigatable = request.navigatable
    when (navigatable) {
      is OpenFileDescriptor if navigatable.keepsBaseNavigation() -> {
        val editor = when (val requestedEditor = options.requestedEditor) {
          is RequestedEditor.Specific -> requestedEditor.editor
          RequestedEditor.Unspecified -> withContext(Dispatchers.EDT) {
            contextNavigationEditor()
          }
          RequestedEditor.None -> null
        }
        serviceAsync<FileNavigator>().navigate(navigatable, options.requestFocus, editor)
      }
      is AsyncNavigatable -> {
        navigatable.navigateAsync(options.requestFocus)
      }
      else -> {
        withContext(Dispatchers.EDT) {
          navigatable.navigate(options.requestFocus)
        }
      }
    }
  }
}

/**
 * A subclass that does not override [OpenFileDescriptor.navigate] navigates through [FileNavigator], as the base class does.
 * The suspending `navigate` of the navigator then replaces the blocking one.
 */
private fun OpenFileDescriptor.keepsBaseNavigation(): Boolean {
  return ReflectionUtil.getMethodDeclaringClass(javaClass, "navigate", Boolean::class.java) == OpenFileDescriptor::class.java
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
