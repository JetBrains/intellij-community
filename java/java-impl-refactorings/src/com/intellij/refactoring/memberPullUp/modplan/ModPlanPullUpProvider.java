// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.memberPullUp.modplan;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.refactoring.modplan.ModPlanAnalysisResult;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanChainBuilder;
import com.intellij.refactoring.modplan.ModPlanRefactoring;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.List;
import java.util.function.Supplier;

/**
 * The language side of the pull up on the ModPlan engine: it asks the target class and the members, and it describes the change. It
 * writes no PSI, shows no UI and opens no modal progress. The subject of the request is the source class, one {@link SymbolPointer}.
 * <p>
 * The owner of the source class is the first provider in the extension order for which {@link #isOwner} is true. A source class that no
 * provider owns is not supported. Only the owner works for it, as the legacy handler of the language does.
 * <p>
 * <b>The order of the calls.</b> The engine calls the owner in this order, in one run:
 * <ol>
 *   <li>{@link #isOwner} finds the owner.</li>
 *   <li>{@link #hasTargetClass} runs only for an entry with no dialog, such as LSP, before it offers the pull up. The IDE handler checks
 *   the same in its own way.</li>
 *   <li>{@link #prepare} asks the questions of the language, such as the dialog of the legacy handler. Its answers are the option values
 *   {@link ModPlanPullUpOptions#TARGET_CLASS}, {@link ModPlanPullUpOptions#MEMBERS} and {@link ModPlanPullUpOptions#ABSTRACT_MEMBERS}. It
 *   may refuse, see {@link Preparation}: then {@link #analyze} does not run.</li>
 *   <li>{@link #analyze} runs in the final step, after the last question, with the request that holds every answer. A run that starts
 *   again, such as after the exclusion of a usage in the preview, calls it again and asks nothing.</li>
 *   <li>The engine writes the edits of the {@link Analysis} on copies, as one command. Then it tells the listeners about the move, with
 *   {@link WriteEvents#membersToMove} before the write and {@link WriteEvents#movedMembers} after it. Both come from the analysis, and
 *   the provider has no method that runs after the write.</li>
 * </ol>
 * <p>
 * <b>A new language.</b>
 * <ol>
 *   <li>Implement this interface for the classes of the language. Register it as {@code com.intellij.refactoring.modPlanPullUpProvider}
 *   in the plugin XML of the language, in the order of its {@code refactoring.pullUpHelperFactory}.</li>
 *   <li>{@link #prepare} asks the legacy dialog as a {@link com.intellij.refactoring.modplan.ModPlanQuestion.Custom} with a
 *   {@code fallback()} form, and ends with {@code chainBuilder.passValue(Preparation.READY)}.</li>
 *   <li>{@link #analyze} reads the answers from the request, decides on the physical PSI, and gives the edits that carry the decision out.
 *   An edit runs on a copy of one file and sees no other file, so an edit resolves nothing.</li>
 * </ol>
 * <p>
 * <b>A migration of a legacy helper.</b> A language whose {@code PullUpHelper} exists keeps it. Its {@link #analyze} runs the helper on
 * the copies inside one {@code ModPlanEdit.Update}. The decisions that the helper takes after the write, such as the move of the field
 * initializers, move into {@link #analyze}: it takes them on the original elements, before the write.
 * <p>
 * For example, the members {@code foo} and {@code bar} of {@code p.A} go to {@code p.Base}. The request holds {@code targetClass = p.Base}
 * and the keys of {@code foo} and {@code bar} as {@code members}.
 * <pre>{@code
 * class Base {}
 * class A extends Base {
 *   void foo() {}
 *   void bar() {}
 * }
 * }</pre>
 * After:
 * <pre>{@code
 * class Base {
 *   void foo() {}
 *   void bar() {}
 * }
 * class A extends Base {}
 * }</pre>
 * <p>
 * <b>Differences from legacy of every provider.</b> The engine causes them, so they hold for each language:
 * <ul>
 *   <li>{@code fireMemberMoved} comes for all members after all writes. Legacy fires it for each member, before the next member.</li>
 *   <li>A provider that gives no {@link WriteEvents#sourceClass} gets no {@code fireMemberMoved}.</li>
 *   <li>The check of the conflicts sees the chosen members as checked. Legacy tests give the processor members that are not checked.</li>
 *   <li>The preview node of the code usages has the default text of the flow, not "Class to pull up members to ...".</li>
 * </ul>
 */
@ApiStatus.Experimental
public interface ModPlanPullUpProvider {
  ExtensionPointName<ModPlanPullUpProvider> EP_NAME = ExtensionPointName.create("com.intellij.refactoring.modPlanPullUpProvider");

  /** @return whether the provider owns {@code sourceClass}; the answer is cheap and searches nothing */
  @RequiresReadLock
  boolean isOwner(@NotNull SymbolPointer sourceClass);

  /**
   * An entry with no dialog to guard it, such as LSP, asks this before it offers the pull up. The IDE handler of a language checks the same
   * in its own way, with an error hint.
   *
   * @return whether {@code sourceClass} has a class that the members can go to
   */
  @RequiresReadLock
  boolean hasTargetClass(@NotNull SymbolPointer sourceClass);

  /**
   * Asks the target class and the members. The chain ends with a {@link Preparation}: {@link Preparation#READY} goes on to
   * {@link #analyze}, and {@link Preparation#refused} ends the run with a refused plan.
   * <p>
   * The function after a question holds no live PSI, see {@link ModPlanChain}.
   *
   * @return the chain of the questions
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  @NotNull ModPlanChain<Preparation> prepare(@NotNull ModPlanChainBuilder chainBuilder, @NotNull SymbolPointer sourceClass);

  /**
   * Gives the edits, the conflicts and the usages of the pull up. It is a plain function: it asks nothing.
   * <p>
   * A usage that {@link ModPlanRefactoring#isExcluded} says the user excluded gets no edit.
   *
   * @param request holds every answer of {@link #prepare}
   * @param ready the result of {@link #prepare}, with the duplicates that the user chose. A provider that has no duplicates ignores it.
   * @return the edits and the conflicts, or a refusal
   */
  @RequiresReadLock
  @RequiresBackgroundThread
  @NotNull Analysis analyze(@NotNull SymbolPointer sourceClass, @NotNull ModPlanRequest request, @NotNull Preparation.Ready ready);

  /** What {@link #prepare} decides: the run goes on, or it ends with a refusal. */
  sealed interface Preparation {
    /** The answers are in the request, there is no duplicate to replace, and the run goes on to {@link #analyze}. */
    Preparation READY = new Ready(List.of());

    /** @return the run ends with a refused plan for {@code reason}, and {@link #analyze} does not run */
    static @NotNull Preparation refused(@NotNull ModPlanAnalysisResult.RefusedReason reason) {
      return new Refused(reason);
    }

    /** @return the run goes on to {@link #analyze}, which replaces {@code duplicates} by a call of the moved method */
    static @NotNull Ready ready(@NotNull List<Duplicate> duplicates) {
      return new Ready(List.copyOf(duplicates));
    }

    /** @param duplicates the code fragments that the user chose to replace by a call of a moved method; empty if there is none */
    record Ready(@NotNull @Unmodifiable List<Duplicate> duplicates) implements Preparation {
    }

    /** @param reason why the run ends */
    record Refused(@NotNull ModPlanAnalysisResult.RefusedReason reason) implements Preparation {
    }
  }

  /**
   * A code fragment that does the same as a moved method. The legacy step replaces it by a call of the moved method.
   * <p>
   * The record holds smart pointers and texts, no live PSI. For example, the method {@code foo} of {@code A} moves to {@code Base}, and
   * {@code B extends A} has the statements of its body in {@code bar}. The fragment is {@code start} to {@code end}, the first and the
   * last statement. After the move, {@code bar} calls {@code foo()}.
   * <p>
   * An example with a new return type, where no class overrides {@code foo} after the move:
   * <pre>{@code
   * class A {}
   * class AImpl1 extends A { Object foo() { return "x"; } }                    // foo goes up to A
   * class AImpl2 extends A { String bar() { String s = "x"; return s; } }      // the fragment: String s = "x"; return s;
   * // changedReturnType is "java.lang.String": A.foo() returns String, so that bar() can return foo()
   * }</pre>
   *
   * @param memberKey          the key of the moved method, as {@link ModPlanPullUpOptions#createMemberKey} makes it
   * @param methodName         the name of the moved method, as the question shows it
   * @param matchKey           the key of the fragment: the name of the method and the place of {@code start}. The user answer lists it.
   * @param start              the first element of the fragment
   * @param end                the last element of the fragment
   * @param changedReturnType  the text of the new return type of the moved method, or null if the replacement keeps it. The replacement
   *                           of a fragment that returns a narrower type makes the method return that type.
   */
  record Duplicate(@NotNull String memberKey,
                   @NotNull String methodName,
                   @NotNull String matchKey,
                   @NotNull SmartPsiElementPointer<PsiElement> start,
                   @NotNull SmartPsiElementPointer<PsiElement> end,
                   @Nullable String changedReturnType) {
  }

  /**
   * The answer of {@link #analyze}. A provider that refuses gives {@link #createRefusal}.
   *
   * @param result the edits and the conflicts, or a refusal
   * @param usages the places that a preview shows: the references to the static members
   * @param events the data that the engine gives to the listeners of the write
   */
  record Analysis(@NotNull ModPlanAnalysisResult result,
                  @NotNull @Unmodifiable List<SmartPsiFileRange> usages,
                  @NotNull WriteEvents events) {
    /** @return the analysis of a refusal, with no usage and {@link WriteEvents#NONE} */
    public static @NotNull Analysis createRefusal(@NotNull ModPlanAnalysisResult.RefusedReason reason) {
      return new Analysis(new ModPlanAnalysisResult.Refused(reason), List.of(), WriteEvents.NONE);
    }
  }

  /**
   * The data of the listener events of the write, as the legacy processor gives it. Two kinds of listeners get it:
   * <ul>
   *   <li>a {@code RefactoringEventListener} of {@code refactoring.pull.up}: the source class and {@code membersToMove} before the write,
   *   and {@code targetClass} after it;</li>
   *   <li>a {@code MoveMemberListener}: {@code memberMoved} for each member of {@code movedMembers}, from {@code sourceClass}.</li>
   * </ul>
   *
   * @param targetClass   the class that the members go to. It is a {@link PsiElement}, as the target of a language may not be a
   *                      {@code PsiClass}. The engine keeps a smart pointer. Null in {@link #NONE}.
   * @param sourceClass   the source of the events. It is a {@link PsiClass}, as the listeners need one. The engine keeps a smart pointer.
   *                      Null if the provider has no such class: then the engine sends no {@code memberMoved}, and the before data holds
   *                      the subject.
   * @param membersToMove the members that move: for a super interface, the interface. The engine reads it at once, in the read action of
   *                      {@link #analyze}.
   * @param movedMembers  gives the moved members after the write, in the target class. It runs in the write command. It keeps no live PSI
   *                      before the write.
   */
  record WriteEvents(@Nullable PsiElement targetClass,
                     @Nullable PsiClass sourceClass,
                     @NotNull @Unmodifiable List<PsiMember> membersToMove,
                     @NotNull Supplier<@Unmodifiable List<PsiMember>> movedMembers) {
    /** No target class, no source class and no member, for a refusal. */
    public static final WriteEvents NONE = new WriteEvents(null, null, List.of(), List::of);
  }
}
