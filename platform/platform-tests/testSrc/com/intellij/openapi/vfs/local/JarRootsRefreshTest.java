// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vfs.local;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.LangDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.IoTestUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNamedElement;
import com.intellij.refactoring.move.MoveHandler;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JarRootsRefreshTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @Test
  public void testJarRefreshOnRenameOrMove() throws IOException {
    Project project = projectFixture.get();
    Module module = moduleFixture.get();
    File jar = IoTestUtil.createTestJar(Files.createFile(Files.createTempDirectory(tempDirFixture.get(), "").resolve("test.jar")).toFile());
    VirtualFile vFile = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(jar);
    assertNotNull(vFile);
    WriteCommandAction.writeCommandAction(project).run(() -> PsiTestUtil.addContentRoot(module, vFile.getParent()));

    VirtualFile jarRoot = JarFileSystem.getInstance().getRootByLocal(vFile);
    assertNotNull(jarRoot);
    PsiFile file = ReadAction.computeBlocking(() -> PsiManager.getInstance(project).findFile(vFile));
    String newName = vFile.getName() + ".jar";
    rename(project, file, newName);

    assertFalse(jarRoot.isValid());

    checkMove(project, jar, vFile, file);
  }

  private static void checkMove(Project project, File jar, VirtualFile vFile, PsiFile file) {
    VirtualFile jarRoot;
    File libDir = new File(jar.getParent(), "lib");
    assertTrue(libDir.mkdir());
    VirtualFile vLibDir = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(libDir);
    IndexingTestUtil.waitUntilIndexesAreReady(project);
    assertNotNull(vLibDir);

    jarRoot = JarFileSystem.getInstance().getRootByLocal(vFile);
    assertNotNull(jarRoot);
    assertTrue(jarRoot.isValid());
    PsiDirectory directory = ReadAction.computeBlocking(() -> PsiManager.getInstance(project).findDirectory(vLibDir));
    DataContext psiDataContext = SimpleDataContext.getSimpleContext(LangDataKeys.TARGET_PSI_ELEMENT, directory);
    EdtTestUtil.runInEdtAndWait(() -> new MoveHandler().invoke(project, new PsiElement[] {file}, psiDataContext));
    assertFalse(jarRoot.isValid());

    jarRoot = JarFileSystem.getInstance().getRootByLocal(vFile);
    assertNotNull(jarRoot);
    assertTrue(jarRoot.isValid());
    rename(project, directory, "lib2");
    assertFalse(jarRoot.isValid());
  }

  private static void rename(Project project, PsiNamedElement file, String newName) {
    EdtTestUtil.runInEdtAndWait(() -> new RenameProcessor(project, file, newName, false, false).run());
  }
}
