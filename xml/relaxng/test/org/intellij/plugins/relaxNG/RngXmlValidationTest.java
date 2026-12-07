/*
 * Copyright 2007 Sascha Weinreuter
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.intellij.plugins.relaxNG;

import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@TestApplication
public class RngXmlValidationTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "validation");

  @Test
  public void testValidDocument() {
    doTest("xslt.rng");
  }

  @CopyFile("broken.rng")
  @Test
  public void testPartiallyBrokenRng() {
    relaxNg.get().getFixture().testHighlighting("broken-rng.xml");
  }

  @CopyFile("broken.rnc")
  @Test
  public void testPartiallyBrokenRnc() {
    relaxNg.get().getFixture().testHighlighting("broken-rnc.xml");
  }

  @CopyFile("entity-included.xml")
  @Test
  public void testEntityRef1() {
    doTest("entity-test-1.xml");
  }

  @CopyFile("entity-included.xml")
  @Test
  public void testEntityRef2() {
    doTest("entity-test-2.xml");
  }

  @Test
  public void testEntityRef3() {
    doTest("entity-test-3.xml");
  }

  @Test
  public void testTextContent() {
    doTest("text-content.xml");
  }

  @Test
  public void testCDATA() {
    doTest("cdata-test.xml");
  }

  @Test
  public void testMissingElement() {
    doTest("missing-element.xml");
  }

  @Test
  public void testInvalidElement() {
    doTest("invalid-element.xml");
  }

  @Test
  public void testInvalidElementRnc() {
    doTest("invalid-element-rnc.xml");
  }

  @Test
  public void testMissingElementRnc() {
    doTest("missing-element-rnc.xml");
  }

  private void doTest(String name) {
    relaxNg.get().doExternalToolHighlighting(name);
  }

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    WriteAction.runAndWait(() -> {
      ExternalResourceManagerExBase.registerResourceTemporarily("urn:test:simple.rng", RelaxNgTestFixture.toAbsolutePath("validation/simple.rng"), disposable);
      ExternalResourceManagerExBase.registerResourceTemporarily("urn:test:simple.rnc", RelaxNgTestFixture.toAbsolutePath("validation/simple.rnc"), disposable);
    });
  }
}