// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.changes.actions.diff

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ui.ChangeDiffRequestChain
import com.intellij.openapi.vcs.changes.ui.ChangeDiffRequestProducerFactory

internal class ChangeDiffRequestProducerFactoryImpl : ChangeDiffRequestProducerFactory {
  override fun create(project: Project, change: Change): ChangeDiffRequestChain.Producer? =
    ChangeDiffRequestProducer.create(project, change)
}
