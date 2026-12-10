// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
/**
 * The change signature on the ModPlan engine, see
 * {@link com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureRefactoring}; the general flow is in
 * {@link com.intellij.refactoring.modplan}.
 * <h2>Flow of the engine</h2>
 * The chain of {@link com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureRefactoring#chain}:
 * <ol>
 *   <li>The request has exactly one subject, the method, and the subject is valid. Else the run is refused with
 *   {@code NOT_APPLICABLE}.</li>
 *   <li>The subject gets an owner: the first registered
 *   {@link com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureProvider} that is applicable. There is no generic
 *   provider. A subject with no owner, or with an owner that is legacy only for it, is refused with {@code NOT_SUPPORTED}, so the
 *   interactive change signature runs the legacy flow.</li>
 *   <li>The owner prepares the request, {@code prepareRequest}, and may ask whether the base method changes. The preparation gives the
 *   method that changes, or null, which refuses the run.</li>
 *   <li>The engine parses {@link com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureOptions#PARAMETERS} from the
 *   request after the preparation into a
 *   {@link com.intellij.refactoring.modplan.changeSignature.ModPlanSignatureChange}. A text that cannot be parsed refuses the run. A
 *   method in a place that cannot be written, such as a base method in a library, refuses the run too.</li>
 *   <li>The owner analyzes the method with the change, {@code analyze}, and may ask questions; the analysis is a final step.</li>
 *   <li>The final step of the engine runs once, after the last question, with the request that holds every answer:
 *   <ul>
 *     <li>it runs the analysis; a refused analysis refuses the plan;</li>
 *     <li>{@link com.intellij.refactoring.modplan.ModPlan.Companion#createPlan} converts the edits of the analysis into the plan.</li>
 *   </ul></li>
 * </ol>
 * <ul>
 *   <li>A provider finds the usages of the method and describes their edits; it writes no PSI and shows no UI. The provider edits the
 *   method itself too.</li>
 *   <li>The common options are in {@link com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureOptions}: the new
 *   parameter list and the change of the base method.</li>
 *   <li>The interactive change signature of the IDE stays on the legacy flow. The engine serves the callers with no dialog, such as MCP
 *   and LSP.</li>
 * </ul>
 */
@ApiStatus.Experimental
package com.intellij.refactoring.modplan.changeSignature;

import org.jetbrains.annotations.ApiStatus;
