// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.ui

import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.Change
import org.jetbrains.annotations.ApiStatus

/**
 * Creates the diff producer of a [Change] for the default [ChangesBrowserBase.getDiffRequestProducer].
 *
 * The backend VCS module gives the implementation. Without it, [getInstance] gives `null`, and a browser shows no diff
 * for a [Change] unless its subclass gives a producer.
 */
@ApiStatus.Internal
interface ChangeDiffRequestProducerFactory {
  fun create(project: Project, change: Change): ChangeDiffRequestChain.Producer?

  companion object {
    @JvmStatic
    fun getInstance(): ChangeDiffRequestProducerFactory? = serviceOrNull()
  }
}
