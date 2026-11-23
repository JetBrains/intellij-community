// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.ref;

import com.intellij.ReviseWhenPortedToJDK;
import com.intellij.openapi.util.Predicates;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.PairProcessor;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.containers.CollectionFactory;
import com.intellij.util.containers.FList;
import com.intellij.util.containers.HashingStrategy;
import com.intellij.util.containers.RefValueHashMapUtil;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

public final class DebugReflectionUtil {
  private static final Map<Class<?>, Field[]> allFields =
    Collections.synchronizedMap(CollectionFactory.createCustomHashingStrategyMap(new HashingStrategy<Class<?>>() {
      // default strategy seems to be too slow
      @Override
      public int hashCode(@Nullable Class<?> aClass) {
        return aClass == null ? 0 : aClass.getName().hashCode();
      }

      @Override
      public boolean equals(@Nullable Class<?> o1, @Nullable Class<?> o2) {
        return o1 == o2;
      }
    }));

  private static final Field[] EMPTY_FIELD_ARRAY = new Field[0];
  private static final Method ClassLoader_findLoadedClass;

  static {
    Method findLoadedClass;
    try {
      findLoadedClass = ReflectionUtil.getDeclaredMethod(Class.forName("java.lang.ClassLoader"), "findLoadedClass", String.class);
    }
    catch (ClassNotFoundException ignored) {
      findLoadedClass = null;
    }
    ClassLoader_findLoadedClass = findLoadedClass;
  }

  private static Field @NotNull [] getAllFields(@NotNull Class<?> aClass) {
    Field[] cached = allFields.get(aClass);
    if (cached == null) {
      try {
        Field[] declaredFields = aClass.getDeclaredFields();
        List<Field> fields = new ArrayList<>(declaredFields.length + 5);
        for (Field declaredField : declaredFields) {
          declaredField.setAccessible(true);
          Class<?> type = declaredField.getType();
          if (isTrivial(type)) continue; // unable to hold references, skip
          fields.add(declaredField);
        }
        Class<?> superclass = aClass.getSuperclass();
        if (superclass != null) {
          for (Field sup : getAllFields(superclass)) {
            if (!fields.contains(sup)) {
              fields.add(sup);
            }
          }
        }
        cached = fields.isEmpty() ? EMPTY_FIELD_ARRAY : fields.toArray(new Field[0]);
      }
      catch (IncompatibleClassChangeError | NoClassDefFoundError | SecurityException e) {
        // this exception may be thrown because there are two different versions of org.objectweb.asm.tree.ClassNode from different plugins
        //I don't see any sane way to fix it until we load all the plugins by the same classloader in tests
        cached = EMPTY_FIELD_ARRAY;
      }
      catch (@ReviseWhenPortedToJDK("9") RuntimeException e) {
        // field.setAccessible() can now throw this exception when accessing unexported module
        if (e.getClass().getName().equals("java.lang.reflect.InaccessibleObjectException")) {
          cached = EMPTY_FIELD_ARRAY;
        }
        else {
          throw e;
        }
      }

      allFields.put(aClass, cached);
    }
    return cached;
  }

  private static boolean isTrivial(@NotNull Class<?> type) {
    return type.isPrimitive() || type == String.class || type.isArray() && isTrivial(type.getComponentType());
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public static boolean isLoaded(ClassLoader classLoader, @NotNull String rootName) {
    boolean isInitialized = false;
    if (classLoader == null) {
      return false;
    }
    try {
      isInitialized = ClassLoader_findLoadedClass.invoke(classLoader, rootName) != null;
    }
    catch (Exception e) {
      //noinspection CallToPrintStackTrace
      e.printStackTrace();
    }
    return isInitialized;
  }

  public static <V> boolean walkObjects(int maxDepth,
                                        @NotNull Map<Object, String> startRoots,
                                        @NotNull Class<V> lookFor,
                                        @NotNull Predicate<Object> shouldExamineValue,
                                        @NotNull PairProcessor<? super V, ? super BackLink<?>> leakProcessor) {
    return walkObjects(maxDepth, startRoots, lookFor, shouldExamineValue, Predicates.alwaysTrue(), leakProcessor);
  }

  public static <V> boolean walkObjects(int maxDepth,
                                        @NotNull Map<Object, String> startRoots,
                                        @NotNull Class<V> lookFor,
                                        @NotNull Predicate<Object> shouldExamineValue,
                                        @NotNull Predicate<Field> shouldExamineField,
                                        @NotNull PairProcessor<? super V, ? super BackLink<?>> leakProcessor) {
    return walkObjects(maxDepth, Integer.MAX_VALUE, startRoots, lookFor, shouldExamineValue, shouldExamineField, leakProcessor);
  }

  public static <V> boolean walkObjects(int maxDepth,
                                        int maxQueueSize,
                                        @NotNull Map<Object, String> startRoots,
                                        @NotNull Class<V> lookFor,
                                        @NotNull Predicate<Object> shouldExamineValue,
                                        @NotNull PairProcessor<? super V, ? super BackLink<?>> leakProcessor) {
    return walkObjects(maxDepth, maxQueueSize, startRoots, lookFor, shouldExamineValue, Predicates.alwaysTrue(), leakProcessor);
  }

  public static <V> boolean walkObjects(int maxDepth,
                                        int maxQueueSize,
                                        @NotNull Map<Object, String> startRoots,
                                        @NotNull Class<V> lookFor,
                                        @NotNull Predicate<Object> shouldExamineValue,
                                        @NotNull Predicate<Field> shouldExamineField,
                                        @NotNull PairProcessor<? super V, ? super BackLink<?>> leakProcessor) {
    IntSet visited = new IntOpenHashSet(1000);
    Deque<BackLink<?>> toVisit = new ArrayDeque<>(1000);
    Map<Object, String> alreadyReported = new IdentityHashMap<>();

    for (Map.Entry<Object, String> entry : startRoots.entrySet()) {
      Object startRoot = entry.getKey();
      String description = entry.getValue();
      toVisit.addLast(new BackLink<Object>(startRoot, null, -2, null) {
        @Override
        void print(@NotNull StringBuilder result) {
          super.print(result);
          result.append(" (from ").append(description).append(")");
        }
      });
    }

    while (true) {
      BackLink<?> backLink = toVisit.pollFirst();
      if (backLink == null) {
        return true;
      }

      if (backLink.depth > maxDepth) {
        continue;
      }
      Object value = backLink.value;
      //noinspection unchecked
      if (lookFor.isAssignableFrom(value.getClass()) && alreadyReported.put(value, "") == null && !leakProcessor.process((V)value, backLink)) {
        return false;
      }

      if (visited.add(System.identityHashCode(value))) {
        queueStronglyReferencedValues(toVisit, maxQueueSize, value, backLink, shouldExamineValue, shouldExamineField);
      }
    }
  }

  private static void queueStronglyReferencedValues(@NotNull Deque<? super BackLink<?>> queue,
                                                    int maxQueueSize,
                                                    @NotNull Object root,
                                                    @NotNull BackLink<?> backLink,
                                                    @NotNull Predicate<Object> shouldExamineValue,
                                                    @NotNull Predicate<Field> shouldExamineField) {
    Class<?> rootClass = root.getClass();
    if (root instanceof Map) {
      RefValueHashMapUtil.expungeStaleEntries((Map<?, ?>)root);
    }
    for (Field field : getAllFields(rootClass)) {
      String fieldName = field.getName();
      // do not follow weak/soft refs
      if (root instanceof Reference && ("referent".equals(fieldName) || "discovered".equals(fieldName))) {
        continue;
      }
      if (!shouldExamineField.test(field)) {
        continue;
      }

      Object value;
      try {
        value = field.get(root);
      }
      catch (IllegalArgumentException | IllegalAccessException e) {
        throw new RuntimeException(e);
      }

      queue(value, field, -1, backLink, queue, maxQueueSize, shouldExamineValue);
    }
    if (rootClass.isArray()) {
      try {
        //noinspection DataFlowIssue
        Object[] objects = (Object[])root;
        for (int i = 0; i < objects.length; i++) {
          Object value = objects[i];
          queue(value, null, i, backLink, queue, maxQueueSize, shouldExamineValue);
        }
      }
      catch (ClassCastException ignored) {
      }
    }
    // check for objects leaking via static fields. process loaded classes only
    if (root instanceof Class && isLoaded(((Class<?>)root).getClassLoader(), ((Class<?>)root).getName())) {
      for (Field field : getAllFields((Class<?>)root)) {
        if ((field.getModifiers() & Modifier.STATIC) == 0) continue;
        if (!shouldExamineField.test(field)) continue;
        try {
          Object value = field.get(null);
          queue(value, field, -1, backLink, queue, maxQueueSize, shouldExamineValue);
        }
        catch (IllegalAccessException ignored) {
        }
        catch (ExceptionInInitializerError | NoClassDefFoundError ignored) {
          // class initilisation (<clinit>) may still not be called, init can fail
        }
      }
    }
  }

  private static void queue(@Nullable Object value,
                            @Nullable Field field,
                            int arrayIndex, // -1 if the field is not an array
                            @NotNull BackLink<?> backLink,
                            @NotNull Deque<? super BackLink<?>> queue,
                            int maxQueueSize,
                            @NotNull Predicate<Object> shouldExamineValue) {
    if (value == null || isTrivial(value.getClass())) {
      return;
    }
    if (shouldExamineValue.test(value) && queue.size() < maxQueueSize) {
      queue.addLast(new BackLink<>(value, field, arrayIndex, backLink));
    }
  }

  public static class BackLink<V> {
    private final @NotNull V value;
    private final Field field;
    private final int arrayIndex; // -2 if the root, -1 if not an array, array index otherwise
    private final BackLink<?> backLink;
    private final int depth;

    BackLink(@NotNull V value, @Nullable Field field, int arrayIndex, @Nullable BackLink<?> backLink) {
      this.value = value;
      this.field = field;
      this.arrayIndex = arrayIndex;
      assert field != null ^ arrayIndex != -1 : "One of field/arrayIndex must be present and the other should not, but got: "+field+"/"+arrayIndex;
      this.backLink = backLink;
      depth = backLink == null ? 0 : backLink.depth + 1;
    }

    @Override
    public String toString() {
      StringBuilder result = new StringBuilder();
      BackLink<?> backLink = this;
      while (backLink != null) {
        backLink.print(result);
        backLink = backLink.prev();
      }
      return result.toString();
    }

    public BackLink<?> prev() {
      return backLink;
    }

    public @NotNull V getValue() {
      return value;
    }

    /** Returns the field as {@code Class.field}, the array index as {@code [i]}, or {@code " (root)"} for a root. */
    @ApiStatus.Internal
    public @NotNull String getFieldName() {
      return arrayIndex==-2 ?" (root)" : arrayIndex != -1 ? "["+arrayIndex+"]" : field.getDeclaringClass().getName() + "." + field.getName();
    }

    /** Returns the {@code toString()} of the value, at most 200 characters on one line. */
    @ApiStatus.Internal
    public @NotNull String getValueText() {
      String valueStr;
      Object value = this.value;
      try {
        if (value instanceof FList) {
          valueStr = "FList (size=" + ((FList<?>)value).size() + ")";
        }
        else {
          valueStr = value instanceof Collection ? "Collection (size=" + ((Collection<?>)value).size() + ")"
          : value instanceof Object[] ? Arrays.toString((Object[])value)
          : String.valueOf(value);
        }
        valueStr = StringUtil.first(StringUtil.convertLineSeparators(valueStr, "\\n"), 200, true);
      }
      catch (Throwable e) {
        valueStr = "(" + e.getMessage() + " while computing .toString())";
      }
      return valueStr;
    }

    void print(@NotNull StringBuilder result) {
      result.append("via '").append(getFieldName()).append("'; Value: '").append(getValueText()).append("' of ").append(value.getClass())
        .append("\n");
    }
  }
}
