// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.modcommand.ModCommand
import com.intellij.profile.codeInspection.InspectionProfileManager
import com.intellij.psi.PsiElement
import org.jetbrains.annotations.ApiStatus
import java.util.function.Consumer

/**
 * Returns a command that changes the options of the tool of [template] in the current inspection profile.
 *
 * [ModCommand.updateInspectionOption] starts from the options of the instance that it gets. A new instance has the
 * default options, so an addition to a list option would drop the values that the profile already has. This function
 * gives it the tool of the current profile instead, so [updater] sees the current options.
 */
@ApiStatus.Internal
fun <T : InspectionProfileEntry> updateProfileInspectionOption(context: PsiElement, template: T, updater: Consumer<T>): ModCommand {
  val profile = InspectionProfileManager.getInstance(context.project).currentProfile
  val currentTool = profile.getUnwrappedTool(template.shortName, context)
  @Suppress("UNCHECKED_CAST")
  val base = if (template.javaClass.isInstance(currentTool)) currentTool as T else template
  return ModCommand.updateInspectionOption(context, base, updater)
}
