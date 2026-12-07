/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.lang.properties.xml;

import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.xml.XmlFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileContentImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class XmlPropertiesIndexTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/xml/");
  }

  @Test
  public void testIndex() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.configureByFile("foo.xml");
    final VirtualFile file = psiFile.getVirtualFile();
    Map<XmlPropertiesIndex.Key, String> map = ReadAction.computeBlocking(() -> new XmlPropertiesIndex().map(FileContentImpl.createByFile(file)));

    assertEquals(3, map.size());
    XmlPropertiesIndex.Key fooKey = new XmlPropertiesIndex.Key("foo");
    assertEquals("bar", map.get(fooKey));
    assertEquals("baz", map.get(new XmlPropertiesIndex.Key("fu")));
    assertTrue(map.containsKey(XmlPropertiesIndex.MARKER_KEY));

    assertTrue(ReadAction.computeBlocking(() -> XmlPropertiesIndex.isPropertiesFile((XmlFile)psiFile)));

    List<String> values = new ArrayList<>();
    ReadAction.run(() -> FileBasedIndex.getInstance().processValues(
      XmlPropertiesIndex.NAME,
      fooKey,
      null,
      (file1, value) -> values.add(value),
      GlobalSearchScope.allScope(myFixture.getProject())));
    assertEquals("bar", assertThat(values).singleElement().actual());
  }

  @Test
  public void testSystemId() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.configureByFile("wrong.xml");
    final VirtualFile file = psiFile.getVirtualFile();
    Map<XmlPropertiesIndex.Key, String> map = ReadAction.computeBlocking(() -> new XmlPropertiesIndex().map(FileContentImpl.createByFile(file)));

    assertEquals(0, map.size());

    assertFalse(ReadAction.computeBlocking(() -> XmlPropertiesIndex.isPropertiesFile((XmlFile)psiFile)));
  }
}
