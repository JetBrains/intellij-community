/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.xml;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection;
import com.intellij.javaee.ExternalResourceManagerEx;
import com.intellij.javaee.XMLCatalogConfigurable;
import com.intellij.javaee.XMLCatalogManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.apache.xml.resolver.CatalogManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URI;
import java.util.List;
import java.util.Vector;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@SuppressWarnings("UseOfObsoleteCollectionType")
@TestApplication
public class XMLCatalogManagerTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(getTestDataPath());
    myFixture.enableInspections(new XmlUnresolvedReferenceInspection());
  }

  @Test
  public void testCatalogManager() throws Exception {
    XMLCatalogManager manager = getManager();
    CatalogManager catalogManager = manager.getManager();
    Vector files = catalogManager.getCatalogFiles();
    assertEquals(1, files.size());
    String filePath = (String)files.get(0);
    assertTrue(filePath.endsWith("catalog.xml"), filePath);
    assertTrue(new File(new URI(filePath)).exists(), filePath);
  }

  @Test
  public void testRelativeCatalogs() {
    XMLCatalogManager manager = new XMLCatalogManager(getTestDataPath() + "relative.properties");
    CatalogManager catalogManager = manager.getManager();
    Vector files = catalogManager.getCatalogFiles();
    assertEquals(1, files.size());
    String filePath = (String)files.get(0);
    assertTrue(filePath.endsWith("catalog.xml"), filePath);
    String resolve = getManager().resolve("-//W3C//DTD XHTML 1.0 Strict//EN");
    assertNotNull(resolve);
    assertTrue(resolve.endsWith("/catalog/xhtml1-strict.dtd"), resolve);
  }

  @Test
  public void testResolvePublic() {
    String resolve = getManager().resolve("-//W3C//DTD XHTML 1.0 Strict//EN");
    assertNotNull(resolve);
    assertTrue(resolve.endsWith("/catalog/xhtml1-strict.dtd"), resolve);
  }

  @Test
  public void testResolveSystem() {
    String resolve = getManager().resolve("http://www.w3.org/TR/xhtml1/DTD/xhtml1-strict.dtd");
    assertNotNull(resolve);
    assertTrue(resolve.endsWith("/catalog/xhtml1-strict.dtd"), resolve);
  }

  @Test
  public void testResolveUri() {
    String resolve = getManager().resolve("test-node.xsl");
    assertNotNull(resolve);
    assertEquals("file:/C:/temp/catalog-test/library/test-node.xsl", resolve);
  }

  @Test
  public void testHighlighting() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("policy.xml");
    List<HighlightInfo> infos = myFixture.doHighlighting();
    assertThat(infos).hasSize(27);
    String expectedUrn = "urn:oasis:names:tc:xacml:1.0:policy";
    boolean hasUrn = false;
    for (HighlightInfo info : infos) {
      String text = info.getText();
      assertThat(text).isIn("x", expectedUrn);
      hasUrn |= expectedUrn.equals(text);
    }
    assertTrue(hasUrn);
  }

  @Test
  public void testFixedHighlighting() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("policy.xml");
    try {
      ExternalResourceManagerEx.getInstanceEx().setCatalogPropertiesFile(getTestDataPath() + "catalog.properties");
      myFixture.checkHighlighting();
    }
    finally {
      ExternalResourceManagerEx.getInstanceEx().setCatalogPropertiesFile(null);
    }
  }

  @Test
  public void testConfigurable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      XMLCatalogConfigurable configurable = new XMLCatalogConfigurable(codeInsightFixture.get().getProject());
      try {
        assertFalse(configurable.isModified());
      }
      finally {
        configurable.disposeUIResources();
      }
    });
  }

  private XMLCatalogManager getManager() {
    return new XMLCatalogManager(getTestDataPath() + "catalog.properties");
  }

  private static String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath() + "/xml/tests/testData/catalog/";
  }
}
