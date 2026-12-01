// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
/**
 * The copy of files, directories, classes and declarations on the ModPlan engine, see
 * {@link com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring}; the general flow is in {@link com.intellij.refactoring.modplan}.
 * <h2>Flow of the engine</h2>
 * The chain of {@link com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring#chain}:
 * <ol>
 *   <li>The requested subjects: files, directories, classes and declarations. A declaration is replaced by its navigation element.</li>
 *   <li>Each file gets an owner: the first registered {@link com.intellij.refactoring.modplan.copy.ModPlanCopyProvider} whose
 *   {@code isOwner} is true, else {@code ModPlanGenericCopyProvider}, which copies the text as it is. A binary file always goes to
 *   {@code ModPlanGenericCopyProvider}, which copies its bytes. A file whose owner is {@code isLegacyOnly} is not supported: the legacy
 *   copy runs.</li>
 *   <li>The target. {@code prepareRequest} of the owner of the request decides it and may ask questions: the first provider in the
 *   extension order that owns a file of the subjects, also a file of a copied directory, as the legacy copy takes the first handler
 *   that can copy them. If no provider owns one, {@link com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring#askTarget} asks
 *   the question of the files.</li>
 *   <li>The engine plans the copies and the directories that the copy creates. It plans once, after the answer about the target.</li>
 *   <li>If the targets hold existing files, the engine asks which of them are overwritten, and which of them are appended to if the owner
 *   {@linkplain com.intellij.refactoring.modplan.copy.ModPlanCopyProvider#canAppendTo can append}. A copy onto a file that is chosen in
 *   neither is dropped.</li>
 *   <li>{@code getCopiedQualifiedNames} of the owner of each copy, after the previous step. The engine joins the maps. Then {@code analyze}
 *   of the owner of each copy, with the joined map.</li>
 *   <li>The final step of the engine runs once, after the last question: it creates the directories, applies the edits of the analyses,
 *   and opens the first copy in the editor if {@link com.intellij.refactoring.modplan.copy.ModPlanCopyOptions#OPEN_IN_EDITOR} is on.
 *   {@link com.intellij.refactoring.modplan.ModPlan.Companion#createPlan} converts the edits into the plan.</li>
 * </ol>
 * <ul>
 *   <li>A provider writes no PSI and shows no UI. It describes the text of a copy with
 *   {@link com.intellij.refactoring.modplan.copy.ModPlanCopyProvider.Copy#writeText}.</li>
 *   <li>The common options are in {@link com.intellij.refactoring.modplan.copy.ModPlanCopyOptions}.</li>
 *   <li>{@code ModPlanCopyFlow} is the copy of the IDE on the engine, behind the registry key {@code refactoring.copyClass.modPlan}; the
 *   legacy copy runs for every element that the engine does not support.</li>
 * </ul>
 */
@ApiStatus.Experimental
package com.intellij.refactoring.modplan.copy;

import org.jetbrains.annotations.ApiStatus;
