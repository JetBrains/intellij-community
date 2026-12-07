// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.html;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class MicrodataCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/microdata/");
  }

  private void doTestInHtml(String text, String... items) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureAndComplete(text);
    assertThat(myFixture.getLookupElementStrings()).contains(items);
  }

  private void doFailTestInHtml(String text, String... items) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    configureAndComplete(text);
    final List<String> lookups = myFixture.getLookupElementStrings();
    assertNotNull(lookups);
    for (String item : items) {
      assertFalse(lookups.contains(item), "Should not contain: " + item);
    }
  }

  private void configureAndComplete(String text) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(HtmlFileType.INSTANCE, text);
    myFixture.complete(CompletionType.BASIC);
  }

  @Test
  public void testScopeType() {
    doTestInHtml("<section <caret>></section>", "itemscope");
  }

  @Test
  public void testScopeInDivTag() {
    doTestInHtml("<div <caret>></div>", "itemscope");
  }

  @Test
  public void testScopeInSpanTag() {
    doTestInHtml("<span <caret>></span>", "itemscope");
  }

  @Test
  public void testScopeInATag() {
    doTestInHtml("<a <caret>></a>", "itemscope");
  }

  public void _testTypeInATag() {
    doFailTestInHtml("<a <caret>></a>", "itemtype", "itemid");
  }

  @Test
  public void testTypeInScope() {
    doTestInHtml("<section itemscope <caret>><div></div></section>", "itemtype", "itemid");
  }

  @Test
  public void testPropInScope() {
    doTestInHtml("<section itemscope><div <caret>></div></section>", "itemprop");
  }

  public void _testTypeWithinScope() {
    doFailTestInHtml("<section <caret>><div></div></section>", "itemtype", "itemid");
  }

  public void _testPropWithinScope() {
    doFailTestInHtml("<section><div <caret>></div></section>", "itemprop");
  }

  @Test
  public void testPropWithinScopeWithRef() {
    doTestInHtml("<body>" +
                 "<section itemscope itemref=\"bar foo\"></section>" +
                 "<section id=\"foo\"><div <caret>></div></section>" +
                 "</body>", "itemprop");
  }

  @Test
  public void testRefInScope() {
    doTestInHtml("<section itemscope itemref=\"b<caret>\"></section><p id=\"bar\"></p><p id=\"baz\"></p>", "bar", "baz");
  }

  @Test
  public void testPropValue(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile virtualFile = myFixture.copyFileToProject("Person.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Person", virtualFile.getPath(), disposable);
    doTestInHtml("<section itemscope itemtype=\"http://data-vocabulary.org/Person\"><div itemprop=\"<caret>\"></div></section>",
                 "name", "nickname", "photo", "title", "role", "url", "affiliation", "friend", "acquaintance", "address"
    );
  }

  @Test
  public void testPropValueSchemaOrgFormat(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile virtualFile = myFixture.copyFileToProject("Product.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://schema.org/Product", virtualFile.getPath(), disposable);
    doTestInHtml("<section itemscope itemtype=\"http://schema.org/Product\"><div itemprop=\"<caret>\"></div></section>",
                 "additionalType",
                 "aggregateRating",
                 "brand",
                 "color",
                 "depth",
                 "description",
                 "gtin13",
                 "gtin14",
                 "gtin8",
                 "height",
                 "image",
                 "isAccessoryOrSparePartFor",
                 "isConsumableFor",
                 "isRelatedTo",
                 "isSimilarTo",
                 "itemCondition",
                 "logo",
                 "manufacturer",
                 "model",
                 "mpn",
                 "name",
                 "offers",
                 "productID",
                 "releaseDate",
                 "review",
                 "reviews",
                 "sku",
                 "url",
                 "weight",
                 "width"
    );
  }

  @Test
  public void testPropValueSchemaOrgFormatWithLinks(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile virtualFile = myFixture.copyFileToProject("Rating.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://schema.org/Rating", virtualFile.getPath(), disposable);
    doTestInHtml("<section itemscope itemtype=\"http://schema.org/Rating\"><div itemprop=\"<caret>\"></div></section>",
                 "alternateName",
                 "bestRating",
                 "description",
                 "image",
                 "name",
                 "potentialAction",
                 "ratingValue",
                 "reviewRating",
                 "sameAs",
                 "url",
                 "worstRating"
    );
  }

  @Test
  public void testPropValueFromTwoTypes(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile personFile = myFixture.copyFileToProject("Person.html");
    final VirtualFile addressFile = myFixture.copyFileToProject("Address.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Person", personFile.getPath(), disposable);
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Address", addressFile.getPath(), disposable);
    doTestInHtml(
      "<section itemscope itemtype=\"http://data-vocabulary.org/Person http://data-vocabulary.org/Address\"><div itemprop=\"<caret>\"></div></section>",
      "name", "nickname", "photo", "title", "role", "url", "affiliation", "friend", "acquaintance", "address",
      "street-address", "locality", "region", "postal-code", "country-name"
    );
  }

  @Test
  public void testPropValueFromRef(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile virtualFile = myFixture.copyFileToProject("Person.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Person", virtualFile.getPath(), disposable);
    doTestInHtml("<body>" +
                 "<section itemscope itemtype=\"http://data-vocabulary.org/Person\" itemref=\"foo\"></section>" +
                 "<section id=\"foo\"><div itemprop=\"<caret>\"></div></section>" +
                 "</body>",
                 "name", "nickname", "photo", "title", "role", "url", "affiliation", "friend", "acquaintance", "address"
    );
  }

  @Test
  public void testPropValueNestedScopes(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile personFile = myFixture.copyFileToProject("Person.html");
    final VirtualFile addressFile = myFixture.copyFileToProject("Address.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Person", personFile.getPath(), disposable);
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Address", addressFile.getPath(), disposable);
    doTestInHtml("""
                   <div itemscope itemtype="http://data-vocabulary.org/Person">
                       My name is <span itemprop="name">Smith</span>
                       <span itemprop="<caret>" itemscope itemtype="http://data-vocabulary.org/Address">
                           <span itemprop="locality">Albuquerque</span>
                           <span itemprop="region">NM</span>
                       </span>
                   </div>""",
                 "name", "nickname", "photo", "title", "role", "url", "affiliation", "friend", "acquaintance", "address"
    );
  }

  @Test
  public void testPropValueNestedScopesDifferentTrees(@TestDisposable Disposable disposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final VirtualFile personFile = myFixture.copyFileToProject("Person.html");
    final VirtualFile addressFile = myFixture.copyFileToProject("Address.html");
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Person", personFile.getPath(), disposable);
    ExternalResourceManagerExBase.registerResourceTemporarily("http://data-vocabulary.org/Address", addressFile.getPath(), disposable);
    doTestInHtml("""
                   <div itemscope itemtype="http://data-vocabulary.org/Person" >
                       name is <span itemprop="name">ann</span>
                       role is <span itemprop="role">smth</span>
                      <span itemprop="address" itemscope
                            itemtype="http://data-vocabulary.org/Address" itemref="qq">
                         <span itemprop="locality">spb</span>
                      </span>
                   </div>
                   <div>
                       <span id="qq" itemprop="<caret>">russia</span>
                   </div>""",
                 "street-address", "locality", "region", "postal-code", "country-name"
    );
  }
}
