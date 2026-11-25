// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.refactoring.move.processor.conflict

import com.intellij.psi.PsiElement
import com.intellij.util.containers.MultiMap
import org.jetbrains.kotlin.idea.base.resources.KotlinBundle
import org.jetbrains.kotlin.idea.core.isInSourceWithoutDirectoryPackage
import org.jetbrains.kotlin.idea.k2.refactoring.move.descriptor.K2MoveTargetDescriptor

/**
 * Reports an existing target file with another package, in a directory that gives no package.
 * The moved declarations get the package of that file, not the selected package.
 */
internal fun checkExistingTargetFilePackageConflict(target: K2MoveTargetDescriptor.File): MultiMap<PsiElement, String> {
    val conflicts = MultiMap<PsiElement, String>()
    val existingFile = target.getTarget() ?: return conflicts
    if (!existingFile.isInSourceWithoutDirectoryPackage()) return conflicts
    if (existingFile.packageFqName == target.pkgName) return conflicts
    val message = KotlinBundle.message(
        "the.file.0.in.the.destination.has.the.package.1.not.2",
        target.fileName,
        existingFile.packageFqName.asString(),
        target.pkgName.asString()
    )
    conflicts.putValue(existingFile.packageDirective ?: existingFile, message)
    return conflicts
}
