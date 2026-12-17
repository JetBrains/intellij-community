// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang.inject.java;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.psi.PsiJavaFile;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class InjectionCacheMultiModuleTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture("");

  @Test
  public void testFindsUsagesOfSeparateLibrariesInSeparateModules() throws IOException {
    var fixture = codeInsightFixture.get();
    var project = fixture.getProject();
    var modules = new ArrayList<Module>();
    try {
      for (var name : new String[]{"first", "second"}) {
        var root = fixture.getTempDirFixture().findOrCreateDir(name);
        var module = PsiTestUtil.addModule(project, ModuleType.get(fixture.getModule()), name, root);
        modules.add(module);
        ModuleRootModificationUtil.setModuleSdk(module, ModuleRootManager.getInstance(fixture.getModule()).getSdk());
        PsiTestUtil.addLibrary(module, createAnnotationJar(fixture, name).toString());
      }
      var firstFile = (PsiJavaFile)fixture.addFileToProject("first/First.java", """
        class First {
          void firstLibraryConsumer(@org.intellij.lang.annotations.Language("JAVA") String text) {}
        }
        """);
      var secondFile = (PsiJavaFile)fixture.addFileToProject("second/Second.java", """
        class Second {
          void secondLibraryConsumer(@org.intellij.lang.annotations.Language("JAVA") String text) {}
        }
        """);
      IndexingTestUtil.waitUntilIndexesAreReady(project);
      ReadAction.run(() -> {
        var firstAnnotation = firstFile.getClasses()[0].getMethods()[0].getParameterList().getParameters()[0]
          .getAnnotation("org.intellij.lang.annotations.Language").resolveAnnotationType();
        var secondAnnotation = secondFile.getClasses()[0].getMethods()[0].getParameterList().getParameters()[0]
          .getAnnotation("org.intellij.lang.annotations.Language").resolveAnnotationType();
        assertNotNull(firstAnnotation);
        assertNotNull(secondAnnotation);
        assertNotEquals(firstAnnotation.getContainingFile().getVirtualFile(), secondAnnotation.getContainingFile().getVirtualFile());

        var names = new InjectionCache(project).getAnnoIndex();
        assertTrue(names.containsAll(Set.of("firstLibraryConsumer", "secondLibraryConsumer")), names.toString());
      });
    }
    finally {
      WriteCommandAction.runWriteCommandAction(project, () -> {
        for (var module : modules.reversed()) ModuleManager.getInstance(project).disposeModule(module);
      });
    }
  }

  private static Path createAnnotationJar(JavaCodeInsightTestFixture fixture, String name) throws IOException {
    var path = fixture.getTempDirFixture().findOrCreateDir("libraries").toNioPath().resolve(name + ".jar");
    var classPath = "org/intellij/lang/annotations/Language.class";
    try (var source = InjectionCacheMultiModuleTest.class.getResourceAsStream("/" + classPath);
         var output = new JarOutputStream(Files.newOutputStream(path))) {
      assertNotNull(source);
      output.putNextEntry(new JarEntry(classPath));
      source.transferTo(output);
    }
    assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
    return path;
  }
}
