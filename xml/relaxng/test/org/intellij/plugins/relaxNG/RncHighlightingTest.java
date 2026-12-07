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

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@TestApplication
public class RncHighlightingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "highlighting/rnc");

  @Test
  public void testRef3() {
    relaxNg.get().doHighlightingTest("ref-3.rnc");
  }

  @Test
  public void testUndefinedRef() {
    relaxNg.get().doHighlightingTest("undefined-ref.rnc");
  }

  @Test
  public void testCreateDefintion1() {
    relaxNg.get().doTestQuickFix("create-definition-1", "rnc");
  }

  @Test
  public void testCreateDefintion2() {
    relaxNg.get().doTestQuickFix("create-definition-2", "rnc");
  }

  @Test
  public void testNsPrefix() {
    relaxNg.get().doHighlightingTest("ns-prefix.rnc");
  }

  @Test
  public void testNsPrefixKeyword() {
    relaxNg.get().doHighlightingTest("ns-prefix-keyword.rnc");
  }

  @Test
  public void testUnresolvedNsPrefix1() {
    relaxNg.get().doHighlightingTest("unresolved-ns-prefix-1.rnc");
  }

  @Test
  public void testUnresolvedNsPrefix2() {
    relaxNg.get().doHighlightingTest("unresolved-ns-prefix-2.rnc");
  }

  @Test
  public void testUnresolvedNsPrefix3() {
    relaxNg.get().doHighlightingTest("unresolved-ns-prefix-3.rnc");
  }

  @Test
  public void testCreateNsPrefix() {
    relaxNg.get().doTestQuickFix("create-ns-prefix-1", "rnc");
  }

  @Test
  public void testDatatypePrefix() {
    relaxNg.get().doHighlightingTest("datatype-prefix.rnc");
  }

  @Test
  public void testUnresolvedDatatypePrefix1() {
    relaxNg.get().doHighlightingTest("unresolved-datatype-prefix-1.rnc");
  }

  @Test
  public void testUnresolvedDatatypePrefix2() {
    relaxNg.get().doHighlightingTest("unresolved-datatype-prefix-2.rnc");
  }

  @Test
  public void testCreateDatatypesPrefix() {
    relaxNg.get().doTestQuickFix("create-datatypes-prefix-1", "rnc");
  }

  @Test
  public void testUnresolvedInclude() {
    relaxNg.get().doHighlightingTest("unresolved-include.rnc");
  }

  @Test
  public void testUnresolvedExternal() {
    relaxNg.get().doHighlightingTest("unresolved-external.rnc");
  }

  @Test
  public void testParentRef() {
    relaxNg.get().doHighlightingTest("parent-ref.rnc");
  }

  @Test
  public void testBadParentRef1() {
    relaxNg.get().doHighlightingTest("bad-parent-ref-1.rnc");
  }

  @Test
  public void testAnnotation() {
    relaxNg.get().doHighlightingTest("annotation.rnc");
  }

  @CopyFile("fo/*.rnc")
  @Test
  public void testFoMain() {
    relaxNg.get().doHighlightingTest("fo/main.rnc");
  }

  @CopyFile("fo/*.rnc")
  @Test
  public void testFoElements() {
    relaxNg.get().doHighlightingTest("fo/elements.rnc");
  }

  @Test
  public void testFoDatatype() {
    relaxNg.get().doHighlightingTest("fo/datatype.rnc");
  }

  @Test
  public void testRngSchema() {
    relaxNg.get().doHighlightingTest("rng-schema.rnc");
  }

  @Test
  public void testDocbook() {
    relaxNg.get().doHighlightingTest("docbook.rnc");
  }
}