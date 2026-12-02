// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.psi

import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.ApiStatus
import kotlin.reflect.KProperty

@ApiStatus.Internal
class CopyablePsiUserDataProperty<in R : PsiElement, T : Any>(val key: Key<T>) {
    operator fun getValue(thisRef: R, property: KProperty<*>): T? = thisRef.getCopyableUserData(key)

    operator fun setValue(thisRef: R, property: KProperty<*>, value: T?) {
        thisRef.putCopyableUserData(key, value)
    }
}