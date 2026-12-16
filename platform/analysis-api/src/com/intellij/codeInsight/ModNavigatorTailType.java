// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.codeInsight.completion.InsertionContext;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.ModNavigator;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;

/**
 * A base class for tail types that use {@link ModNavigator} instead of {@link Editor} to insert the tail.
 */
@ApiStatus.Experimental
public abstract class ModNavigatorTailType extends TailType {
  /**
   * @deprecated Override {@link #isApplicableForCompletionCharacter(char)} to disable tail type for a particular completion character. 
   * If you want to make this tail-type non-applicable in other cases, simply do nothing inside {@link #processTail(ModNavigator, int)}.
   */
  @Deprecated
  @Override
  public final boolean isApplicable(@NotNull InsertionContext context) {
    return !context.shouldAddCompletionChar() || isApplicableForCompletionCharacter(context.getCompletionChar());
  }

  /**
   * @param c completion character to test
   * @return true if this tail type should be applied for the given completion character 
   */
  public boolean isApplicableForCompletionCharacter(char c) {
    return true;
  }

  /**
   * @implSpec this implementation delegates to {@link #processTail(ModNavigator, int)} adapting the arguments.
   * Normally, it should not be overridden in clients.
   */
  @Override
  public int processTail(final @NotNull Editor editor, int tailOffset) {
    return processTail(editor.asModNavigator(), tailOffset);
  }

  /**
   * @param navigator  {@link ModNavigator} to use
   * @param tailOffset tail offset
   * @return new tail offset
   */
  public abstract int processTail(@NotNull ModNavigator navigator, int tailOffset);

  /**
   * @return tail type that does nothing
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType noneType() {
    return TailTypeFactory.getInstance().noneType();
  }

  /**
   * @return tail type that inserts a semicolon
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType semicolonType() {
    return TailTypeFactory.getInstance().semicolonType();
  }

  /**
   * @return tail type that always inserts a space
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType insertSpaceType() {
    return TailTypeFactory.getInstance().insertSpaceType();
  }

  /**
   * @return tail type that inserts a space, overtyping an existing one
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType spaceType() {
    return TailTypeFactory.getInstance().spaceType();
  }

  /**
   * @return tail type that inserts a dot
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType dotType() {
    return TailTypeFactory.getInstance().dotType();
  }
  

  /**
   * @return tail type that insert a space unless there's one at the caret position already, followed by a word or '@'
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType humbleSpaceBeforeWordType() {
    return TailTypeFactory.getInstance().humbleSpaceBeforeWordType();
  }

  /// {@return tail type that inserts a colon after a case label}
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType caseColonType() {
    return TailTypeFactory.getInstance().caseColonType();
  }

  /**
   * @return tail type that inserts a colon of a conditional expression
   */
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType conditionalExpressionColonType() {
    return TailTypeFactory.getInstance().conditionalExpressionColonType();
  }

  /// {@return tail type that inserts an equals sign}
  @Contract(pure = true)
  public static @NotNull ModNavigatorTailType equalsType() {
    return (ModNavigatorTailType)TailTypes.equalsType();
  }
}
