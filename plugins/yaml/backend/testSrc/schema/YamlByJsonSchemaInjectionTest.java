// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.schema;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.json.psi.JsonElementGenerator;
import com.intellij.json.psi.JsonFile;
import com.intellij.json.psi.JsonNumberLiteral;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture;
import com.jetbrains.jsonSchema.JsonSchemaInjectionTest;
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection;
import org.intellij.lang.annotations.Language;
import org.jetbrains.yaml.YAMLLanguage;
import org.jetbrains.yaml.psi.YAMLFile;
import org.jetbrains.yaml.psi.impl.YAMLPlainTextImpl;
import org.jetbrains.yaml.psi.impl.YAMLQuotedTextImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixtureKt.jsonSchemaHighlightingFixture;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class YamlByJsonSchemaInjectionTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);
  private final TestFixture<JsonSchemaHighlightingTestFixture> schemaFixture =
    jsonSchemaHighlightingFixture(codeInsightFixture, "config.yml", () -> new JsonSchemaComplianceInspection(), YAMLLanguage.INSTANCE);

  private JsonSchemaHighlightingTestFixture mySchemaFixture;

  @BeforeEach
  void setUp() {
    mySchemaFixture = schemaFixture.get();
  }

  @SuppressWarnings("SameParameterValue")
  private void doTest(@Language("JSON") String schema, @Language("YAML") String text, boolean shouldHaveInjection) {
    final PsiFile file = mySchemaFixture.configureInitially(schema, text, "json");
    JsonSchemaInjectionTest.checkInjection(shouldHaveInjection, file, YAMLFile.class);
  }

  @Test
  public void testXml() {
    doTest("""
             {
               "properties": {
                 "X": {
                   "x-intellij-language-injection": "XML"
                 }
               }
             }""", "X: <a<caret>></a>", true);
  }

  @Test
  public void testInjectedPsiEditReplacesPlainScalarWithQuotedScalar() {
    var yaml = "X: 123";
    var hostFile = mySchemaFixture.configureInitially("""
      {
        "properties": {
          "X": {
            "x-intellij-language-injection": "JSON"
          }
        }
      }""", yaml, "json");
    var project = hostFile.getProject();

    WriteCommandAction.runWriteCommandAction(project, () -> {
      var manager = InjectedLanguageManager.getInstance(project);
      var injectedElement = manager.findInjectedElementAt(hostFile, yaml.indexOf('2'));
      assertNotNull(injectedElement);
      var injectedFile = assertInstanceOf(JsonFile.class, injectedElement.getContainingFile());
      assertInstanceOf(YAMLPlainTextImpl.class, manager.getInjectionHost(injectedFile));
      var number = assertInstanceOf(JsonNumberLiteral.class, injectedFile.getTopLevelValue());
      number.replace(new JsonElementGenerator(project).createStringLiteral("replacement"));
    });

    ReadAction.run(() -> {
      var scalar = PsiTreeUtil.findChildOfType(hostFile, YAMLQuotedTextImpl.class);
      assertNotNull(scalar);
      assertTrue(scalar.isValid());
    });
  }

  @Test
  public void testNoInjection() {
    doTest("""
             {
               "properties": {
                 "X": {
                 }
               }
             }""", "X: <a<caret>></a>", false);
  }

  @Test
  public void testInArray() {
    doTest("""
             {
               "type": "object",
               "additionalProperties": {
                 "type": ["array"],
                 "items": {
                   "type": "string",
                   "x-intellij-language-injection": "XML"
                 }
               }
             }""", "x:\n" +
                   "  - <a><caret></a>;", true);
  }

  @Test
  public void testRegex() {
    doTest("""
             {
               "additionalProperties": {
                 "type": "string",
                 "x-intellij-language-injection": "XML"
               }
             }""", "abc: \"d<caret>ef\"", true);
  }
}
