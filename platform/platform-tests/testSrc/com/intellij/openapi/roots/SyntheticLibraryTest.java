// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.roots;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@TestApplication
public class SyntheticLibraryTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testEquality() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    VirtualFile file1 = myFixture.configureByText("file1.txt", "").getVirtualFile();
    VirtualFile file2 = myFixture.configureByText("file2.txt", "").getVirtualFile();
    SyntheticLibrary lib1 = SyntheticLibrary.newImmutableLibrary(Arrays.asList(file1, file2));
    SyntheticLibrary lib2 = SyntheticLibrary.newImmutableLibrary(Arrays.asList(file1, file2));
    SyntheticLibrary lib3 = SyntheticLibrary.newImmutableLibrary(Arrays.asList(file2, file1));
    assertEquals(lib1, lib2);
    assertNotEquals(lib1, lib3);
  }
}
