// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.processOutput.common

import com.intellij.openapi.project.Project
import com.intellij.platform.project.projectId
import org.jetbrains.annotations.ApiStatus

/**
 * Whether this error belongs to [project], or `null` when the sender named no project. The topic of the errors is
 * application-wide and each open project listens to it, so a listener shows only the errors of its own project.
 */
@ApiStatus.Internal
fun ExecErrorDto.isOf(project: Project): Boolean? = projectId?.let { it == project.projectId() }
