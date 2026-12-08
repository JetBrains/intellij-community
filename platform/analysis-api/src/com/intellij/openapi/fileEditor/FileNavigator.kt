// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.util.concurrent.CompletableFuture

interface FileNavigator {
  companion object {
    @JvmStatic
    fun getInstance(): FileNavigator = service<FileNavigator>()
  }

  fun canNavigate(descriptor: OpenFileDescriptor): Boolean = descriptor.file.isValid

  fun canNavigateToSource(descriptor: OpenFileDescriptor): Boolean = descriptor.file.isValid

  fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean)

  /**
   * Submits the navigation to [descriptor] and returns at once. Use it from code that cannot suspend.
   *
   * The future completes when the navigation ends, and it completes exceptionally when the navigation fails.
   * The future is canceled when the project closes. Canceling the future cancels the navigation, but it does not close an open tab.
   */
  @ApiStatus.Experimental
  fun requestNavigate(descriptor: OpenFileDescriptor, requestFocus: Boolean): CompletableFuture<Void?> {
    return submitEditorRequest(descriptor.project) {
      navigate(descriptor, requestFocus, requestedEditor = null)
      null
    }
  }

  /**
   * Navigates [descriptor] in [requestedEditor] if it shows the requested file,
   * falling back to a platform-chosen editor otherwise.
   *
   * Pass `null` as [requestedEditor] when no specific editor is provided.
   *
   * The default implementation calls the blocking [navigate] on the EDT and ignores [requestedEditor].
   */
  @ApiStatus.Experimental
  suspend fun navigate(descriptor: OpenFileDescriptor, requestFocus: Boolean, requestedEditor: Editor?) {
    withContext(Dispatchers.EDT) {
      navigate(descriptor, requestFocus)
    }
  }

  fun navigateInEditor(descriptor: OpenFileDescriptor, requestFocus: Boolean): Boolean

  /**
   * The descriptor that opens the file of [descriptor] in the project that holds the file. The default gives back
   * [descriptor].
   *
   * A frame can show more than one project. A caller that opens an editor through [FileEditorManager] and not through
   * [navigate] calls it first, and then takes the [FileEditorManager] of the project of the result.
   */
  @ApiStatus.Internal
  fun descriptorInHolder(descriptor: OpenFileDescriptor): OpenFileDescriptor = descriptor

  /**
   * Serves [OpenFileDescriptor.requestNavigate]: it navigates the way [descriptor] itself navigates.
   * The default runs the blocking `navigate` of [descriptor] on the EDT.
   */
  @ApiStatus.Internal
  fun requestDescriptorNavigation(descriptor: OpenFileDescriptor, requestFocus: Boolean): CompletableFuture<Void?> {
    return submitEditorRequest(descriptor.project) {
      descriptor.navigate(requestFocus)
      null
    }
  }
}
