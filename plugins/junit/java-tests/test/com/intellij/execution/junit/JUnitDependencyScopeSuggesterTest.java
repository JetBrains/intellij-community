// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ex.JavaSdkUtil;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.LibraryOrderEntry;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.impl.OrderEntryUtil;
import com.intellij.openapi.roots.libraries.Library;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

@TestApplication
public class JUnitDependencyScopeSuggesterTest {
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private static final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);

  @BeforeAll
  static void addLibraries() {
    Module module = moduleFixture.get();
    //addModuleLibrary(module, "junit3", JavaSdkUtil.getJunit3JarPath());
    addModuleLibrary(module, "junit4", ArrayUtilRt.toStringArray(JavaSdkUtil.getJUnit4JarPaths()));
    addModuleLibrary(module, "ideaRt", JavaSdkUtil.getIdeaRtJarPath());
    addModuleLibrary(module, "empty");
  }

  public void _testJunit3() {
    assertSame(DependencyScope.TEST, getScope("junit3"));
  }

  @Test
  public void testJunit4() {
    assertSame(DependencyScope.TEST, getScope("junit4"));
  }

  @Test
  public void testOrdinaryLibrary() {
    assertNull(getScope("ideaRt"));
  }

  @Test
  public void testEmptyLibrary() {
    assertNull(getScope("empty"));
  }

  private static DependencyScope getScope(String name) {
    LibraryOrderEntry entry = OrderEntryUtil.findLibraryOrderEntry(ModuleRootManager.getInstance(moduleFixture.get()), name);
    assertNotNull(entry);
    Library library = entry.getLibrary();
    assertNotNull(library);
    return new JUnitDependencyScopeSuggester().getDefaultDependencyScope(library);
  }

  /**
   * Adds a module library with the class roots of {@code classPath}, as {@code JavaModuleFixtureBuilder.addLibrary} does.
   * A jar file becomes the root of its jar file system.
   */
  private static void addModuleLibrary(Module module, String name, String... classPath) {
    List<String> urls = new ArrayList<>();
    for (String path : classPath) {
      VirtualFile root = StandardFileSystems.local().refreshAndFindFileByPath(path);
      if (root != null && !root.isDirectory()) {
        VirtualFile jar = JarFileSystem.getInstance().refreshAndFindFileByPath(path + "!/");
        if (jar != null) {
          root = jar;
        }
      }
      if (root != null) {
        urls.add(root.getUrl());
      }
    }
    ModuleRootModificationUtil.addModuleLibrary(module, name, urls, List.of());
  }
}