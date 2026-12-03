// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.modcommand;

import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.UserBinaryFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public final class ModCommandTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testBinaryFile() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      VirtualFile root = myFixture.getFile().getVirtualFile().getParent();
      FutureVirtualFile futureFile = new FutureVirtualFile(root, "test.dat", UserBinaryFileType.INSTANCE);
      byte[] content = {'h', 'e', 'l', 'l', 'o'};
      ModCreateFile command = new ModCreateFile(futureFile, new ModCreateFile.Binary(content));
      ModCommandExecutor executor = ModCommandExecutor.getInstance();
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      IntentionPreviewInfo preview = executor.getPreview(command, context);
      assertEquals(new IntentionPreviewInfo.CustomDiff(UserBinaryFileType.INSTANCE, "test.dat", "", "(binary content)", true), preview);
      ModCommandExecutor.BatchExecutionResult result = executor.executeInBatch(context, command);
      assertEquals(ModCommandExecutor.Result.SUCCESS, result);
      VirtualFile child = root.findChild("test.dat");
      assertNotNull(child);
      assertArrayEquals(content, child.contentsToByteArray());
    });
  }
  
  @Test
  public void testBrowse() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      ModCommand command = ModCommand.openUrl("https://example.com");
      ModCommandExecutor executor = ModCommandExecutor.getInstance();
      IntentionPreviewInfo preview = executor.getPreview(command, context);
      assertEquals(new IntentionPreviewInfo.Html(HtmlChunk.text("Browse \"https://example.com\"")), preview);
      ModCommandExecutor.BatchExecutionResult result = executor.executeInBatch(context, command);
      assertEquals(ModCommandExecutor.Result.INTERACTIVE, result);
    });
  }
  
  @Test
  public void testShrink() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      ModUpdateFileText command =
        new ModUpdateFileText(myFixture.getFile().getVirtualFile(), "example", "bye", List.of(new ModUpdateFileText.Fragment(0, 7, 3)));
      ModUpdateFileText shrunk = command.shrinkFragments();
      assertEquals(List.of(new ModUpdateFileText.Fragment(0, 6, 2)), shrunk.updatedRanges());
    });
  }
  
  @Test
  public void testCreateDirectories() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      ModCommand command = ModCommand.psiUpdate(myFixture.getFile(), (f, u) -> {
        PsiDirectory d = u.getWritable(myFixture.getFile().getContainingDirectory());
        PsiDirectory dir1 = d.createSubdirectory("a");
        PsiDirectory dir2 = dir1.createSubdirectory("b");
        dir1.createSubdirectory("c");
        PsiFile file = dir2.createFile("x.txt");
        file.getFileDocument().insertString(0, "hello");
      });
      ModCompositeCommand compositeCommand = assertInstanceOf(ModCompositeCommand.class, command);
      String rootPath = myFixture.getFile().getVirtualFile().getParent().getPath();
      String actual = compositeCommand.commands().stream().map(cmd -> {
        ModCreateFile createFile = assertInstanceOf(ModCreateFile.class, cmd);
        return createFile.file().getPath().replace(rootPath, "/src") + " | " + createFile.content() + "\n";
      }).collect(Collectors.joining());
      assertEquals("""
                     /src/a | Directory[]
                     /src/a/b | Directory[]
                     /src/a/b/x.txt | Text[text=hello]
                     /src/a/c | Directory[]
                     """, actual);
      ModCommandExecutor.executeInteractively(ActionContext.from(null, myFixture.getFile()), "", null, () -> command);
      VirtualFile target = myFixture.getFile().getVirtualFile().findFileByRelativePath("../a/b/x.txt");
      assertNotNull(target);
      PsiFile targetFile = PsiManager.getInstance(myFixture.getProject()).findFile(target);
      assertEquals("hello", targetFile.getFileDocument().getCharsSequence().toString());
    });
  }
  
  @Test
  public void testCreateDirectoriesPreview() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      ModCommand command = ModCommand.psiUpdate(myFixture.getFile(), (f, u) -> {
        PsiDirectory d = u.getWritable(myFixture.getFile().getContainingDirectory());
        PsiDirectory dir1 = d.createSubdirectory("a");
        dir1.createSubdirectory("b");
        dir1.createSubdirectory("c");
      });
      IntentionPreviewInfo preview = ModCommandExecutor.getInstance().getPreview(command, ActionContext.from(null, myFixture.getFile()));
      IntentionPreviewInfo.Html html = assertInstanceOf(IntentionPreviewInfo.Html.class, preview);
      String actual = html.content().toString();
      assertEquals("<p>Create directories:<br/>&bull; a<br/>&bull; a/b<br/>&bull; a/c</p>", actual);
    });
  }

  @Test
  public void testCreateDirectoriesAndMovePreview() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      VirtualFile vFile = myFixture.getFile().getVirtualFile();
      FutureVirtualFile target = new FutureVirtualFile(vFile.getParent(), "a", null);
      ModCommand command = new ModCreateFile(target, new ModCreateFile.Directory())
        .andThen(new ModMoveFile(vFile, new FutureVirtualFile(target, vFile.getName(), vFile.getFileType())));
      IntentionPreviewInfo preview = ModCommandExecutor.getInstance().getPreview(command, ActionContext.from(null, myFixture.getFile()));
      IntentionPreviewInfo.Html html = assertInstanceOf(IntentionPreviewInfo.Html.class, preview);
      String rootPath = vFile.getParent().getPath();
      String actual = html.content().toString()
        .replace(FileUtil.toSystemDependentName(rootPath), File.separator + "src")
        .replace(rootPath, File.separator + "src");
      assertEquals("""
                     Create directory &#39;a&#39;<br/><br/><p><icon src="file"/>&nbsp;dummy.txt &rarr; \
                     <icon src="dir"/>&nbsp;$src$a</p>""".replace("$", File.separator), actual);
    });
  }

  // IJPL-242842
  @Test
  public void testCreateFileInNestedDirectoryAndMoveTo() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.configureByText("dummy.txt", "");
      ModCommand command = ModCommand.psiUpdate(myFixture.getFile(), (f, u) -> {
        PsiDirectory d = u.getWritable(myFixture.getFile().getContainingDirectory());
        PsiDirectory dir1 = d.createSubdirectory("a");
        PsiDirectory dir2 = dir1.createSubdirectory("b");
        PsiDirectory dir3 = dir2.createSubdirectory("c");
        PsiFile file = dir3.createFile("dummy.txt");
        file.getFileDocument().insertString(0, "test");
        u.moveCaretTo(file);
      });
      ModCommandExecutor.executeInteractively(ActionContext.from(null, myFixture.getFile()), "", null, () -> command);
      VirtualFile target = myFixture.getFile().getVirtualFile().findFileByRelativePath("../a/b/c/dummy.txt");
      // An editor was created for a new file
      FileEditor openEditor = FileEditorManager.getInstance(myFixture.getProject()).getSelectedEditor(target);
      assertNotNull(openEditor);
    });
  }
}
