// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.openapi.Disposable;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import org.junit.jupiter.api.BeforeEach;

/**
 * The tests of {@link InplaceIntroduceParameterTest} on the ModPlan engine: the legacy popup draws, and the engine writes the change; a
 * fall back to the legacy processor fails the test with an {@link AssertionError}.
 */
@TestApplication
@RegistryKey(key = "refactoring.introduceParameter.modPlan", value = "true")
public class InplaceIntroduceParameterOnModPlanTest extends InplaceIntroduceParameterTest {
  @BeforeEach
  void failOnLegacyFlow(@TestDisposable Disposable disposable) {
    ModPlanIntroduceParameterFlow.failOnLegacyInTests(disposable);
  }
}
