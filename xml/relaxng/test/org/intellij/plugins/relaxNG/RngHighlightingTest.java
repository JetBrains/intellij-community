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

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveResult;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class RngHighlightingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "highlighting/rng");

  @Test
  public void testSimpleSchema() {
    relaxNg.get().doHighlightingTest("simple.rng");
  }

  @Test
  public void testRef1() {
    relaxNg.get().doHighlightingTest("ref-1.rng");
  }

  @Test
  public void testRef2() {
    relaxNg.get().doHighlightingTest("ref-2.rng");
  }

  @Test
  public void testRef3() {
    relaxNg.get().doHighlightingTest("ref-3.rng");
  }

  @Test
  public void testBadRef() {
    relaxNg.get().doHighlightingTest("bad-ref.rng");
  }

  @Test
  public void testBadRef2() {
    relaxNg.get().doHighlightingTest("bad-ref-2.rng");
  }

  @Test
  public void testBadRef3() {
    relaxNg.get().doHighlightingTest("bad-ref-3.rng");
  }

  @Test
  public void testBadRef4() {
    relaxNg.get().doHighlightingTest("bad-ref-4.rng");
  }

  @Test
  public void testCreateDefinition1() {
    relaxNg.get().doTestQuickFix("create-definition-1", "rng");
  }

  @Test
  public void testParentRef1() {
    relaxNg.get().doHighlightingTest("parent-ref-1.rng");
  }

  @Test
  public void testParentRef2() {
    relaxNg.get().getFixture().copyFileToProject("include.rng");
    relaxNg.get().doHighlightingTest("parent-ref-2.rng");
  }

  @Test
  public void testBadParentRef1() {
    relaxNg.get().doHighlightingTest("bad-parent-ref-1.rng");
  }

  @Test
  public void testBadParentRef2() {
    relaxNg.get().getFixture().copyFileToProject("bad-parent-ref-1.rng");
    relaxNg.get().doHighlightingTest("bad-parent-ref-2.rng");
  }

  @Test
  public void testCreateDefinition2() {
    relaxNg.get().doTestQuickFix("create-definition-2", "rng");
  }

  @Test
  public void testMissingStartElement() {
    relaxNg.get().doCustomHighlighting("missing-start-element.rng", false, true);
  }

  @Test
  public void testMissingStartElementAndInclude() {
    relaxNg.get().getFixture().copyFileToProject("included-grammar.rng");
    relaxNg.get().doCustomHighlighting("missing-start-element-and-include.rng", false, true);
  }

  @Test
  public void testBadNsPrefix() {
    relaxNg.get().doHighlightingTest("bad-ns-prefix.rng");
  }

  @Test
  public void testBadElement() {
    relaxNg.get().doExternalToolHighlighting("bad-element.rng");
  }

  @Test
  public void testInclude() {
    relaxNg.get().getFixture().copyFileToProject("include.rng");
    relaxNg.get().doHighlightingTest("good-include.rng");
  }

  @Test
  public void testIncludedRef1() {
    relaxNg.get().getFixture().copyFileToProject("include.rng");
    relaxNg.get().doHighlightingTest("good-include-ref-1.rng");
  }

  @Test
  public void testResolveIncludedRef1() {
    relaxNg.get().getFixture().copyFileToProject("include.rng");

    final PsiReference ref = relaxNg.get().getFixture().getReferenceAtCaretPositionWithAssertion("resolve-include-ref-1.rng");
    ReadAction.run(() -> {
      final PsiElement element = ref.resolve();
      assertTrue(element instanceof XmlTag);
      assertNotSame(element.getContainingFile(), ref.getElement().getContainingFile());
      assertEquals(0, ((XmlTag)element).getSubTags().length);
    });
  }

  @Test
  public void testResolveIncludedRef2() {
    relaxNg.get().getFixture().copyFileToProject("include.rng");

    final PsiReference ref = relaxNg.get().getFixture().getReferenceAtCaretPositionWithAssertion("resolve-include-ref-2.rng");
    assertTrue(ref instanceof PsiPolyVariantReference, "PolyVariantRef");

    ReadAction.run(() -> {
      final PsiElement element = ref.resolve();
      assertNull(element);

      final ResolveResult[] results = ((PsiPolyVariantReference)ref).multiResolve(false);
      assertEquals(2, results.length);

      for (ResolveResult result : results) {
        PsiElement e = result.getElement();
        assertTrue(e instanceof XmlTag);

        final int contentLength = ((XmlTag)e).getSubTags().length;
        if (e.getContainingFile() == ref.getElement().getContainingFile()) {
          assertEquals(1, contentLength);
        } else {
          assertEquals(0, contentLength);
        }
      }
    });
  }

  @Test
  public void testBadInclude() {
    relaxNg.get().doHighlightingTest("bad-include.rng");
  }
}