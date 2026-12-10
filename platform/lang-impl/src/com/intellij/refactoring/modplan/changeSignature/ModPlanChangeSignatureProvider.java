// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.changeSignature;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanFinalStep;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The language side of the change signature on the ModPlan engine: it finds the usages of a method and describes how to edit them. It
 * writes no PSI, shows no UI and opens no modal progress. The engine calls {@link #prepareRequest}, then {@link #analyze}, see
 * {@link com.intellij.refactoring.modplan.changeSignature}. Read the options from {@code chainBuilder.getRequest()}: only it holds the
 * answers so far.
 * <p>
 * <b>A new language.</b>
 * <ol>
 *   <li>Implement this interface and register it as {@code <refactoring.modPlanChangeSignatureProvider implementation="..."/>}. A method
 *   that no provider owns is refused with {@code NOT_SUPPORTED}, so the interactive change signature runs the legacy flow.</li>
 *   <li>{@link #isApplicable}: a cheap check of the element, such as its language or its class.</li>
 *   <li>{@link com.intellij.openapi.project.DumbAware}: only if the questions and the analysis work without indexes. Otherwise the
 *   method is not supported in dumb mode, and the legacy change signature runs.</li>
 *   <li>{@link #prepareRequest}: return the method that changes. For an override, ask whether the base method changes, with a question
 *   of {@link ModPlanChangeSignatureOptions#CHANGE_BASE_METHOD}.</li>
 *   <li>{@link #analyze}: search the usages and return {@code chainBuilder.finish(request -> new ModPlanAnalysisResult.Found(edits,
 *   conflicts))}. Put the search inside the step, so that it runs after every question of the run.</li>
 *   <li>Keep the options of the language in one class: a headless caller, such as MCP or LSP, answers the questions with them.</li>
 *   <li>Test the headless run with {@code ModPlanChangeSignatureRefactoring.getInstance().plan(request)}, and the questions with
 *   {@code ModPlanTestUtil.runAnswering}.</li>
 * </ol>
 */
public interface ModPlanChangeSignatureProvider {
  ExtensionPointName<ModPlanChangeSignatureProvider> EP_NAME =
    ExtensionPointName.create("com.intellij.refactoring.modPlanChangeSignatureProvider");

  /**
   * Cheap ownership check, no search. The first provider in the extension order that answers true owns the subject.
   */
  @RequiresReadLock
  boolean isApplicable(@NotNull SymbolPointer subject);

  /**
   * Whether only the legacy change signature can change {@code subject}, which this provider owns. True refuses the run with
   * {@code NOT_SUPPORTED} before any search, and the interactive change signature runs the legacy flow. No search here.
   */
  @ApiStatus.Internal
  @RequiresReadLock
  default boolean isLegacyOnly(@NotNull SymbolPointer subject) {
    return false;
  }

  /**
   * Decides which method changes: {@code subject}, or the base method that it overrides. The legacy change signature also changes the
   * base method, so that the whole hierarchy keeps one signature. It searches no usages.
   *
   * @param chainBuilder holds the request of the caller with the answers so far
   * @param subject      the requested method, which this provider owns
   * @return the chain that ends with the method that changes: {@code chainBuilder.passValue(...)} if nothing is asked,
   * {@code chainBuilder.ask(question, answered -> answered.passValue(...))} for the question of
   * {@link ModPlanChangeSignatureOptions#CHANGE_BASE_METHOD}. A null value refuses the run
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  @NotNull ModPlanChain<@Nullable SymbolPointer> prepareRequest(@NotNull ModPlanChainBuilder chainBuilder, @NotNull SymbolPointer subject);

  /**
   * Finds the usages of {@code method} and gives the edits and the conflicts of the change, the edit of the method itself included.
   * Called once, after {@link #prepareRequest}. No PSI writes, no UI, no modal progress.
   * <p>
   * End the chain with {@link ModPlanChainBuilder#finish}: the engine runs its step at the end of the run, after every question. Put
   * into the step all that needs no answer: the search, the conflicts and the edits. The step captures only smart pointers and
   * {@link SymbolPointer}s, see {@link ModPlanFinalStep}.
   *
   * @param chainBuilder holds the request of the caller with the answers so far
   * @param method       the method that {@link #prepareRequest} returned
   * @param change       the new parameter list, which the engine parsed from {@link ModPlanChangeSignatureOptions#PARAMETERS}
   * @return the chain that ends with the step of the analysis: {@link ModPlanAnalysisResult.Found} with the edits and the conflicts, or
   * {@link ModPlanAnalysisResult.Refused} if the method cannot change, which refuses the run
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  @NotNull ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> analyze(@NotNull ModPlanChainBuilder chainBuilder,
                                                                         @NotNull SymbolPointer method,
                                                                         @NotNull ModPlanSignatureChange change);
}
