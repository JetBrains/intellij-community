// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.configsystem.completion;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import de.plushnikov.intellij.plugin.lombokconfig.ConfigKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class LombokConfigCompletionItemProviderTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture);

  @Test
  public void testKeyCompletion() {
    List<String> suggestions = complete("lombok.accessors.ch<caret>ain");

    assertTrue(suggestions.contains(ConfigKey.ACCESSORS_CHAIN.getConfigKey()));
  }

  @Test
  public void testBooleanValueCompletion() {
    List<String> suggestions = complete("config.stopBubbling = <caret>false");

    assertTrue(suggestions.containsAll(List.of("true", "false")));
  }

  @Test
  public void testFlagUsageValueCompletion() {
    List<String> suggestions = complete("lombok.builder.flagUsage = <caret>ALLOW");

    assertTrue(suggestions.containsAll(List.of("ALLOW", "WARNING", "ERROR")));
  }

  private List<String> complete(String text) {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("lombok.config", text);
    fixture.complete(CompletionType.BASIC, 1);
    List<String> suggestions = fixture.getLookupElementStrings();
    assertNotNull(suggestions);
    return suggestions;
  }
}