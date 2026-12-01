// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.atomic.AtomicLong

/**
 * The base of a [TechnologyFilter] that a test installs as the service.
 *
 * All filters of the tests share one modification count, and each new filter grows it.
 * A cache keeps a result of a filter with the count only, so a new filter never gets a result of an old filter.
 */
@TestOnly
@ApiStatus.Internal
abstract class FakeTechnologyFilterBase : TechnologyFilter {
  init {
    modificationCount.incrementAndGet()
  }

  final override fun getModificationCount(project: Project): Long = modificationCount.get()

  /** Call it after each change of a result of [isRestricted] or [isApplicable]. */
  protected fun incModificationCount() {
    modificationCount.incrementAndGet()
  }
}

private val modificationCount = AtomicLong()
