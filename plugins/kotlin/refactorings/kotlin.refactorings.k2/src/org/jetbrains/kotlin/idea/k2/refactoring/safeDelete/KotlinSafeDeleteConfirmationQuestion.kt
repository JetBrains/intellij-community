// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.safeDelete

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.refactoring.RefactoringBundle
import com.intellij.refactoring.modplan.ModPlanOption
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanQuestion
import com.intellij.util.concurrency.annotations.RequiresEdt

/**
 * The yes-or-no question of the legacy safe delete: the message dialog of [chooser], such as whether to delete the expected declaration
 * together with the actual ones. The ModPlan safe delete asks [chooser] itself.
 *
 * @param chooser the question and its option; also the fallback for a client without the dialog
 */
internal class KotlinSafeDeleteConfirmationQuestion(private val chooser: ModPlanQuestion.Chooser<Boolean>) : ModPlanQuestion.Custom {
    override fun options(): List<ModPlanOption<*>> = listOf(chooser.option())

    @RequiresEdt
    override fun ask(project: Project, currentValues: ModPlanOptionValues): ModPlanOptionValues {
        val answer = Messages.showYesNoDialog(chooser.question(), RefactoringBundle.message("safe.delete.title"), Messages.getQuestionIcon())
        return currentValues.with(chooser.option(), answer == Messages.YES)
    }

    override fun fallback(): ModPlanQuestion.Chooser<Boolean> = chooser
}
