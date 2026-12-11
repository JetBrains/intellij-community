// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.intellij.images.index;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.images.util.ImageInfo;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@TestApplication
public class ImageInfoIndexTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testIndexModification() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file = myFixture.addFileToProject("image.svg", "<svg width='300' height='300' xmlns='http://www.w3.org/2000/svg'></svg>").getVirtualFile();
    ImageInfo value = getIndexValue(file);

    saveText(file, "<svg width='500' height='300' xmlns='http://www.w3.org/2000/svg'></svg>");
    assertNotEquals(value, getIndexValue(file));
    value = getIndexValue(file);

    saveText(file, "<svg width='500' height='300' xmlns='http://www.w3.org/2000/svg'><path d=\"M10 10\"/></svg>");
    assertEquals(value, getIndexValue(file));
  }

  @Test
  public void testIndexingSameImages() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = "<svg width='300' height='300' xmlns='http://www.w3.org/2000/svg'></svg>";
    VirtualFile file1 = myFixture.addFileToProject("image1.svg", text).getVirtualFile();
    VirtualFile file2 = myFixture.addFileToProject("image2.svg", text).getVirtualFile();

    assertEquals(getIndexValue(file1), getIndexValue(file2));
    assertEquals(300, getIndexValue(file1).width);
    assertEquals(300, getIndexValue(file2).width);

    saveText(file1, "<svg width='500' height='300' xmlns='http://www.w3.org/2000/svg'></svg>");
    assertEquals(500, getIndexValue(file1).width);
    assertEquals(300, getIndexValue(file2).width);
  }

  private static void saveText(@NotNull VirtualFile file, @NotNull String text) throws IOException {
    WriteAction.runAndWait(() -> VfsUtil.saveText(file, text));
  }

  private ImageInfo getIndexValue(@NotNull VirtualFile file) {
    Project project = codeInsightFixture.get().getProject();
    return ReadAction.computeBlocking(() -> ImageInfoIndex.getInfo(file, project));
  }
}