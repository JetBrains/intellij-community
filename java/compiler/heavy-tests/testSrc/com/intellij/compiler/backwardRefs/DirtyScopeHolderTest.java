// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.backwardRefs;

import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class DirtyScopeHolderTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture = javaModuleCodeInsightFixture(PathManager.getHomePath());
  private final Map<Module, VirtualFile> myFiles = new HashMap<>();

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFiles.put(myFixture.getModule(), myFixture.addFileToProject("Main.java", "class Main {}").getVirtualFile());
  }

  @Test
  public void testDirtyScopeContainsDirtyModulesAndTheirDependents() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var a = addModule("A");
    var exportsA = addModule("ExportsA");
    var usesExportsA = addModule("UsesExportsA");
    var usesA = addModule("UsesA");
    var usesUsesA = addModule("UsesUsesA");
    var leaf = addModule("Leaf");
    addModule("Clean");
    ModuleRootModificationUtil.addDependency(exportsA, a, DependencyScope.COMPILE, true);
    ModuleRootModificationUtil.addDependency(usesExportsA, exportsA);
    ModuleRootModificationUtil.addDependency(usesA, a);
    ModuleRootModificationUtil.addDependency(usesUsesA, usesA);

    var holder = createDirtyScopeHolder(myFixture.getProject(), myFixture.getTestRootDisposable());
    markDirty(myFixture.getProject(), holder, Set.of(a, leaf));

    assertEquals(Set.of(a, leaf), ReadAction.computeBlocking(() -> holder.getAllDirtyModules()));
    assertEquals(Set.of(a, exportsA, usesExportsA, usesA, leaf), modulesWithFileInDirtyScope(holder));
  }

  @Test
  public void testDirtyScopeOfOneDirtyModule() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var a = addModule("A");
    var usesA = addModule("UsesA");
    addModule("Other");
    ModuleRootModificationUtil.addDependency(usesA, a);

    var holder = createDirtyScopeHolder(myFixture.getProject(), myFixture.getTestRootDisposable());
    markDirty(myFixture.getProject(), holder, Set.of(a));

    assertEquals(Set.of(a, usesA), modulesWithFileInDirtyScope(holder));
  }

  @Test
  public void testDirtyScopeOfModulesWithCommonDependent() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var a = addModule("A");
    var b = addModule("B");
    var usesAAndB = addModule("UsesAAndB");
    addModule("Other");
    ModuleRootModificationUtil.addDependency(usesAAndB, a);
    ModuleRootModificationUtil.addDependency(usesAAndB, b);

    var holder = createDirtyScopeHolder(myFixture.getProject(), myFixture.getTestRootDisposable());
    markDirty(myFixture.getProject(), holder, Set.of(a, b));

    assertEquals(Set.of(a, b, usesAAndB), modulesWithFileInDirtyScope(holder));
  }

  @Test
  public void testNoDirtyModules() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    addModule("A");

    var holder = createDirtyScopeHolder(myFixture.getProject(), myFixture.getTestRootDisposable());
    markDirty(myFixture.getProject(), holder, Set.of());

    assertThat(ReadAction.computeBlocking(() -> holder.getAllDirtyModules())).isEmpty();
    assertThat(modulesWithFileInDirtyScope(holder)).isEmpty();
  }

  private @NotNull Module addModule(@NotNull String name) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var file = myFixture.addFileToProject(name + "/" + name + ".java", "class " + name + " {}").getVirtualFile();
    var module = PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), name, file.getParent());
    myFiles.put(module, file);
    return module;
  }

  private @NotNull Set<Module> modulesWithFileInDirtyScope(@NotNull DirtyScopeHolder holder) {
    var result = new HashSet<Module>();
    myFiles.forEach((module, file) -> {
      if (holder.contains(file)) result.add(module);
    });
    return result;
  }

  /**
   * Makes the holder see a finished up-to-date check that compiled every module except {@code dirtyModules}.
   */
  static void markDirty(@NotNull Project project, @NotNull DirtyScopeHolder holder, @NotNull Collection<Module> dirtyModules) {
    var allModules = List.of(ModuleManager.getInstance(project).getModules());
    var compiledModules = new ArrayList<>(allModules);
    compiledModules.removeAll(dirtyModules);
    holder.compilerActivityStarted();
    holder.upToDateCheckFinished(allModules, compiledModules);
  }

  /**
   * Creates a holder for Java files. No compiler event and no modification tracker changes the holder.
   */
  static @NotNull DirtyScopeHolder createDirtyScopeHolder(@NotNull Project project, @NotNull Disposable parentDisposable) {
    return new DirtyScopeHolder(project,
                                Set.of(JavaFileType.INSTANCE),
                                ProjectRootManager.getInstance(project).getFileIndex(),
                                parentDisposable,
                                ModificationTracker.NEVER_CHANGED,
                                (_, _) -> { });
  }
}
