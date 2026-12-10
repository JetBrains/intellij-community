// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.core.filter

import com.intellij.debugger.engine.requests.MethodReturnValueFilter
import com.sun.jdi.Method
import org.jetbrains.kotlin.idea.debugger.core.BOX_METHOD_NAME
import org.jetbrains.kotlin.idea.debugger.core.UNBOX_METHOD_NAME

/**
 * Hides the return values of the methods that the compiler generates for an inline class.
 * `constructor-impl` creates the underlying value, as a constructor of another class does, and a constructor has no return value.
 * `box-impl` and `unbox-impl` convert a value between its boxed and unboxed form, so the value of the method before them is shown.
 */
internal class KotlinInlineClassReturnValueFilter : MethodReturnValueFilter {
    override fun isIgnored(method: Method): Boolean = method.name() in INLINE_CLASS_METHOD_NAMES
}

private const val CONSTRUCTOR_METHOD_NAME = "constructor-impl"

/** A Java method cannot have these names, because they contain `-`. */
private val INLINE_CLASS_METHOD_NAMES = setOf(CONSTRUCTOR_METHOD_NAME, BOX_METHOD_NAME, UNBOX_METHOD_NAME)
