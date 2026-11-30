// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.navbar.frontend

import com.intellij.openapi.project.Project
import com.intellij.platform.navbar.NavBarVmItem

/** The items of a navigation bar, and the project whose [NavBarServiceDelegate] gave them. The bar navigates through that project. */
internal class NavBarModel(val project: Project, val items: List<NavBarVmItem>)
