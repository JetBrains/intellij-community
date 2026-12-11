// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.gradleJava.configuration.importModels

import com.intellij.build.events.BuildEventsNls
import com.intellij.build.issue.BuildIssue
import com.intellij.build.issue.BuildIssueQuickFix
import com.intellij.openapi.project.Project
import com.intellij.pom.Navigatable

class KotlinImportModelsBuildIssue(
    override val title: @BuildEventsNls.Title String,
    override val description: @BuildEventsNls.Description String,
) : BuildIssue {
    override val quickFixes: List<BuildIssueQuickFix> get() = emptyList()

    override fun getNavigatable(project: Project): Navigatable? = null
}
