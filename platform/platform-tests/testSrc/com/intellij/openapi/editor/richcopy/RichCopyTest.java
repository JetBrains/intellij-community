// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.richcopy;

import com.intellij.openapi.editor.richcopy.view.HtmlTransferableData;
import com.intellij.openapi.editor.richcopy.view.RtfTransferableData;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.opentest4j.AssertionFailedError;

import java.awt.Font;
import java.awt.datatransfer.Transferable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class RichCopyTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  private static final String PLATFORM_SPECIFIC_PLACEHOLDER = "___PLATFORM_SPECIFIC___";

  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), false);
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testNormalSelection() throws Exception {
    doTest(false);
  }

  @Test
  public void testBlockSelection() throws Exception {
    doTest(true);
  }

  private void doTest(boolean columnMode) throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testName + ".java");
    runInEdtAndWait(() -> myFixture.getEditor().getColorsScheme().setEditorFontName(Font.MONOSPACED));
    if (columnMode) {
      myFixture.performEditorAction("EditorToggleColumnMode");
    }
    myFixture.performEditorAction("EditorCopy");
    Transferable contents = CopyPasteManager.getInstance().getContents();
    assertNotNull(contents);

    assertTrue(contents.isDataFlavorSupported(HtmlTransferableData.FLAVOR));
    String expectedHtml = getFileContents(testName + ".html");
    String actualHtml = readFully((Reader)contents.getTransferData(HtmlTransferableData.FLAVOR));
    assertMatches("HTML contents differs", expectedHtml, actualHtml);

    assertTrue(contents.isDataFlavorSupported(RtfTransferableData.FLAVOR));
    String expectedRtf = getFileContents(testName + ".rtf" + (SystemInfo.isMac ? ".mac" : ""));
    String actualRtf = readFully((InputStream)contents.getTransferData(RtfTransferableData.FLAVOR));
    assertMatches("RTF contents differs", expectedRtf, actualRtf);
  }

  // matches 'actual' with 'expected' treating PLATFORM_SPECIFIC_PLACEHOLDER in 'expected' as .* in regexp
  private static void assertMatches(String message, String expected, String actual) {
    int posInExpected = 0;
    int posInActual = 0;
    while (posInExpected < expected.length()) {
      int placeholderPos = expected.indexOf(PLATFORM_SPECIFIC_PLACEHOLDER, posInExpected);
      if (placeholderPos < 0) {
        if (posInExpected == 0 ? actual.equals(expected) : actual.substring(posInActual).endsWith(expected.substring(posInExpected))) {
          return;
        }
        else {
          throw new AssertionFailedError(message, expected, actual);
        }
      }
      String fixedSubstring = expected.substring(posInExpected, placeholderPos);
      int matchedPosInActual = actual.indexOf(fixedSubstring, posInActual);
      if (matchedPosInActual < 0 || posInExpected == 0 && matchedPosInActual > 0) {
        throw new AssertionFailedError(message, expected, actual);
      }
      posInExpected = placeholderPos + PLATFORM_SPECIFIC_PLACEHOLDER.length();
      posInActual = matchedPosInActual + fixedSubstring.length();
    }
  }

  private static String readFully(InputStream inputStream) throws IOException {
    byte[] bytes = FileUtilRt.loadBytes(inputStream);

    if (bytes.length == 0 || bytes[bytes.length - 1] != 0) {
      // Strings copied to the clipboard are expected to be null-terminated.
      throw new AssertionFailedError("String is not null-terminated");
    }

    return new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
  }

  private static String readFully(Reader reader) throws IOException {
    return new String(FileUtilRt.loadText(reader, 10000));
  }

  private String getFileContents(String fileName) throws IOException {
    return FileUtilRt.loadFile(new File(getTestDataPath() + fileName), true);
  }

  private static @NotNull String getTestDataPath() {
    return PlatformTestUtil.getPlatformTestDataPath() + "editor/richcopy/";
  }
}
