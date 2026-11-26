// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.InspectionProfileEntry
import com.intellij.codeInspection.util.IntentionFamilyName
import com.intellij.codeInspection.util.IntentionName
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandAction
import com.intellij.modcommand.Presentation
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

/**
 * An option of a chooser that changes the options of the tool of [template] in the current inspection profile,
 * see [updateProfileInspectionOption]. A batch run cannot change options, so the action is not available there.
 */
@ApiStatus.Internal
class PyUpdateInspectionOptionAction<T : InspectionProfileEntry>(
  private val name: @IntentionName String,
  private val familyName: @IntentionFamilyName String,
  private val template: T,
  private val updater: Consumer<T>,
) : ModCommandAction {
  override fun getFamilyName(): String = familyName

  override fun getPresentation(context: ActionContext): Presentation = Presentation.of(name)

  override fun perform(context: ActionContext): ModCommand = updateProfileInspectionOption(context.file(), template, updater)

  override fun availableInBatchMode(): Boolean = false
}
