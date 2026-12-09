// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.compiler;

import com.intellij.testFramework.fixtures.CompilerReferencesFixtureTestCase;

/**
 * @deprecated Use the JUnit 6 fixture {@link com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixtureKt#compilerAwareCodeInsightFixture},
 * and call {@link com.intellij.compiler.CompilerReferenceService#getInstance} in a {@code @BeforeEach} method.
 */
@Deprecated
public abstract class CompilerReferencesTestBase extends CompilerReferencesFixtureTestCase {
}
