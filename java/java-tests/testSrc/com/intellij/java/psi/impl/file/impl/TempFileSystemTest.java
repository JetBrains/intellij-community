/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.java.psi.impl.file.impl;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The source root of the module is a directory of the {@code temp://} file system, as the source root of a JUnit 3 light test is.
 */
@TestApplication
public class TempFileSystemTest {
  private static final TestFixture<Project> projectFixture = projectFixture();
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);

  private VirtualFile tempSourceRoot;

  @BeforeEach
  public void setUp() throws IOException {
    VirtualFile fsRoot = VirtualFileManager.getInstance().findFileByUrl("temp:///");
    assertNotNull(fsRoot);
    tempSourceRoot = WriteAction.computeAndWait(() -> fsRoot.createChildDirectory(this, "TempFileSystemTest"));
    PsiTestUtil.addSourceContentToRoots(moduleFixture.get(), tempSourceRoot);
  }

  @AfterEach
  public void tearDown() throws IOException {
    if (tempSourceRoot != null) {
      WriteAction.runAndWait(() -> tempSourceRoot.delete(this));
    }
  }

  @Test
  public void testMove() throws IOException {
    Project project = projectFixture.get();
    ProjectRootManager rootManager = ProjectRootManager.getInstance(project);
    VirtualFile sourceRoot = rootManager.getContentSourceRoots()[0];
    PsiManager psiManager = PsiManager.getInstance(project);
    PsiDirectory psiSourceRoot = ReadAction.computeBlocking(() -> psiManager.findDirectory(sourceRoot));
    PsiFile psiFile = WriteAction.computeAndWait(() -> psiSourceRoot.createFile("TestDocument.xml"));
    PsiDirectory subdirectory = WriteAction.computeAndWait(() -> psiSourceRoot.createSubdirectory("com"));
    VirtualFile vFile = psiFile.getVirtualFile();
    WriteCommandAction.writeCommandAction(null).run(() -> vFile.move(vFile, subdirectory.getVirtualFile()));
    assertTrue(ReadAction.computeBlocking(() -> psiFile.isValid()));
    WriteAction.runAndWait(() -> psiFile.delete());

    assertFalse(ReadAction.computeBlocking(() -> psiFile.isValid()));
  }
}
