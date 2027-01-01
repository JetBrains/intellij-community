// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JavaCoverageEngineTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void getQualifiedNamesIncludesNestedClassJvmNames() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var file = myFixture.addFileToProject("src/org/demo/Foo.java", """
      package org.demo;

      class Foo {
        static class Nested {
          class Deep {}
        }
      }

      class Bar {}
      """);

    assertEquals(Set.of("org.demo.Foo", "org.demo.Foo$Nested", "org.demo.Foo$Nested$Deep", "org.demo.Bar"),
                 new JavaCoverageEngine().getQualifiedNames(file));
  }

  @Test
  public void coverageEditorHighlightingApplicableToFileInSourceRoot() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass psiClass = myFixture.addClass("package org.demo; public class Foo {}");
    PsiFile file = ReadAction.computeBlocking(psiClass::getContainingFile);

    assertTrue(new JavaCoverageEngine().coverageEditorHighlightingApplicableTo(file));
  }

  @Test
  public void coverageEditorHighlightingNotApplicableToFileOutsideSourceRoots() throws IOException {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    Project project = myFixture.getProject();
    Module module = myFixture.getModule();
    VirtualFile sourceRoot = ReadAction.computeBlocking(() -> ModuleRootManager.getInstance(module).getSourceRoots()[0]);
    // A content root without source roots, like the directory of a Gradle build script.
    VirtualFile contentRoot = WriteAction.computeAndWait(() -> sourceRoot.getParent().createChildDirectory(this, "gradleModule"));
    try {
      VirtualFile buildScript = WriteAction.computeAndWait(() -> {
        VirtualFile file = contentRoot.createChildData(this, "Build.java");
        file.setBinaryContent("class Build {}".getBytes(StandardCharsets.UTF_8));
        return file;
      });
      ModuleRootModificationUtil.updateModel(module, model -> model.addContentEntry(contentRoot));
      try {
        PsiFile file = ReadAction.computeBlocking(() -> PsiManager.getInstance(project).findFile(buildScript));
        assertInstanceOf(PsiClassOwner.class, file, "precondition: the file is a PsiClassOwner");
        assertSame(module, ReadAction.computeBlocking(() -> ModuleUtilCore.findModuleForPsiElement(file)),
                   "precondition: the file belongs to the module");

        assertFalse(new JavaCoverageEngine().coverageEditorHighlightingApplicableTo(file));
      }
      finally {
        ModuleRootModificationUtil.updateModel(module, model -> {
          for (ContentEntry entry : model.getContentEntries()) {
            if (contentRoot.equals(entry.getFile())) model.removeContentEntry(entry);
          }
        });
      }
    }
    finally {
      WriteAction.runAndWait(() -> contentRoot.delete(this));
    }
  }

  @Test
  public void collectSrcLinesForUntouchedFileReadsClassFromArchiveEntry() throws IOException {
    assertArchiveEntryReadsClass("!/com/intellij/coverage/JavaCoverageEngineTest.class");
  }

  @Test
  public void collectSrcLinesForUntouchedFileReadsClassFromWindowsArchiveEntry() throws IOException {
    assertArchiveEntryReadsClass("!\\com\\intellij\\coverage\\JavaCoverageEngineTest.class");
  }

  private void assertArchiveEntryReadsClass(String archiveEntrySuffix) throws IOException {
    byte[] content = loadTestClassContent();
    Path classFile = Files.createTempFile("coverage-output", ".class");
    Path tempDir = Files.createTempDirectory("coverage-output");
    Path archiveDir = tempDir.resolve("coverage-output!");
    Path archiveRoot = archiveDir.resolve("coverage-output.jar");
    try {
      Files.createDirectory(archiveDir);
      Files.write(classFile, content);
      try (ZipOutputStream outputStream = new ZipOutputStream(Files.newOutputStream(archiveRoot))) {
        outputStream.putNextEntry(new ZipEntry("com/intellij/coverage/JavaCoverageEngineTest.class"));
        outputStream.write(content);
        outputStream.closeEntry();
      }

      Path archiveEntry = Path.of(archiveRoot + archiveEntrySuffix);
      Path missingArchiveEntry = Path.of(archiveRoot + "!/missing.class");

      for (JavaCoverageRunner runner : List.of(new IDEACoverageRunner(), new JaCoCoCoverageRunner())) {
        JavaCoverageEngine engine = new JavaCoverageEngine();
        CoverageSuitesBundle suite = createSuite(engine, runner);
        List<Integer> expectedLines = engine.collectSrcLinesForUntouchedFile(classFile, suite);
        assertNotNull(expectedLines);
        assertFalse(expectedLines.isEmpty(), runner.getPresentableName());
        assertEquals(expectedLines, engine.collectSrcLinesForUntouchedFile(archiveEntry, suite), runner.getPresentableName());
        assertEquals(List.of(),
                     engine.collectSrcLinesForUntouchedFile(missingArchiveEntry, suite),
                     runner.getPresentableName());
      }
    }
    finally {
      Files.deleteIfExists(classFile);
      Files.deleteIfExists(archiveRoot);
      Files.deleteIfExists(archiveDir);
      Files.deleteIfExists(tempDir);
    }
  }

  private CoverageSuitesBundle createSuite(JavaCoverageEngine engine, JavaCoverageRunner runner) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    JavaCoverageSuite javaSuite = new JavaCoverageSuite(engine) {
      @Override
      public CoverageRunner getRunner() {
        return runner;
      }
    };
    javaSuite.setProject(myFixture.getProject());
    return new CoverageSuitesBundle(javaSuite);
  }

  private static byte[] loadTestClassContent() throws IOException {
    try (var stream = Objects.requireNonNull(JavaCoverageEngineTest.class.getResourceAsStream("JavaCoverageEngineTest.class"))) {
      return stream.readAllBytes();
    }
  }
}
