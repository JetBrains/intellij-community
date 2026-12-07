// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.lang.properties.charset.Native2AsciiCharset;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.psi.Property;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.copy;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class PropertiesCharsetTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  @TempDir
  Path tempDir;
  private PsiFile myFile;
  private String testName;
  private boolean myOldIsNative;
  private Charset myOldCs;
  private Charset myOldCharset;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    Project project = codeInsightFixture.get().getProject();
    myOldIsNative = EncodingProjectManager.getInstance(project).isNative2AsciiForPropertiesFiles();
    myOldCs = EncodingProjectManager.getInstance(project).getDefaultCharsetForPropertiesFiles(null);
    myOldCharset = EncodingProjectManager.getInstance(project).getDefaultCharset();
  }

  @AfterEach
  void tearDown() {
    Project project = codeInsightFixture.get().getProject();
    EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, myOldIsNative);
    EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, myOldCs);
    if (myOldCharset != null) {
      EncodingProjectManager.getInstance(project).setDefaultCharsetName(myOldCharset.name());
    }
  }

  private void configureByText(@NonNls final String text) {
    myFile = codeInsightFixture.get().addFileToProject(testName + ".properties", text);
  }

  @Test
  public void testCharsetOn() throws Exception {
    Project project = codeInsightFixture.get().getProject();
    EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, true);

    configureByText("\\u1234\\uxxxx\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y");
    final Property property = ReadAction.computeBlocking(() -> {
      List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
      assertEquals(1, properties.size());
      final Property result = (Property)properties.get(0);
      assertEquals("\u1234\\uxxxx\\n\\t\\y", result.getKey());
      assertEquals("\u3210\\uzzzz\\n\\t\\y", result.getValue());
      return result;
    });
    WriteCommandAction.runWriteCommandAction(project, () -> ApplicationManager.getApplication().runWriteAction(() -> {
      property.setName("\u041f\\uyyyy\\n\\t\\y");
    }));

    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    VirtualFile virtualFile = myFile.getVirtualFile();
    // copy to other file type to stop charset mingling

    VirtualFile newFile = copy(virtualFile, virtualFile.getParent(), "xxx.txt");
    String chars = VfsUtilCore.loadText(newFile);
    assertEquals("\\u041F\\uyyyy\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y", chars);
  }

  @Test
  public void testCharsetOff() {
    Project project = codeInsightFixture.get().getProject();
    EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, false);
    EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, StandardCharsets.ISO_8859_1);

    PlatformTestUtil.withEncoding(StandardCharsets.UTF_8, () -> {
      configureByText("\\u1234\\uxxxx\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y");
      final Property property = ReadAction.computeBlocking(() -> {
        List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
        assertEquals(1, properties.size());
        final Property result = (Property)properties.get(0);
        assertEquals("\\u1234\\uxxxx\\n\\t\\y", result.getKey());
        assertEquals("\\u3210\\uzzzz\\n\\t\\y", result.getValue());
        return result;
      });
      WriteCommandAction.runWriteCommandAction(project, () -> ApplicationManager.getApplication().runWriteAction(() -> {
        property.setName("\u041f\\uyyyy\\n\\t\\y");
      }));

      EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
      VirtualFile virtualFile = myFile.getVirtualFile();
      // copy to other file type to stop charset mingling
      VirtualFile newFile = copy(virtualFile, virtualFile.getParent(), "xxx.txt");
      String chars = VfsUtilCore.loadText(newFile);
      // 0x41f converted to '?' because it cannot be represented in ISO-8859-1
      assertEquals("?\\uyyyy\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y", chars);
    });
  }

  @Test
  public void testDefaultCharset() {
    Project project = codeInsightFixture.get().getProject();
    EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, false);
    EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, null);
    EncodingProjectManager.getInstance(project).setEncoding(null, StandardCharsets.UTF_8);

    PlatformTestUtil.withEncoding(StandardCharsets.UTF_8, () -> {
      configureByText("\\u1234\\uxxxx\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y");
      final Property property = ReadAction.computeBlocking(() -> {
        List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
        assertEquals(1, properties.size());
        final Property result = (Property)properties.get(0);
        assertEquals("\\u1234\\uxxxx\\n\\t\\y", result.getKey());
        assertEquals("\\u3210\\uzzzz\\n\\t\\y", result.getValue());
        return result;
      });
      WriteCommandAction.runWriteCommandAction(project, () -> ApplicationManager.getApplication().runWriteAction(() -> {
        property.setName("\\u041f\\uyyyy\\n\\t\\y");
      }));

      EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
      VirtualFile virtualFile = myFile.getVirtualFile();
      // copy to other file type to stop charset mingling
      VirtualFile newFile = copy(virtualFile, virtualFile.getParent(), "xxx.txt");
      String chars = VfsUtilCore.loadText(newFile);
      assertEquals("\\u041f\\uyyyy\\n\\t\\y=\\u3210\\uzzzz\\n\\t\\y", chars);
    });
  }

  @Test
  public void testCharsBelow128() throws Exception {
    Project project = codeInsightFixture.get().getProject();
    EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, true);
    EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, null);
    EncodingProjectManager.getInstance(project).setEncoding(null, StandardCharsets.UTF_8);

    configureByText("xxx=\\u3210\\uzzzz\\n\\t\\y");
    final IProperty property = ReadAction.computeBlocking(() -> {
      List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
      assertEquals(1, properties.size());
      return properties.get(0);
    });
    WriteCommandAction.runWriteCommandAction(
      project, () -> ApplicationManager.getApplication().runWriteAction(() -> property.setValue("\u00e7\u007f\u0080\u00ff\u0024")));

    EdtTestUtil.runInEdtAndWait(() -> FileDocumentManager.getInstance().saveAllDocuments());
    VirtualFile virtualFile = myFile.getVirtualFile();
    // copy to other file type to stop charset mingling
    VirtualFile newFile = copy(virtualFile, virtualFile.getParent(), "xxx.txt");
    String chars = VfsUtilCore.loadText(newFile);
    assertEquals("xxx=\\u00E7\u007F\\u0080\\u00FF\u0024", chars);
  }

  @Test
  public void testForceRefresh() throws Exception {
    Project project = codeInsightFixture.get().getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, true);
      EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, null);
      EncodingProjectManager.getInstance(project).setEncoding(null, StandardCharsets.UTF_8);
      UIUtil.dispatchAllInvocationEvents();
    });

    configureByText("xxx=\\u1234");
    codeInsightFixture.get().configureFromExistingVirtualFile(myFile.getVirtualFile());

    ReadAction.run(() -> {
      List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
      assertEquals(1, properties.size());
      IProperty property = properties.get(0);
      assertEquals('\u1234' + "", property.getValue());
    });

    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, false);
      UIUtil.dispatchAllInvocationEvents();
      PsiDocumentManager.getInstance(project).commitAllDocuments();
    });

    ReadAction.run(() -> {
      List<IProperty> properties = ((PropertiesFile)myFile).getProperties();
      assertEquals(1, properties.size());
      IProperty property = properties.get(0);
      assertEquals("\\u1234", property.getValue());
    });
  }

  @Test
  public void testChangeEncodingMustReloadFile() throws Exception {
    Project project = codeInsightFixture.get().getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, false);
      EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, StandardCharsets.UTF_8);
      UIUtil.dispatchAllInvocationEvents();
    });

    configureByText("xxx=\\u1234");
    assertEquals(StandardCharsets.UTF_8, myFile.getVirtualFile().getCharset());

    Charset win = Charset.forName("windows-1251");
    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, win);
      UIUtil.dispatchAllInvocationEvents();
    });

    assertEquals(win, myFile.getVirtualFile().getCharset());
  }

  @Test
  public void testBOMMarkedFileWithNativeConversion() throws Exception {
    Project project = codeInsightFixture.get().getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      EncodingProjectManager.getInstance(project).setNative2AsciiForPropertiesFiles(null, true);
      EncodingProjectManager.getInstance(project).setDefaultCharsetForPropertiesFiles(null, StandardCharsets.UTF_8);
      UIUtil.dispatchAllInvocationEvents();
    });

    File ioFile = tempDir.resolve("copy.properties").toFile();
    FileUtil.writeToFile(ioFile, CharsetToolkit.UTF8_BOM);
    FileUtil.writeToFile(ioFile, "general-notice=\\u062a\\u0648\\u062c\\u0647", true);

    VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile);
    assertNotNull(file);

    PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> (PropertiesFile)PsiManager.getInstance(project).findFile(file));
    assertNotNull(propertiesFile);

    assertEquals(Native2AsciiCharset.makeNative2AsciiEncodingName(CharsetToolkit.UTF8), file.getCharset().name());
  }
}
