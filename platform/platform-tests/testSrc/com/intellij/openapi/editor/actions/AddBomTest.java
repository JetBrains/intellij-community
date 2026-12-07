// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.editor.actions;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static com.intellij.openapi.editor.actions.EditorActionTestUtil.executeAction;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@TestApplication
public class AddBomTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testMustAddBomForUtf() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "abc");
    VirtualFile vFile = myFixture.getFile().getVirtualFile();
    assertEquals(StandardCharsets.UTF_8, vFile.getCharset());
    assertNull(vFile.getBOM());
    executeAction(myFixture, "AddBom");
    assertEquals(StandardCharsets.UTF_8, vFile.getCharset());
    assertArrayEquals(CharsetToolkit.UTF8_BOM, vFile.getBOM());
  }

  @Test
  public void testMustBeDisabledForAnsi() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "abc");
    VirtualFile vFile = myFixture.getFile().getVirtualFile();
    assertEquals(StandardCharsets.UTF_8, vFile.getCharset());
    assertNull(vFile.getBOM());
    vFile.setCharset(StandardCharsets.ISO_8859_1);
    assertThrows(AssertionError.class, () -> executeAction(myFixture, "AddBom"));
    assertNull(vFile.getBOM());
  }

  @Test
  public void testMustBeDisabledForAlreadyBOMed() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("x.txt", "abc");
    VirtualFile vFile = myFixture.getFile().getVirtualFile();
    assertEquals(StandardCharsets.UTF_8, vFile.getCharset());
    assertNull(vFile.getBOM());
    executeAction(myFixture, "AddBom");
    assertEquals(StandardCharsets.UTF_8, vFile.getCharset());
    assertArrayEquals(CharsetToolkit.UTF8_BOM, vFile.getBOM());

    assertThrows(AssertionError.class, () -> executeAction(myFixture, "AddBom"));
    assertArrayEquals(CharsetToolkit.UTF8_BOM, vFile.getBOM());
  }
}
