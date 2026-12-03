// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeStyle;

import com.intellij.application.options.codeStyle.excludedFiles.GlobPatternDescriptor;
import com.intellij.application.options.codeStyle.excludedFiles.NamedScopeDescriptor;
import com.intellij.application.options.codeStyle.excludedFiles.NamedScopeToGlobConverter;
import com.intellij.openapi.project.Project;
import com.intellij.psi.search.scope.packageSet.NamedScope;
import com.intellij.psi.search.scope.packageSet.NamedScopeManager;
import com.intellij.psi.search.scope.packageSet.NamedScopesHolder;
import com.intellij.psi.search.scope.packageSet.PackageSet;
import com.intellij.psi.search.scope.packageSet.PackageSetFactory;
import com.intellij.psi.search.scope.packageSet.ParsingException;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class ScopeToGlobConversionTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testConvertSinglePattern() throws ParsingException {
    NamedScopeDescriptor descriptor = new NamedScopeDescriptor(createScope("test", "file:*.min.js"));
    GlobPatternDescriptor globDescriptor = NamedScopeToGlobConverter.convert(descriptor);
    assertEquals("*.min.js", globDescriptor.getPattern());
  }

  @Test
  public void testConvertMultiplePatterns() throws ParsingException {
    NamedScopeDescriptor descriptor = new NamedScopeDescriptor(createScope("test", "file:*.js||file:*.java"));
    GlobPatternDescriptor globDescriptor = NamedScopeToGlobConverter.convert(descriptor);
    assertEquals("{*.js,*.java}", globDescriptor.getPattern());
  }

  @Test
  public void testNoConversion() throws ParsingException {
    NamedScopeDescriptor descriptor = new NamedScopeDescriptor(createScope("test", "file:*.js||file://*.java"));
    GlobPatternDescriptor globDescriptor = NamedScopeToGlobConverter.convert(descriptor);
    assertNull(globDescriptor);
  }

  private static NamedScope createScope(@NotNull String name, @NotNull String pattern) throws ParsingException {
    NamedScopesHolder holder = NamedScopeManager.getInstance(projectFixture.get());
    PackageSet fileSet = PackageSetFactory.getInstance().compile(pattern);
    NamedScope scope = holder.createScope(name, fileSet);
    holder.addScope(scope);
    return scope;
  }
}
