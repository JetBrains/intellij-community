// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.debugger.engine.requests

import com.intellij.openapi.extensions.ExtensionPointName
import com.sun.jdi.Method
import org.jetbrains.annotations.ApiStatus

/**
 * Hides the return values of methods that a compiler generates and a user does not call, such as the methods of a Kotlin inline class.
 * A [ReturnValueWatcher] does not record the return value of an ignored method, so it keeps the return value of the method before it.
 */
@ApiStatus.Internal
interface MethodReturnValueFilter {
  /** Returns true if a [ReturnValueWatcher] must not record the return value of [method]. Called on the debugger manager thread. */
  fun isIgnored(method: Method): Boolean

  companion object {
    private val EP: ExtensionPointName<MethodReturnValueFilter> = ExtensionPointName.create("com.intellij.debugger.methodReturnValueFilter")

    /** Returns true if a filter ignores the return value of [method]. */
    @JvmStatic
    fun isReturnValueIgnored(method: Method): Boolean = EP.extensionList.any { it.isIgnored(method) }
  }
}
