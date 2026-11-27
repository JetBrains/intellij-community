// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.extensions

import org.jetbrains.annotations.ApiStatus

/**
 * Documents extensions that are aware of technology mappings.
 *
 * @see TechnologyFilter
 */
@ApiStatus.Experimental
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY, AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
annotation class TechnologyAware
