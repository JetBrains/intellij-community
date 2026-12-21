// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.tree;

import com.intellij.lang.ASTNode;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * An interface for the {@link IElementType} of a composite node whose children the IDE reparses between two safe points.
 * Use it for a container with many items, such as a JSON object, a Java class body or a block of statements.
 * Then an edit of one item reparses only the items around the edit, not the whole container.
 * <p>
 * A safe point is a position in the container where the item rule can start, with no state from the tokens before it.
 * Every item of the container starts at one, and the closing token is the last one.
 * The tree does not keep a safe point. Two sides tell where they are:
 * <ul>
 *   <li>The old tree: {@link #isSafePoint} tells it for an old child, from the grammar of the type.</li>
 *   <li>The new text: the parser declares each safe point with {@code SyntaxTreeBuilder.markSafePoint()} at the top of its item loop.</li>
 * </ul>
 * <p>
 * The IDE owns the range. It starts at the old safe point at or before the changed child.
 * When an empty child is before that safe point, with only whitespace and comments between them, the range starts one safe point back.
 * When no safe point is before the change, the range starts at the first child.
 * The range ends at the first old safe point after the change.
 * The IDE gives the type the new text from the start of the range up to the end of that old safe point.
 * The parse must stop where the parser declares a safe point at the offset of that old safe point. Otherwise, the IDE refuses.
 * The children of the parse replace the old children up to that old safe point. The old children after it stay.
 * The merge compares the old children and the new children of the range, so the unchanged items keep their PSI.
 * <p>
 * The children must be equal to the children that a full parse of the file gives, in a broken state too.
 * This holds when three conditions are true. First, the type parses the text with the same rule as the full parse.
 * Second, {@link #isSafePoint} never says yes for a child where the full parse was not at the top of its item loop.
 * Examples are a leftover value, an enum constant before the members, and an item after a junk token that ended the loop.
 * Third, the item before a safe point ends before it, whatever text comes after the safe point.
 * No look-ahead and no recovery of that item can take a token after the safe point.
 * Otherwise, a change after the safe point can change that item, and the range reparse keeps the old item.
 * A wrong yes gives a wrong tree. A wrong no only makes the parse run further.
 * The lexer must give the same tokens from a safe point in its initial state as the full lexer gives there.
 * <p>
 * The IDE guards the tree against a wrong implementation.
 * An exception from {@link #isSafePoint} or {@link #reparseChildren} is logged as an error of the plugin, and the node reparse runs instead.
 * In unit tests, the IDE compares each accepted range reparse with a full parse and logs an error on a difference.
 * It also checks that the parser declares a safe point at each child where {@link #isSafePoint} says yes.
 * In an EAP or an internal build, the IDE replays one range reparse of a thousand on a background thread.
 * The replay uses only the texts of the file.
 * On a difference, it logs an error of the plugin. The registry key {@code psi.reparse.children.verify.every} sets the rate.
 * The test framework class {@code ChildrenReparseTestSupport} gives a language the typing checks and the brute force of these guards.
 * <p>
 * The incremental reparse has three layers.
 * {@link IReparseableLeafElementType} replaces one leaf.
 * This interface replaces the children between two safe points.
 * {@link IReparseableElementTypeBase} replaces the whole node.
 * The IDE walks from the changed leaves to their parents.
 * At a node of this type, it first tries the range reparse, and then the node reparse of the same node.
 * <p>
 * The IDE calls the methods only on a composite node, when both changed leaves exist and the file is not a template data file.
 */
@ApiStatus.Experimental
public interface IReparseableChildrenElementType {
  /**
   * Returns true if an item of {@code container} starts at {@code child}, by the grammar of the type.
   * Return false when you are not sure: a false answer only makes the parse longer, and a false true answer gives a wrong tree.
   * The IDE asks for the old children after a change, one by one, so the answer must be fast.
   *
   * @param container the container node of this type
   * @param child     a direct child of {@code container} with a text
   */
  boolean isSafePoint(@NotNull ASTNode container, @NotNull ASTNode child);

  /**
   * Parses {@code newText} with the content rule of {@code container} on a builder that stops where {@code reparse} says.
   * Create the builder with {@code reparse}: with {@link com.intellij.lang.PsiBuilderFactory#createChildrenReparseBuilder},
   * or with {@code PsiSyntaxBuilderFactory.createChildrenReparseBuilder}.
   * {@code first} is the first old child of the range: an old safe point, or the first child of {@code container}.
   * At the first child, the text starts with the opening token of the container, if it has one.
   * <p>
   * The text of the returned node must be equal to {@code newText} up to the stop.
   * If the returned node has no parent, the IDE puts it into a dummy holder with the char table of the file.
   *
   * @param container the container node of this type
   * @param first     the first old child of the range
   * @param newText   the new text from the start of {@code first}
   * @param reparse   the stop of the parse, and the old child at the stop after the parse
   * @return the node whose children are the new children of the range, or null if the type cannot parse the text alone
   */
  @Nullable
  ASTNode reparseChildren(@NotNull ASTNode container, @NotNull ASTNode first, @NotNull CharSequence newText, @NotNull ChildrenReparse reparse);

  /**
   * The link of a range reparse between the IDE and {@link #reparseChildren}.
   * The IDE creates it. Give it to the factory of the builder, which asks it at each safe point.
   */
  @ApiStatus.NonExtendable
  interface ChildrenReparse {
    /** Returns the old child where the parse stopped, or null if it did not stop. */
    @Nullable
    ASTNode getCutChild();
  }
}
