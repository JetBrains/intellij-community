// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.ui.docking.impl

import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.project.Project
import com.intellij.ui.docking.DockManager
import org.jetbrains.annotations.ApiStatus

/** The dock manager of a project, when it exists. */
@ApiStatus.Internal
fun dockManagerIfCreated(project: Project): DockManager? = project.serviceIfCreated<DockManager>()
