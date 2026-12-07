// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.compiler;

import com.intellij.compiler.options.ValidationConfiguration;
import com.intellij.openapi.compiler.CompilerMessage;
import com.intellij.openapi.compiler.options.ExcludeEntryDescription;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.jps.model.java.JavaResourceRootType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixture.shouldFail;
import static org.jetbrains.plugins.groovy.compiler.GroovyCompilerFixturesKt.groovyCompilerFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GroovyResourceCheckerTest {
  private final TestFixture<GroovyCompilerFixture> compilerFixture = groovyCompilerFixture();

  @BeforeEach
  void setUp() throws IOException {
    GroovyCompilerFixture compiler = compilerFixture.get();
    JavaCodeInsightTestFixture myFixture = compiler.getFixture();
    Module module = compiler.getModule();
    PsiTestUtil.removeAllRoots(module, ModuleRootManager.getInstance(module).getSdk());
    compiler.addGroovyLibrary(module);
    PsiTestUtil.addSourceRoot(module, myFixture.getTempDirFixture().findOrCreateDir("src"));
    PsiTestUtil.addSourceRoot(module, myFixture.getTempDirFixture().findOrCreateDir("res"), JavaResourceRootType.RESOURCE);
  }

  private List<CompilerMessage> checkResources() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    return compiler.getCompilerTester().runCompiler(n -> CheckResourcesAction.checkResources(compiler.getProject(), n, false));
  }

  @Test
  public void test_basic_errors() throws IOException {
    GroovyCompilerFixture compiler = compilerFixture.get();
    PsiFile file = compiler.getFixture().addFileToProject("res/a.groovy", "class Foo extends Bar {}");
    shouldFail(checkResources());

    compiler.setFileText(file, "class F oo {}");
    shouldFail(checkResources());

    compiler.setFileText(file, "class Foo {}");
    assertThat(checkResources()).isEmpty();
  }

  @Test
  public void test_depend_on_source_and_other_resources() throws IOException {
    GroovyCompilerFixture compiler = compilerFixture.get();
    JavaCodeInsightTestFixture myFixture = compiler.getFixture();
    Module depModule = compiler.addModule("dependent", false);
    ModuleRootModificationUtil.addDependency(compiler.getModule(), depModule);
    compiler.addGroovyLibrary(depModule);
    PsiTestUtil.addSourceRoot(depModule, myFixture.getTempDirFixture().findOrCreateDir("dependent/src"));
    PsiTestUtil.addSourceRoot(depModule, myFixture.getTempDirFixture().findOrCreateDir("dependent/res"), JavaResourceRootType.RESOURCE);

    myFixture.addFileToProject("src/a.groovy", "class SrcClass {}");
    myFixture.addFileToProject("res/b.groovy", "interface ThisResource {}");
    myFixture.addFileToProject("dependent/src/a.groovy", "interface DependentSrc {}");
    myFixture.addFileToProject("dependent/res/b.groovy", "interface DependentResource {}");
    myFixture.addFileToProject("res/a.groovy", "class Foo extends SrcClass implements ThisResource, DependentSrc, DependentResource {}");
    assertThat(checkResources()).isEmpty();
  }

  @Test
  public void test_exclude_from_validation() {
    GroovyCompilerFixture compiler = compilerFixture.get();
    checkResources();
    PsiFile file = compiler.getFixture().addFileToProject("res/a.groovy", "class Foo extends Bar {}");
    ValidationConfiguration.getExcludedEntriesConfiguration(compiler.getProject())
      .addExcludeEntryDescription(new ExcludeEntryDescription(file.getVirtualFile(), false, true, compiler.getProject()));
    assertThat(checkResources()).isEmpty();
  }

  @Test
  public void test_stop_after_errors_in_one_module() throws IOException {
    GroovyCompilerFixture compiler = compilerFixture.get();
    JavaCodeInsightTestFixture myFixture = compiler.getFixture();
    Module depModule = compiler.addModule("dependent", false);
    ModuleRootModificationUtil.addDependency(depModule, compiler.getModule());
    compiler.addGroovyLibrary(depModule);
    PsiTestUtil.addSourceRoot(depModule, myFixture.getTempDirFixture().findOrCreateDir("dependent/res"), JavaResourceRootType.RESOURCE);

    myFixture.addFileToProject("res/Util.groovy", "@groovy.transform.CompileStatic class C1 {{ println Xxx1.name }}");
    myFixture.addFileToProject("dependent/res/Usage.groovy", "@groovy.transform.CompileStatic class C2 {{ println Xxx2.name }}");

    List<CompilerMessage> messages = checkResources();
    assertTrue(ContainerUtil.exists(messages, m -> m.getMessage().contains("Xxx1")));
    assertFalse(ContainerUtil.exists(messages, m -> m.getMessage().contains("Xxx2")));
  }
}
