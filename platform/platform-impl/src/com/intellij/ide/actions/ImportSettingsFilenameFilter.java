// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.util.io.OSAgnosticPathUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.Serial;
import java.io.Serializable;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// This class is no longer serialized by [com.intellij.ide.startup.StartupActionScriptManager],
/// but still has to reside in the same module for backward compatibility.
@ApiStatus.Internal
public final class ImportSettingsFilenameFilter implements Predicate<String>, Serializable {
  public static final String SETTINGS_JAR_MARKER = "IntelliJ IDEA Global Settings";

  @Serial private static final long serialVersionUID = 201708031943L;

  private final String[] myRelativeNamesToExtract;

  public ImportSettingsFilenameFilter(@NotNull Set<String> relativeNamesToExtract) {
    //noinspection SSBasedInspection
    myRelativeNamesToExtract = relativeNamesToExtract.toArray(new String[0]);
  }

  @Override
  public boolean test(@NotNull String relativePath) {
    if (relativePath.equals(SETTINGS_JAR_MARKER)) {
      return false;
    }

    for (var prefix : myRelativeNamesToExtract) {
      if (OSAgnosticPathUtil.startsWith(relativePath, prefix)) {
        return true;
      }
    }
    return false;
  }

  @Override
  public String toString() {
    return Stream.of(myRelativeNamesToExtract).sorted().collect(Collectors.joining(",", "ImportSettingsFilenameFilter[", "]"));
  }
}
