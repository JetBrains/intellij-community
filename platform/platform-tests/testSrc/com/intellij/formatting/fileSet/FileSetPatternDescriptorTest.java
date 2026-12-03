// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.formatting.fileSet;

import com.intellij.application.options.codeStyle.excludedFiles.GlobPatternDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.formatting.FileSetTestUtil.createFile;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FileSetPatternDescriptorTest {
  private final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testSimpleFileMask() {
    Project project = projectFixture.get();
    GlobPatternDescriptor entry = new GlobPatternDescriptor("*.java");
    assertTrue(entry.matches(createFile(project, "src/test.java")));
    assertFalse(entry.matches(createFile(project, "src/test.txt")));
    assertTrue(entry.matches(createFile(project, "file3.java")));
  }

  @Test
  public void testFileMaskWithDir() {
    Project project = projectFixture.get();
    GlobPatternDescriptor entry = new GlobPatternDescriptor("/src/*.java");
    assertTrue(entry.matches(createFile(project, "src/test.java")));
    assertFalse(entry.matches(createFile(project, "src/test.txt")));
    assertFalse(entry.matches(createFile(project, "file3.java")));
  }

  @Test
  public void testExtendedDirSpec() {
    Project project = projectFixture.get();
    GlobPatternDescriptor entry = new GlobPatternDescriptor("/src/**/test/*.java");
    // Fails, why??? assertTrue(entry.matches(createFile("src/test/file1.java")));
    assertTrue(entry.matches(createFile(project, "src/dir1/test/file1.java")));
    assertTrue(entry.matches(createFile(project, "src/dir1/dir2/test/file1.java")));
    assertFalse(entry.matches(createFile(project, "src/dir1/dir2/test/dir3/file1.java")));
    GlobPatternDescriptor entry2 = new GlobPatternDescriptor("/src/**/test/**/*.java");
    // Fails, why??? assertTrue(entry2.matches(createFile("src/test/a/file1.java")));
    assertTrue(entry2.matches(createFile(project, "src/b/test/a/file1.java")));
  }

  @Test
  public void testAnyCharMarks() {
    Project project = projectFixture.get();
    GlobPatternDescriptor entry = new GlobPatternDescriptor("/test-??/**/test?.java");
    assertFalse(entry.matches(createFile(project, "test-1/test2.java")));
    // Fails, why??? assertTrue(entry.matches(createFile("test-12/test3.java")));
    assertTrue(entry.matches(createFile(project, "test-12/test/testa.java")));
  }


  @Test
  public void testRelativeDirTest() {
    Project project = projectFixture.get();
    GlobPatternDescriptor entry = new GlobPatternDescriptor("test/*.java");
    assertTrue(entry.matches(createFile(project, "src/test/file1.java")));
    assertTrue(entry.matches(createFile(project, "test/file2.java")));
    assertTrue(entry.matches(createFile(project, "a/b/c/d/test/file3.java")));
  }



}
