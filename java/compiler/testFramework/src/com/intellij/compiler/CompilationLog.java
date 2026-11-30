// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler;

import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.util.containers.CollectionFactory;
import org.jetbrains.annotations.TestOnly;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The result of a build that {@link CompilerTestFixture} starts: the up-to-date state, the generated files, the errors and the warnings.
 */
@TestOnly
public class CompilationLog {
  private final Set<String> myGeneratedPaths;
  private final boolean myExternalBuildUpToDate;
  private final CompilerMessage[] myErrors;
  private final CompilerMessage[] myWarnings;

  public CompilationLog(boolean externalBuildUpToDate, List<String> generatedFilePaths, CompilerMessage[] errors,
                        CompilerMessage[] warnings) {
    myExternalBuildUpToDate = externalBuildUpToDate;
    myErrors = errors;
    myWarnings = warnings;
    myGeneratedPaths = CollectionFactory.createFilePathSet(generatedFilePaths);
  }

  public void assertUpToDate() {
    if (!myExternalBuildUpToDate) {
      throw new AssertionError("The build is not up to date");
    }
  }

  public void assertGenerated(String... expected) {
    assertSet("generated", myGeneratedPaths, expected);
  }

  public CompilerMessage[] getErrors() {
    return myErrors;
  }

  public CompilerMessage[] getWarnings() {
    return myWarnings;
  }

  private static void assertSet(String name, Set<String> actual, String[] expected) {
    for (String path : expected) {
      if (!actual.remove(path)) {
        throw new AssertionError("'" + path + "' is not " + name + ". " + name + ": " + new HashSet<>(actual));
      }
    }
    if (!actual.isEmpty()) {
      throw new AssertionError("'" + actual.iterator().next() + "' must not be " + name);
    }
  }
}
