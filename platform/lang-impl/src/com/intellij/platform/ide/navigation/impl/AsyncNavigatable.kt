// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.navigation.impl

import com.intellij.platform.ide.navigation.NavigationOptions
import com.intellij.platform.ide.navigation.NavigationService
import com.intellij.pom.Navigatable
import org.jetbrains.annotations.ApiStatus

/**
 * A [Navigatable] that navigates in a suspending function.
 *
 * A navigatable with its own [navigate] code gives a raw request from [navigationRequest], and the platform runs [navigate] on the EDT.
 * With this interface, [NavigationService] calls [navigateAsync] instead.
 * Keep [navigate] for the callers that cannot suspend.
 * A navigatable that gives a source request from [navigationRequest] does not need this interface.
 * A navigatable that delegates to another navigatable returns the request of that navigatable from [navigationRequest].
 *
 * Java code cannot implement a suspending function, so it implements only [Navigatable].
 */
@ApiStatus.Internal
interface AsyncNavigatable : Navigatable {
  /**
   * Does the navigation of [navigate], but it suspends where [navigate] blocks the EDT.
   * The platform calls it on any dispatcher, and it cancels the call when the navigation is canceled.
   * Return when the navigation ends: the future of a request completes then. An exception fails the navigation.
   *
   * Do not start a navigation through [NavigationService] here: it refuses a navigation inside a navigation.
   * A subclass of `OpenFileDescriptor` calls the suspending `navigate` of [com.intellij.openapi.fileEditor.FileNavigator]
   * where its [navigate] calls `super.navigate`.
   *
   * @param options the options of the caller. [NavigationOptions.requestFocus] holds the argument of [navigate].
   */
  suspend fun navigateAsync(options: NavigationOptions)
}
