// Copyright 2000-2026 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.lang.properties.psi.PropertiesElementFactory;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.psi.Property;
import com.intellij.lang.properties.psi.codeStyle.PropertiesCodeStyleSettings;
import com.intellij.lang.properties.psi.impl.PropertyImpl;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexImpl;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
public class PropertiesFileTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private PropertiesFile configureByText(String text) {
    PsiFile file = codeInsightFixture.get().configureByText(PropertiesFileType.INSTANCE, text);
    return ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(file));
  }

  private static void checkFileStructure(PropertiesFile propertiesFile) {
    ReadAction.run(() -> PsiTestUtil.checkFileStructure((PsiFile)propertiesFile));
  }

  @Test
  public void testAddPropertyAfterComment() {
    final PropertiesFile propertiesFile = configureByText("#xxxxx");
    WriteCommandAction.runWriteCommandAction(codeInsightFixture.get().getProject(), () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });
    checkFileStructure(propertiesFile);

    ReadAction.run(() -> {
      List<IProperty> properties = propertiesFile.getProperties();
      IProperty added = properties.getFirst();
      assertPropertyEquals(added, "kkk", "vvv");
    });
  }

  @Test
  public void testAddPropertyAfterComment2() {
    final PropertiesFile propertiesFile = configureByText("#xxxxx\n");
    WriteCommandAction.runWriteCommandAction(codeInsightFixture.get().getProject(), () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });
    checkFileStructure(propertiesFile);

    ReadAction.run(() -> {
      List<IProperty> properties = propertiesFile.getProperties();
      IProperty added = properties.getFirst();
      assertPropertyEquals(added, "kkk", "vvv");
    });
  }

  private static void assertPropertyEquals(final IProperty property, @NonNls String name, @NonNls String value) {
    assertEquals(name, property.getName());
    assertEquals(value, property.getValue());
  }

  @Test
  public void testAddPropertyAfterProperty() {
    final PropertiesFile propertiesFile = configureByText("xxx=yyy");
    WriteCommandAction.runWriteCommandAction(null, () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });
    checkFileStructure(propertiesFile);

    ReadAction.run(() -> {
      List<IProperty> properties = propertiesFile.getProperties();
      assertEquals(2, properties.size());
      assertPropertyEquals(properties.get(1), "xxx", "yyy");
      assertPropertyEquals(properties.get(0), "kkk", "vvv");
    });
  }

  @Test
  public void testDeleteProperty() {
    PropertiesFile propertiesFile = configureByText("xxx=yyy\n#s\nzzz=ttt\n\n");

    final List<IProperty> properties = ReadAction.computeBlocking(() -> propertiesFile.getProperties());
    ReadAction.run(() -> {
      assertEquals(2, properties.size());
      assertPropertyEquals(properties.get(0), "xxx", "yyy");
      assertPropertyEquals(properties.get(1), "zzz", "ttt");
    });

    WriteCommandAction.runWriteCommandAction(null, () -> properties.get(1).getPsiElement().delete());

    ReadAction.run(() -> {
      List<IProperty> propertiesAfter = propertiesFile.getProperties();
      assertEquals(1, propertiesAfter.size());
      assertPropertyEquals(propertiesAfter.getFirst(), "xxx", "yyy");
    });
  }

  @Test
  public void testDeletePropertyWhitespaceAround() {
    PropertiesFile propertiesFile = configureByText("xxx=yyy\nxxx2=tyrt\nxxx3=ttt\n\n");

    final Property property = ReadAction.computeBlocking(() -> (Property)propertiesFile.findPropertyByKey("xxx2"));
    WriteCommandAction.runWriteCommandAction(null, property::delete);
    checkFileStructure(propertiesFile);

    assertEquals("xxx=yyy\nxxx3=ttt\n\n", ReadAction.computeBlocking(() -> propertiesFile.getContainingFile().getText()));
  }

  @Test
  public void testDeletePropertyWhitespaceAhead() {
    PropertiesFile propertiesFile = configureByText("xxx=yyy\nxxx2=tyrt\nxxx3=ttt\n\n");

    final Property property = ReadAction.computeBlocking(() -> (Property)propertiesFile.findPropertyByKey("xxx"));
    WriteCommandAction.runWriteCommandAction(null, property::delete);
    checkFileStructure(propertiesFile);

    assertEquals("xxx2=tyrt\nxxx3=ttt\n\n", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testAddToEnd() throws IncorrectOperationException {
    final PropertiesFile propertiesFile = configureByText("a=b\\nccc");
    assertEquals(1, ReadAction.computeBlocking(() -> propertiesFile.getProperties().size()));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });
    checkFileStructure(propertiesFile);

    assertEquals("a=b\\nccc\nkkk=vvv", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testUnescapedValue() {
    PropertiesFile propertiesFile = configureByText("a=b\\nc\\u0063c");
    assertEquals("b\nccc", ReadAction.computeBlocking(() -> propertiesFile.getProperties().getFirst().getUnescapedValue()));
  }

  @Test
  public void testUnescapedLineBreak() {
    PropertiesFile propertiesFile = configureByText("a=b\\\n\t  c");
    assertEquals("bc", ReadAction.computeBlocking(() -> propertiesFile.getProperties().getFirst().getUnescapedValue()));
  }

  @Test
  public void testAddEmptyPropertyAfter() throws IncorrectOperationException {
    final PropertiesFile propertiesFile = configureByText("a=b\nc=d\ne=f");
    final Property c = ReadAction.computeBlocking(() -> (Property)propertiesFile.findPropertyByKey("c"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      propertiesFile.addPropertyAfter("key", "", c);
    });
    checkFileStructure(propertiesFile);

    assertEquals("a=b\nc=d\nkey=\ne=f", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testAddPropertyAfter() throws IncorrectOperationException {
    Project project = codeInsightFixture.get().getProject();
    final PropertiesFile propertiesFile = configureByText("a=b\nc=d\ne=f");
    final Property c = ReadAction.computeBlocking(() -> (Property)propertiesFile.findPropertyByKey("c"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      propertiesFile.addPropertyAfter(PropertiesElementFactory.createProperty(project, "kkk", "vvv", null), c);
    });
    checkFileStructure(propertiesFile);

    assertEquals("a=b\nc=d\nkkk=vvv\ne=f", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testAddPropertyAfterLast() throws IncorrectOperationException {
    Project project = codeInsightFixture.get().getProject();
    final PropertiesFile propertiesFile = configureByText("a=b\nc=d\ne=f");
    final Property p = ReadAction.computeBlocking(() -> (Property)propertiesFile.findPropertyByKey("e"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      propertiesFile.addPropertyAfter(PropertiesElementFactory.createProperty(project, "kkk", "vvv", null), p);
    });
    checkFileStructure(propertiesFile);

    assertEquals("a=b\nc=d\ne=f\nkkk=vvv", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testAddPropertyAfterInBeginning() throws IncorrectOperationException {
    Project project = codeInsightFixture.get().getProject();
    final PropertiesFile propertiesFile = configureByText("a=b\nc=d\ne=f");
    WriteCommandAction.runWriteCommandAction(project, () -> {
      propertiesFile.addPropertyAfter(PropertiesElementFactory.createProperty(project, "kkk", "vvv", null), null);
    });
    checkFileStructure(propertiesFile);

    assertEquals("kkk=vvv\na=b\nc=d\ne=f", ReadAction.computeBlocking(() -> propertiesFile.getText()));
  }

  @Test
  public void testUnescapedKey() throws IncorrectOperationException {
    PropertiesFile propertiesFile = configureByText("a\\:b=xxx\nc\\ d=xxx\n\\ e\\=f=xxx\n\\u1234\\uxyzt=xxxx");
    ReadAction.run(() -> {
      List<IProperty> properties = propertiesFile.getProperties();
      assertEquals("a:b", properties.get(0).getUnescapedKey());
      assertEquals("c d", properties.get(1).getUnescapedKey());
      assertEquals(" e=f", properties.get(2).getUnescapedKey());
      assertEquals("\u1234\\uxyzt", properties.get(3).getUnescapedKey());
    });
  }

  @Test
  public void testNonDefaultKeyValueDelimiter() {
    Project project = codeInsightFixture.get().getProject();
    final PropertiesCodeStyleSettings codeStyleSettings = PropertiesCodeStyleSettings.getInstance(project);
    codeStyleSettings.KEY_VALUE_DELIMITER_CODE = 1;
    ReadAction.run(() -> {
      final PropertyImpl property = (PropertyImpl)PropertiesElementFactory.createProperty(project, "xxx", "yyy", null);
      final char delimiter = property.getKeyValueDelimiter();
      assertEquals(':', delimiter);
      assertEquals("xxx:yyy", property.getPsiElement().getText());
    });
    codeStyleSettings.KEY_VALUE_DELIMITER_CODE = 0;
  }

  @Test
  public void testPropertyPresentationNonUniqueFilename() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("another/bundle.properties", "my.key=another value");
    myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject("bundle.properties", "my.<caret>key=value").getVirtualFile());
    Property property = assertInstanceOf(Property.class, ReadAction.computeBlocking(() -> myFixture.getElementAtCaret()));
    
    // Make sure that the files are visible by FilenameIndex.
    // UniqueVFilePathBuilder just skips this update on EDT (and this test is run on EDT).
    if (FileBasedIndex.getInstance() instanceof FileBasedIndexImpl index) {
      ReadAction.run(() -> index.getChangedFilesCollector().processFilesToUpdateInReadAction());
    }

    String moduleDirName = myFixture.getTempDirFixture().getFile("").getName();
    assertEquals(moduleDirName + "/bundle.properties", ReadAction.computeBlocking(() -> property.getPresentation().getLocationString()));
  }
}
