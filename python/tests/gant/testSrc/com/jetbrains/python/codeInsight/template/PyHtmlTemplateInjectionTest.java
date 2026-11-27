// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.template;

import com.intellij.lang.Language;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Tests for HTML language injection in Python template strings (t-strings) and f-strings.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyHtmlTemplateInjectionTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testSimpleHtmlInjection() {
    doTestHtmlInjected("x = t'<caret><html><body><h1>Hello, World!</h1></body></html>'");
  }

  @Test
  public void testSimpleMultiLineHtmlInjection() {
    doTestHtmlInjected("""
                      html_content = t'''
                      <caret><html>
                      <head>
                          <title>Test HTML Injection</title>
                      </head>
                      <body>
                          <h1>Hello, World!</h1>
                      </body>
                      </html>
                      '''
                      """);
  }

  @Test
  public void testHtmlWithInterpolation() {
    doTestHtmlInjected("""
                         name = "John"
                         x = t'<div><h2>Welcome,<caret> {name}!</h2></div>'
                         """);
  }

  @Test
  public void testSingleQuotedTString() {
    doTestHtmlInjected("x = t'<caret><span>This is a single-quoted t-string</span>'");
  }

  @Test
  public void testRawTString() {
    doTestHtmlInjected("x = tr'<caret><div class=\"raw\">Raw t-string with HTML</div>'");
  }

  @Test
  public void testNoInjectionInRegularString() {
    doTestNoInjection("x = \"<html><body><h1>Hello, World!</h1></body></html>\"");
  }

  @Test
  public void testNoInjectionInFString() {
    doTestNoInjection("x = f'<caret><span>This is an f-string</span>'");
  }

  @Test
  public void testNoInjectionInNonHtmlTString() {
    doTestNoInjection("x = t'<caret>plain string, nothing to see here'");
  }

  @Test
  public void testNoInjectionInNonHtmlTStringWithInterpolation() {
    doTestNoInjection("""
                            name = "John"
                            x = t'<caret>Hi, {name}!'
                            """);
  }

  @Test
  public void testNoInjectionInEmptyTString() {
    doTestNoInjection("x = t'<caret>'");
  }

  @Test
  public void testNoInjectionInJsonTString() {
    doTestNoInjection("x = t'<caret>{\"name\": \"John\", \"age\": 30}'");
  }

  @Test
  public void testHtmlInjectedByScriptTag() {
    doTestHtmlInjected("""
                         evil = t"<caret><script>alert('evil')</script>"
                         """);
  }

  @Test
  public void testHtmlInjectedByImgTagWithAttributes() {
    doTestHtmlInjected("x = t'<caret><img src=\"shrubbery.jpg\" alt=\"looks nice\" />'");
  }

  @Test
  public void testHtmlInjectedByImgTagWithInterpolation() {
    doTestHtmlInjected("""
                         attributes = {"src": "shrubbery.jpg", "alt": "looks nice"}
                         template = t"<caret><img {attributes} />"
                         """);
  }

  // PY-80860
  @Test
  public void testPythonInsideTemplatePartInHtml() {
    doTestNoInjection("""
                         value = "Hello, World!"
                         template = t"<div><h1>{<caret>value}</h1></div>"
                         """);
    doTestHtmlInjected("""
                         value = "Hello, World!"
                         template = t"<caret><div><h1>{value}</h1></div>"
                         """);
  }

  // PY-80860
  @Test
  public void testPythonInsideNestedInjections() {
    doTestNoInjection("""
                        value = "Hello, World!"
                        template = t"<div><h1>{t'<div><h2>{t'<div><h3>{<caret>value}</h3></div>'}</h2></div>'}</h1></div>"
                        """);
    doTestHtmlInjected("""
                         value = "Hello, World!"
                        template = t"<div><h1>{t'<div><h2>{t'<div><caret><h3>{value}</h3></div>'}</h2></div>'}</h1></div>"
                         """);
  }

  private void doTestNoInjection(@NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(myFixture.getProject());
    PsiLanguageInjectionHost host = ReadAction.computeBlocking(() -> languageManager.getInjectionHost(py.get().getElementAtCaret()));
    assertNull(host);
  }

  private void doTestHtmlInjected(@NotNull String text) {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, text);
    InjectedLanguageManager languageManager = InjectedLanguageManager.getInstance(myFixture.getProject());
    PsiElement elementAtCaret = py.get().getElementAtCaret();
    assertNotNull(elementAtCaret, "Element under caret not found");

    PsiLanguageInjectionHost host = ReadAction.computeBlocking(() -> languageManager.getInjectionHost(elementAtCaret));
    assertNotNull(host, "Injection host is null");

    List<Pair<PsiElement, TextRange>> injectedPsiFiles = ReadAction.computeBlocking(() -> languageManager.getInjectedPsiFiles(host));
    assertNotNull(injectedPsiFiles, "No injected PSI files found");

    assertFalse(injectedPsiFiles.isEmpty(), "No injected elements found");
    for (Pair<PsiElement, TextRange> pair : injectedPsiFiles) {
      assertEquals(pair.first.getLanguage(), Language.findLanguageByID("HTML"));
    }
  }
}
