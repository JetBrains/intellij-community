// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
/**
 * The pull up on the ModPlan engine, see {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring}; the general flow
 * is in {@link com.intellij.refactoring.modplan}.
 * <h2>Flow of the engine</h2>
 * The chain of {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpRefactoring#chain}:
 * <ol>
 *   <li>The only subject is the source class. A request with no subject, or with more than one, is refused as not applicable.</li>
 *   <li>The owner is the first registered {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpProvider} for which
 *   {@code isOwner} is true. No owner, or an owner that is legacy only, refuses the plan as not supported.</li>
 *   <li>The owner prepares the request, {@code prepare}, and asks the questions: the target class and the members, as the legacy dialog
 *   does. The answers are the option values of {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions}.</li>
 *   <li>The final step runs once, after the last question, with the request that holds every answer:
 *   <ul>
 *     <li>the owner analyzes the request, {@code analyze}, on the physical PSI; a refused analysis refuses the plan;</li>
 *     <li>the edits and the conflicts are the ones of the analysis, and the usages of the preview are its usages;</li>
 *     <li>{@link com.intellij.refactoring.modplan.ModPlan.Companion#createPlan} converts the edits into the plan.</li>
 *   </ul></li>
 *   <li>The write tells the listeners what the legacy processor tells them: the source class and the members before the write, the
 *   target class after it, and {@code fireMemberMoved} for each moved member, after all writes.</li>
 * </ol>
 * <ul>
 *   <li>A provider asks the dialog of its language, decides on the physical PSI and describes the edits; it writes no PSI and shows no
 *   UI. A usage that the user excluded in the preview gets no edit, and the run starts again without a question.</li>
 *   <li>The options are in {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions}. A language adds its own.</li>
 * </ul>
 * <h2>Flow of the IDE</h2>
 * {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpFlow} runs the engine for the legacy handler, behind the registry key
 * {@code refactoring.pullUp.modPlan}:
 * <ol>
 *   <li>The handler keeps its checks and error hints. At the line that opens the dialog it calls {@code ModPlanPullUpFlow.run} first, with
 *   the source class and the selected members.</li>
 *   <li>The flow is off with the key off, and for a source class that {@code isSupported} refuses. The handler then opens the legacy
 *   dialog.</li>
 *   <li>The question of the owner shows the legacy dialog. The selected members are its start selection, see
 *   {@link com.intellij.refactoring.memberPullUp.modplan.ModPlanPullUpOptions#PRESELECTED_MEMBERS}.</li>
 *   <li>The conflicts and the preview come after the question. A cancel of the conflicts asks the question again.</li>
 *   <li>The quick fix does not use the flow: {@code JavaPullUpHandlerBase.createPullUpAction} gives a {@code ModPlanCommandAction}
 *   with no question and no preview, and the key does not matter.</li>
 * </ol>
 */
@ApiStatus.Experimental
package com.intellij.refactoring.memberPullUp.modplan;

import org.jetbrains.annotations.ApiStatus;
