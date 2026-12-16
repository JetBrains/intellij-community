// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.modcompletion;

import com.intellij.codeInsight.ModNavigatorTailType;
import com.intellij.codeInsight.TailTypeFactory;
import com.intellij.codeInsight.TailTypes;
import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ModNavigator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.codeStyle.CodeStyleManager;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A simple completion item to insert text with an optional tail.
 */
@NotNullByDefault
public final class CommonCompletionItem extends PsiUpdateCompletionItem<Object> {
  private final Set<String> myAdditionalStrings;
  private final ModCompletionItemPresentation myPresentation;
  private final ModNavigatorTailType myTail;
  private final @Nullable InsertionAwareUpdateHandler myAdditionalUpdater;
  private final AutoCompletionPolicy myPolicy;
  private final double myPriority;
  private final @Nullable Predicate<InsertionContext> mySuppressCharacterPredicate;

  public CommonCompletionItem(@NlsSafe String text) {
    super(text, text);
    myPresentation = new ModCompletionItemPresentation(MarkupText.plainText(text));
    myAdditionalStrings = Set.of();
    myTail = (ModNavigatorTailType)TailTypes.noneType();
    myPriority = 0;
    myAdditionalUpdater = null;
    myPolicy = AutoCompletionPolicy.SETTINGS_DEPENDENT;
    mySuppressCharacterPredicate = null;
  }
  
  private CommonCompletionItem(@NlsSafe String text, Set<String> additionalStrings, Object object, ModCompletionItemPresentation presentation,
                               ModNavigatorTailType tail, double priority, @Nullable InsertionAwareUpdateHandler additionalUpdater,
                               AutoCompletionPolicy policy, @Nullable Predicate<InsertionContext> suppressCharacterPredicate) {
    super(text, object);
    myAdditionalStrings = additionalStrings;
    myPresentation = presentation;
    myTail = tail;
    myPriority = priority;
    myAdditionalUpdater = additionalUpdater;
    myPolicy = policy;
    mySuppressCharacterPredicate = suppressCharacterPredicate;
  }

  @Override
  public boolean isValid() {
    if (contextObject() instanceof PsiElement element) {
      return element.isValid();
    }
    return true;
  }

  /**
   * @param tail tail type to use
   * @return new CommonCompletionItem with the given tail type
   */
  public CommonCompletionItem withTail(ModNavigatorTailType tail) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, tail, myPriority,
                                    myAdditionalUpdater, myPolicy, mySuppressCharacterPredicate);
  }

  /**
   * Sets a tail that the code around the completion place expects after the inserted text.
   * The tail does not belong to the item. It comes from the place, for example from the expected type in the smart completion.
   * Use {@link #withTail} for a tail that is a part of the item, such as a space after a keyword.
   * <p>
   * The completion character can change the expected tail:
   * <ul>
   *   <li>A character with a tail of its own, such as {@code ,}, {@code .} or {@code ;}, replaces the expected tail.
   *   When the two tails are the same, the item inserts the expected tail and not the character.</li>
   *   <li>The complete statement character removes the expected tail.</li>
   *   <li>A different character, such as Enter, keeps the expected tail.</li>
   * </ul>
   * For example, take {@code void accept(Class<String> first, int second)} and {@code accept(Str<caret>)}.
   * The expected tail is a comma before the second argument:
   * <pre>{@code
   * Enter -> accept(String.class, <caret>)
   * ,     -> accept(String.class, <caret>)
   * ;     -> accept(String.class;<caret>)
   * }</pre>
   *
   * @param tail the tail that the completion place expects
   * @return a new completion item with the given expected tail
   */
  public CommonCompletionItem withExpectedTail(ModNavigatorTailType tail) {
    return withTail(new ModNavigatorTailType() {
      @Override
      public boolean isApplicableForCompletionCharacter(char c) {
        ModNavigatorTailType charTail = TailTypeFactory.getInstance().completionCharType(c);
        if (charTail == null) {
          return c != Lookup.COMPLETE_STATEMENT_SELECT_CHAR;
        }
        return tail.equals(charTail);
      }

      @Override
      public int processTail(ModNavigator navigator, int tailOffset) {
        return tail.processTail(navigator, tailOffset);
      }
    }).withInsertCharacterSuppressed(
      context -> tail.equals(TailTypeFactory.getInstance().completionCharType(context.insertionCharacter())));
  }

  /**
   * @param presentation presentation to use for item rendering
   * @return new CommonCompletionItem with the given presentation
   */
  public CommonCompletionItem withPresentation(MarkupText presentation) {
    return withPresentation(new ModCompletionItemPresentation(presentation));
  }

  /**
   * @param presentation presentation to use for item rendering
   * @return new CommonCompletionItem with the given presentation
   */
  public CommonCompletionItem withPresentation(ModCompletionItemPresentation presentation) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), presentation, myTail, myPriority,
                                    myAdditionalUpdater, myPolicy, mySuppressCharacterPredicate);
  }

  /**
   * @param object context object to use
   * @return a new completion item with the given context object
   */
  public CommonCompletionItem withObject(Object object) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, object, myPresentation, myTail, myPriority,
                                    myAdditionalUpdater, myPolicy, mySuppressCharacterPredicate);
  }

  /**
   * @param priority priority of the item. Can be positive or negative. Default is 0.
   * @return a new completion item with the given priority
   */
  public CommonCompletionItem withPriority(double priority) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, myTail, priority,
                                    myAdditionalUpdater, myPolicy, mySuppressCharacterPredicate);
  }

  /**
   * @param updater updater to be executed after tail-type processing (previous updater will be replaced).
   *                The updater behavior depends on the completion character.
   * @return a new completion item with the given updater
   */
  public CommonCompletionItem withAdditionalUpdater(InsertionAwareUpdateHandler updater) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, myTail, myPriority, updater, myPolicy,
                                    mySuppressCharacterPredicate);
  }

  /**
   * @param updater updater to be executed after tail-type processing (previous updater will be replaced)
   * @return a new completion item with the given updater
   */
  public CommonCompletionItem withAdditionalUpdater(UpdateHandler updater) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, myTail, myPriority, updater, myPolicy,
                                    mySuppressCharacterPredicate);
  }

  /**
   * @return a CommonCompletionItem, with an additional handler, which will automatically adjust the indentation of current line
   */
  public CommonCompletionItem adjustIndent() {
    return withAdditionalUpdater((start, updater) -> {
      CodeStyleManager.getInstance(updater.getProject()).adjustLineIndent(updater.getPsiFile(), start);
    });
  }

  /**
   * @param string an additional lookup string to match
   * @return new CommonCompletionItem with the given additional lookup string (previously added strings are not removed)
   */
  public CommonCompletionItem addLookupString(String string) {
    Set<String> additionalStrings = Stream.concat(myAdditionalStrings.stream(), Stream.of(string)).collect(Collectors.toUnmodifiableSet());
    return new CommonCompletionItem(mainLookupString(), additionalStrings, contextObject(), myPresentation, myTail,
                                    myPriority, myAdditionalUpdater, myPolicy, mySuppressCharacterPredicate);
  }

  /**
   * @param policy desired completion policy when this element is the only available element
   * @return new CommonCompletionItem with the given completion policy
   */
  public CommonCompletionItem withAutoCompletionPolicy(AutoCompletionPolicy policy) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, myTail, myPriority,
                                    myAdditionalUpdater, policy, mySuppressCharacterPredicate);
  }

  /**
   * @param condition predicate to determine if character insertion should be suppressed.
   *                  If this method was called several times, the predicates are combined using logical OR.
   * @return new CommonCompletionItem with the given character suppression condition
   */
  public CommonCompletionItem withInsertCharacterSuppressed(Predicate<InsertionContext> condition) {
    return new CommonCompletionItem(mainLookupString(), myAdditionalStrings, contextObject(), myPresentation, myTail,
                                    myPriority, myAdditionalUpdater, myPolicy, 
                                    mySuppressCharacterPredicate == null ? condition : mySuppressCharacterPredicate.or(condition));
  }

  /**
   * @param charsToSuppress insertion characters that should not be inserted.
   * @return new CommonCompletionItem that suppresses the insertion of given characters
   */
  public CommonCompletionItem withInsertCharacterSuppressed(char... charsToSuppress) {
    return withInsertCharacterSuppressed(ic -> {
      char character = ic.insertionCharacter();
      for (char c : charsToSuppress) {
        if (c == character) return true;
      }
      return false;
    });
  }

  @Override
  public double priority() {
    return myPriority;
  }

  @Override
  public Set<@NlsSafe String> additionalLookupStrings() {
    return myAdditionalStrings;
  }

  @Override
  public ModCompletionItemPresentation presentation() {
    return myPresentation;
  }

  @Override
  public AutoCompletionPolicy autoCompletionPolicy() {
    return myPolicy;
  }

  @Override
  public void update(ActionContext actionContext, InsertionContext insertionContext, ModPsiUpdater updater) {
    Project project = actionContext.project();
    PsiDocumentManager manager = PsiDocumentManager.getInstance(project);
    Document document = updater.getDocument();
    manager.commitDocument(document);
    if (myAdditionalUpdater != null) {
      myAdditionalUpdater.update(actionContext.selection().getStartOffset(), updater, insertionContext);
      manager.commitDocument(document);
    }
    manager.doPostponedOperationsAndUnblockDocument(document);
    if (myTail.isApplicableForCompletionCharacter(insertionContext.insertionCharacter())) {
      myTail.processTail(updater, updater.getCaretOffset());
    }
  }

  @Override
  protected @Nullable String getTextToInsert(ActionContext actionContext, InsertionContext insertionContext) {
    if (myAdditionalUpdater != null ||
        myTail != ModNavigatorTailType.noneType() && myTail.isApplicableForCompletionCharacter(insertionContext.insertionCharacter())) {
      return null;
    }
    return getLookupStringWithCompletionChar(insertionContext);
  }

  @Override
  protected boolean shouldAddCompletionChar(InsertionContext context) {
    return super.shouldAddCompletionChar(context) && (mySuppressCharacterPredicate == null || !mySuppressCharacterPredicate.test(context));
  }

  /**
   * Update handler.
   */
  @FunctionalInterface
  public interface UpdateHandler extends InsertionAwareUpdateHandler {
    /**
     * Perform an update. Executed after lookup string insertion but before tail processing.
     *
     * @param completionStart offset of the completion start position
     * @param updater         updater; its caret position points to the end of the inserted lookup string
     */
    void update(int completionStart, ModPsiUpdater updater);
    
    @Override
    default void update(int completionStart, ModPsiUpdater updater, InsertionContext insertionContext) {
      update(completionStart, updater);
    }
  }

  /**
   * Update handler which can use insertion context. Use only if you actually need insertion context, as
   * this might disable some optimizations.
   */
  @FunctionalInterface
  public interface InsertionAwareUpdateHandler {
    /**
     * Perform an update. Executed after lookup string insertion but before tail processing.
     *
     * @param completionStart  offset of the completion start position
     * @param updater          updater; its caret position points to the end of the inserted lookup string
     * @param insertionContext insertion context
     */
    void update(int completionStart, ModPsiUpdater updater, InsertionContext insertionContext);
  }
}
