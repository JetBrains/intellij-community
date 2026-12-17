// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.base.analysisApiPlatform

import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.project.Project
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.name.Name

/**
 * Reports whether a scope can have a top level declaration with a given name.
 *
 * Currently not supposed to be active in regular IntelliJ IDEA.
 *
 * See LSP-1689.
 */
@ApiStatus.Internal
interface KotlinMayHaveDeclarationService {
    val isEnabled: Boolean

    /** Reports whether the package can have a top level function or property with the name in a file of [scope]. */
    fun mayHaveTopLevelKotlinCallableDeclaration(packageFqName: FqName, name: Name, scope: GlobalSearchScope): Boolean

    /** Reports whether [scope] can have a top level class, object or type alias with the ID. */
    fun mayHaveTopLevelKotlinClassLikeDeclaration(classId: ClassId, scope: GlobalSearchScope): Boolean

    companion object {
        fun getInstanceOrNull(project: Project): KotlinMayHaveDeclarationService? = project.serviceOrNull()
    }
}
