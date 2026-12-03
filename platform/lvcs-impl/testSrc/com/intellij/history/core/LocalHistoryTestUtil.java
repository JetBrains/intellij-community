// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.core;

import com.intellij.history.core.changes.ChangeSet;
import com.intellij.history.core.storage.TestContent;
import com.intellij.history.core.tree.Entry;
import com.intellij.history.core.tree.RootEntry;
import com.intellij.history.integration.TestVirtualFile;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Clock;
import com.intellij.platform.lvcs.impl.RevisionId;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static com.intellij.platform.lvcs.impl.diff.DiffUtilsKt.findEntry;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The static helpers of the Local History tests. The tests that create entries need {@code @TestApplication}, because the entries use FSRecords.
 */
public final class LocalHistoryTestUtil {
  private LocalHistoryTestUtil() {
  }

  public static byte[] b(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  public static Content c(String data) {
    return data == null ? null : new TestContent(b(data));
  }

  public static LocalHistoryFacade createInMemoryFacade() {
    return new LocalHistoryFacade(new ChangeListImpl(new InMemoryChangeListStorage()));
  }

  public static @NotNull List<RevisionId> collectRevisionIds(@NotNull LocalHistoryFacade facade, @NotNull String path,
                                                             @Nullable String projectId) {
    List<RevisionId> revisionIds = ContainerUtil.map(collectChanges(facade, path, projectId, null),
                                                     set -> new RevisionId.ChangeSet(set.getId()));
    return ContainerUtil.concat(Arrays.asList(RevisionId.Current.INSTANCE), revisionIds);
  }

  public static @NotNull List<ChangeSet> collectChanges(@NotNull LocalHistoryFacade facade, @NotNull String path,
                                                        @Nullable String projectId, @Nullable HistoryPathFilter filter) {
    List<ChangeSet> result = new ArrayList<>();
    LocalHistoryFacadeKt.collectChanges(facade, projectId, path, filter, changeSet -> {
      result.add(changeSet);
      return Unit.INSTANCE;
    });
    return result;
  }

  public static @Nullable Entry getEntryFor(@NotNull LocalHistoryFacade facade, @NotNull RootEntry rootEntry,
                                            @NotNull RevisionId revisionId, @NotNull String path) {
    return ReadAction.compute(() -> {
      return findEntry(facade, rootEntry, revisionId, path, true);
    });
  }

  @SafeVarargs
  public static <T> T[] array(T @NotNull ... objects) {
    return objects;
  }

  @SafeVarargs
  public static <T> List<T> list(T @NotNull ... objects) {
    return Arrays.asList(objects);
  }

  public static void setCurrentTimestamp(long t) {
    Clock.setTime(t);
  }

  public static void assertContent(String expected, Entry e) {
    assertContent(expected, e.getContent());
  }

  public static void assertContent(String expected, Content c) {
    assertEquals(expected, new String(c.getBytes(), StandardCharsets.UTF_8));
  }

  public static void assertElementsEqual(Object[] expected, Collection<?> actual) {
    assertArrayEquals(expected, actual.toArray(), actual.toString());
  }

  public static TestVirtualFile testDir(String name) {
    return new TestVirtualFile(name);
  }

  public static TestVirtualFile testFile(String name) {
    return testFile(name, "");
  }

  public static TestVirtualFile testFile(String name, String content) {
    return testFile(name, content, -1);
  }

  public static TestVirtualFile testFile(String name, String content, long timestamp) {
    return testFile(name, content, timestamp, false);
  }

  public static TestVirtualFile testFile(String name, String content, long timestamp, boolean isReadOnly) {
    return new TestVirtualFile(name, content, timestamp, isReadOnly);
  }
}
