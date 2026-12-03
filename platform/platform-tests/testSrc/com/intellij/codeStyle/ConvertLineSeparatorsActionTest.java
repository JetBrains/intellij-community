// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeStyle;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.impl.LoadTextUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class ConvertLineSeparatorsActionTest {
  private final TestFixture<Project> projectFixture = projectFixture();
  private final TestFixture<Path> tempDirFixture = tempPathFixture();
  private int myFileCount;

  @Test
  public void testLF2CRLF() throws IOException {
    checkConvert("a\nb", new ConvertToWindowsLineSeparatorsAction(), "a\r\nb");
  }
  @Test
  public void testCRLF2LF() throws IOException {
    checkConvert("a\r\nb", new ConvertToUnixLineSeparatorsAction(), "a\nb");
  }
  @Test
  public void testCR2LF() throws IOException {
    checkConvert("a\rb", new ConvertToUnixLineSeparatorsAction(), "a\nb");
  }
  @Test
  public void testCRLF2CR() throws IOException {
    checkConvert("a\r\nb", new ConvertToMacLineSeparatorsAction(), "a\rb");
  }

  @NotNull
  private VirtualFile checkConvert(@NotNull String oldContent, @NotNull AbstractConvertLineSeparatorsAction action, @NotNull String expectedContent) throws IOException {
    VirtualFile vf = createTempVirtualFile(oldContent);
    DataContext context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, projectFixture.get())
      .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, new VirtualFile[]{vf})
      .build();
    EdtTestUtil.runInEdtAndWait(() -> action.actionPerformed(AnActionEvent.createFromDataContext("", null, context)));
    String newContent = FileUtil.loadFile(new File(vf.getPath()));
    assertEquals(expectedContent, newContent);
    return vf;
  }

  @Test
  public void testChangeLineSeparatorOnEmptyFileShouldPersist() throws IOException {
    VirtualFile vf = createTempVirtualFile("");
    String separator = FileDocumentManager.getInstance().getLineSeparator(vf, projectFixture.get());
    AbstractConvertLineSeparatorsAction action = separator.equals("\n") ? new ConvertToWindowsLineSeparatorsAction() : new ConvertToUnixLineSeparatorsAction();

    VirtualFile file = checkConvert("", action, "");
    String newSeparator = FileDocumentManager.getInstance().getLineSeparator(file, projectFixture.get());
    String expectedSeparator = separator.equals("\n") ? "\r\n" : "\n";
    assertEquals(expectedSeparator, newSeparator);
    Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(file));

    EdtTestUtil.runInEdtAndWait(() -> {
      WriteAction.run(() -> document.setText("a\nb"));
      FileDocumentManager.getInstance().saveAllDocuments();
    });
    assertEquals("a\nb", LoadTextUtil.loadText(file).toString());
    assertEquals(StringUtil.toHexString(("a" + expectedSeparator + "b").getBytes(StandardCharsets.UTF_8)), StringUtil.toHexString(file.contentsToByteArray()));
  }

  private @NotNull VirtualFile createTempVirtualFile(@NotNull String content) throws IOException {
    VirtualFile dir = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDirFixture.get());
    String name = "file" + (++myFileCount) + ".txt";
    return WriteAction.computeAndWait(() -> {
      VirtualFile file = dir.createChildData(this, name);
      if (!content.isEmpty()) {
        file.setBinaryContent(content.getBytes(StandardCharsets.UTF_8));
      }
      return file;
    });
  }
}
