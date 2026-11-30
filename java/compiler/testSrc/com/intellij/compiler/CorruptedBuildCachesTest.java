// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.compiler;

import com.intellij.compiler.server.BuildManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

import static com.intellij.compiler.CompilerTestFixture.assertOutput;
import static com.intellij.compiler.CompilerTestFixtureKt.compilerTestFixture;
import static com.intellij.util.io.TestFileSystemItem.fs;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class CorruptedBuildCachesTest {
  private final TestFixture<CompilerTestFixture> compilerFixture = compilerTestFixture();
  private CompilerTestFixture myFixture;

  @BeforeEach
  void setUpFixture() {
    myFixture = compilerFixture.get();
  }

  @Test
  public void testTimestampsStorage() {
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    Module m = myFixture.addModule("m", a.getParent());
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));
    File systemDirectory = BuildManager.getInstance().getProjectSystemDirectory(myFixture.getProject());

    assertTrue(FileUtil.delete(new File(systemDirectory, "timestamps")));
    myFixture.changeFile(a, "class A{int b;}");
    myFixture.make(m).assertGenerated("A.class");
    myFixture.make(m).assertUpToDate();

    File file = new File(systemDirectory, "timestamps/data");
    corruptCaches(file);
    myFixture.changeFile(a, "class A{int c;}");
    myFixture.make(m).assertGenerated("A.class");
    myFixture.make(m).assertUpToDate();
  }

  @Test
  public void testSrcOutMapping() {
    final String moduleName = "m";
    final String moduleDirName = moduleName + "_" + Integer.toHexString(moduleName.hashCode());
    VirtualFile a = myFixture.createFile("src/A.java", "class A{}");
    Module m = myFixture.addModule(moduleName, a.getParent());
    myFixture.make(m);
    assertOutput(m, fs().file("A.class"));
    File systemDirectory = BuildManager.getInstance().getProjectSystemDirectory(myFixture.getProject());

    assertTrue(FileUtil.delete(new File(systemDirectory, "targets/java-production/"+moduleDirName+"/src-out")));
    myFixture.changeFile(a, "class A{int b;}");
    myFixture.make(m).assertGenerated("A.class");
    myFixture.make(m).assertUpToDate();

    myFixture.changeFile(a, "class A{int c;}");
    corruptCaches(new File(systemDirectory, "targets/java-production/"+moduleDirName+"/src-out/data"));
    myFixture.make(m).assertGenerated("A.class");

    assertOutput(m, fs().file("A.class"));
  }

  private static void corruptCaches(File file) {
    try (DataOutputStream stream = new DataOutputStream(new FileOutputStream(file.getAbsolutePath()))) {
      stream.writeInt(-1);
    }
    catch (IOException e) {
      throw new RuntimeException(e);
    }
  }
}
