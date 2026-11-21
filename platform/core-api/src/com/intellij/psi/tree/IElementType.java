// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.tree;

import com.intellij.diagnostic.LoadingState;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.ExceptionWithAttachments;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.ArrayFactory;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Interface for token types returned from lexical analysis and for types
 * of nodes in the AST tree. All used element types are added to a registry which
 * can be enumerated or accessed by index.
 * The registry gives each type an {@code int} index, see {@link #getRegistryIndex()}.
 *
 * @see com.intellij.lexer.Lexer#getTokenType()
 * @see com.intellij.lang.ASTNode#getElementType()
 */
public class IElementType {
  public static final IElementType[] EMPTY_ARRAY = new IElementType[0];
  public static final ArrayFactory<IElementType> ARRAY_FACTORY = count -> count == 0 ? EMPTY_ARRAY : new IElementType[count];
  /**
   * Default enumeration predicate which matches all token types.
   *
   * @see #enumerate(Predicate)
   */
  public static final Predicate TRUE = type -> true;

  public static final int FIRST_TOKEN_INDEX = 1;
  /**
   * The count at which the registry logs one error with the counts by language.
   * No plugin set reaches it.
   * It catches a registration leak, such as a plugin that creates element types in a loop.
   */
  private static final int MAX_INDEXED_TYPES = 200_000;

  private static int size; // guarded by lock
  private static volatile IElementType @NotNull [] ourRegistry = EMPTY_ARRAY; // writes are guarded by lock
  private static final @NonNls Object lock = ObjectUtils.sentinel("registry lock");
  public static final IElementType NULL_ELEMENT_TYPE = new IElementType("NULL_ELEMENT_TYPE", Language.ANY, false);

  static {
    IElementType[] init = new IElementType[137];
    // have to start from one for some obscure compatibility reasons
    init[0] = new IElementType("NULL", Language.ANY, false);
    push(init);
  }

  @ApiStatus.Internal
  @VisibleForTesting
  public static IElementType @NotNull [] push(IElementType @NotNull [] types) {
    synchronized (lock) {
      IElementType[] oldRegistry = ourRegistry;
      ourRegistry = types;
      size = ContainerUtil.skipNulls(Arrays.asList(ourRegistry)).size();
      return oldRegistry;
    }
  }

  /**
   * Runs {@code action} under the lock of the registry.
   * The calling thread can register types in {@code action}.
   * Another thread that registers a type waits until {@code action} ends.
   */
  @ApiStatus.Internal
  @VisibleForTesting
  public static void withRegistryLock(@NotNull Runnable action) {
    synchronized (lock) {
      action.run();
    }
  }

  @ApiStatus.Internal
  public static void unregisterElementTypes(@NotNull ClassLoader loader, @NotNull PluginDescriptor pluginDescriptor) {
    for (int i = 0; i < ourRegistry.length; i++) {
      IElementType type = ourRegistry[i];
      if (type != null && type.getClass().getClassLoader() == loader) {
        ourRegistry[i] = TombstoneElementType.create(type, pluginDescriptor);
      }
    }
  }

  @ApiStatus.Internal
  public static void unregisterElementTypes(@NotNull Language language, @NotNull PluginDescriptor pluginDescriptor) {
    if (language == Language.ANY) {
      throw new IllegalArgumentException("Trying to unregister Language.ANY");
    }
    for (int i = 0; i < ourRegistry.length; i++) {
      IElementType type = ourRegistry[i];
      if (type != null && type.getLanguage().equals(language)) {
        ourRegistry[i] = TombstoneElementType.create(type, pluginDescriptor);
      }
    }
  }

  private final int myIndex;
  private final @NonNls @NotNull String myDebugName;
  private final @NotNull Language myLanguage;

  /**
   * Creates and registers a new element type for the specified language.
   *
   * @param debugName the name of the element type, used for debugging purposes.
   * @param language  the language with which the element type is associated.
   */
  public IElementType(@NonNls @NotNull String debugName, @Nullable Language language) {
    this(debugName, language, true);

    if (!(this instanceof IFileElementType)) {
      LoadingState.COMPONENTS_REGISTERED.checkOccurred();
    }
  }

  /**
   * Allows constructing element types for some temporary purposes without registering them.
   * This is not default behavior and not recommended. A lot of other functionality (e.g. {@link TokenSet}) won't work with such element types.
   * Please use {@link #IElementType(String, Language)} unless you know what you're doing.
   */
  protected IElementType(@NonNls @NotNull String debugName, @Nullable Language language, boolean register) {
    myDebugName = debugName;
    myLanguage = language == null ? Language.ANY : language;
    if (register) {
      synchronized (lock) {
        //noinspection AssignmentToStaticFieldFromInstanceMethod
        myIndex = size++;

        IElementType[] newRegistry = myIndex >= ourRegistry.length
                                     ? ArrayUtil.realloc(ourRegistry, ourRegistry.length * 3 / 2 + 1, ARRAY_FACTORY)
                                     : ourRegistry;
        newRegistry[myIndex] = this;
        //noinspection AssignmentToStaticFieldFromInstanceMethod
        ourRegistry = newRegistry;
      }

      checkSizeDoesNotExceedLimit();
    }
    else {
      myIndex = -1;
    }
  }

  /**
   * Returns the language associated with the element type.
   *
   * @return the associated language.
   */
  public @NotNull Language getLanguage() {
    return myLanguage;
  }

  /**
   * Returns the index of the element type in the table of all registered element
   * types.
   *
   * @return the element type index.
   * @deprecated Use {@link #getRegistryIndex()}.
   * This method returns the low 16 bits of the index, so a type at index 32 768 or above gives a negative value.
   * {@link #find(short)} reads such a value as unsigned, so the pair round-trips up to index 65 535.
   */
  @Deprecated
  public final short getIndex() {
    return (short)myIndex;
  }

  /**
   * Returns the index of this type in the registry of all registered element types.
   * The index is an {@code int}.
   * It is {@code -1} for a type that was created without registration,
   * see {@link #IElementType(String, Language, boolean)}.
   * The index is stable for the life of the JVM and differs between two JVMs, so do not persist it.
   */
  public final int getRegistryIndex() {
    return myIndex;
  }

  @Override
  public int hashCode() {
    return myIndex >= 0 ? myIndex : super.hashCode();
  }

  @Override
  public String toString() {
    return getDebugName();
  }

  /**
   * Don't use it directly. Override or call {@link IElementType#toString()}.
   * Note, it should be used only for testing and logging purposes.
   */
  @ApiStatus.Internal
  public @NonNls @NotNull String getDebugName() {
    return myDebugName;
  }

  /**
   * Controls whitespace balancing behavior of PsiBuilder.
   * <p>By default, empty composite elements (containing no children) are bounded to the right (previous) neighbor, forming the following tree:
   * <pre>
   *  [previous_element]
   *  [whitespace]
   *  [empty_element]
   *    &lt;empty&gt;
   *  [next_element]
   * </pre>
   * <p>Left-bound elements are bounded to the left (next) neighbor instead:
   * <pre>
   *  [previous_element]
   *  [empty_element]
   *    &lt;empty&gt;
   *  [whitespace]
   *  [next_element]
   * </pre>
   * <p>See com.intellij.lang.impl.PsiBuilderImpl.prepareLightTree() for details.
   *
   * @return true if empty elements of this type should be bound to the left.
   */
  public boolean isLeftBound() {
    return false;
  }

  /**
   * Returns the element type registered at the specified index.
   *
   * @param idx the index for which the element type should be returned.
   * @return the element type at the specified index.
   * @throws IndexOutOfBoundsException if the index is out of registered elements' range.
   * @deprecated Use {@link #find(int)}.
   * This method reads {@code idx} as an unsigned 16-bit value,
   * so the value that {@link #getIndex()} gives for a type up to index 65 535 finds that type.
   * For a higher index use {@link #find(int)}.
   * With more than 65 535 types, {@code (short)-1} finds the type at 65 535, so {@code -1} does not mean "no type" here.
   */
  @Deprecated
  public static @NotNull IElementType find(short idx) {
    return find(idx & 0xFFFF);
  }

  /**
   * Returns the element type registered at the specified index.
   * Use {@link #getRegistryIndex()} to get the index of a type.
   *
   * @param idx the index for which the element type should be returned.
   * @return the element type at the specified index.
   * @throws IndexOutOfBoundsException if the index is out of registered elements' range.
   */
  public static @NotNull IElementType find(int idx) {
    // volatile read; array always grows, never shrinks, never overwritten
    IElementType type = ourRegistry[idx];
    if (type instanceof TombstoneElementType) {
      throw new IllegalArgumentException("Trying to access element type from unloaded plugin: " + type);
    }
    if (type == null) {
      throw new IndexOutOfBoundsException("Element type index " + idx + " is out of range (0.." + (getAllocatedTypesCount() - 1) + ")");
    }
    return type;
  }

  /**
   * Predicate for matching element types.
   *
   * @see IElementType#enumerate(Predicate)
   */
  @FunctionalInterface
  public interface Predicate {
    boolean matches(@NotNull IElementType type);
  }

  @ApiStatus.Internal
  public static int getAllocatedTypesCount() {
    synchronized (lock) {
      return size;
    }
  }

  /**
   * Enumerates all registered token types which match the specified predicate.
   *
   * @param p the predicate which should be matched by the element types.
   * @return the array of matching element types.
   */
  public static @NotNull IElementType @NotNull [] enumerate(@NotNull Predicate p) {
    List<IElementType> matches = new ArrayList<>();
    for (IElementType value : ourRegistry) {
      if (value != null && p.matches(value)) {
        matches.add(value);
      }
    }
    return matches.toArray(new IElementType[0]);
  }

  /**
   * <p>
   * Map all registered token types that match the specified predicate.
   *
   * @param p the predicate which should be matched by the element types.
   * @return the list of matching element types.
   */
  @ApiStatus.Internal
  public static <R> @NotNull @Unmodifiable List<@NotNull R> mapNotNull(@NotNull Function<? super IElementType, ? extends R> p) {
    List<R> matches = new ArrayList<>();
    for (IElementType value : ourRegistry) {
      if (value != null) {
        R result = p.apply(value);
        if (result != null) {
          matches.add(result);
        }
      }
    }
    return matches;
  }

  private void checkSizeDoesNotExceedLimit() {
    if (myIndex != MAX_INDEXED_TYPES) {
      return;
    }

    Throwable originalTrace = new Throwable();
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      int length = MAX_INDEXED_TYPES;
      IElementType[] registrySnapshot = new IElementType[length];
      synchronized (lock) {
        System.arraycopy(ourRegistry, 0, registrySnapshot, 0, length);
      }

      Throwable error = TooManyElementTypesException.create(registrySnapshot, originalTrace);
      Logger.getInstance(IElementType.class).error(error);
    });
  }

  private static final class TombstoneElementType extends IElementType {
    private TombstoneElementType(@NotNull @NonNls String debugName) {
      super(debugName, Language.ANY);
    }
    private static TombstoneElementType create(@NotNull IElementType type, @NotNull PluginDescriptor pluginDescriptor) {
      return new TombstoneElementType("tombstone of " + type +" ("+type.getClass()+") belonged to unloaded "+pluginDescriptor);
    }
  }

  @ApiStatus.Internal
  public static boolean isTombstone(@NotNull IElementType type) {
    return type instanceof TombstoneElementType;
  }

  private static class TooManyElementTypesException extends RuntimeException implements ExceptionWithAttachments {
    private final Attachment[] myAttachments;

    private TooManyElementTypesException(@NotNull String message, @Nullable Throwable cause, @NotNull Attachment @NotNull [] attachments) {
      super(message, cause);
      myAttachments = attachments;
    }

    @Override
    public @NotNull Attachment @NotNull [] getAttachments() {
      return myAttachments;
    }

    static @NotNull Throwable create(IElementType @NotNull [] snapshot, @NotNull Throwable cause) {
      Map<Language, List<IElementType>> byLang = Stream.of(snapshot)
        .filter(Objects::nonNull)
        .collect(Collectors.groupingBy(ie -> ie.getLanguage()));

      Map.Entry<Language, List<IElementType>> max = Collections.max(byLang.entrySet(), Comparator.comparingInt(e -> e.getValue().size()));

      List<IElementType> maxTypes = max.getValue();
      Language maxLanguage = max.getKey();
      String first300ElementTypes = StringUtil.first(StringUtil.join(maxTypes, ", "), 300, true);
      String allElementTypes = StringUtil.join(maxTypes, ", ");

      String errorMessage = "The registry holds " + MAX_INDEXED_TYPES + " element types. " +
                            "This is a registration leak: a plugin creates element types in a loop, " +
                            "or a language registers its types more than once. " +
                            "Most of them (" + maxTypes.size() + ") belong to '" + maxLanguage + "': " + first300ElementTypes;

      String langDistributionText = byLang.entrySet().stream()
        .map(e -> e.getKey() + ": " + e.getValue().size())
        .collect(Collectors.joining("\n"));

      Attachment langDistributionAttachment = new Attachment("languageDistribution.txt", langDistributionText);
      Attachment allElementTypesAttachment = new Attachment("allElementTypesOfMaxLanguage.txt", allElementTypes);
      Attachment[] attachments = {langDistributionAttachment, allElementTypesAttachment};

      return new TooManyElementTypesException(errorMessage, cause, attachments);
    }
  }
}