// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.ui;

import com.intellij.compiler.CompilerConfiguration;
import com.intellij.compiler.artifacts.ArtifactsTestFixture;
import com.intellij.compiler.artifacts.ArtifactsTestUtil;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.DependencyScope;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.packaging.artifacts.Artifact;
import com.intellij.packaging.artifacts.ArtifactTemplate;
import com.intellij.packaging.elements.CompositePackagingElement;
import com.intellij.packaging.impl.artifacts.JarArtifactType;
import com.intellij.packaging.impl.artifacts.JarFromModulesTemplate;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.compiler.artifacts.ArtifactsTestFixture.addModuleDependency;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.getFastUtilJar;
import static com.intellij.compiler.artifacts.ArtifactsTestFixture.getLocalJarPath;
import static com.intellij.compiler.artifacts.ArtifactsTestFixtureKt.artifactsTestFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class JarFromModulesTemplateTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<ArtifactsTestFixture> artifactsFixture = artifactsTestFixture(projectFixture);
  private ArtifactsTestFixture myFixture;
  private Artifact myArtifact;

  @BeforeEach
  void setUp() {
    myFixture = artifactsFixture.get();
    CompilerConfiguration.getInstance(myFixture.getProject()).addResourceFilePattern("?*.MF");
  }

  @Test
  public void testSimpleModule() {
    final Module a = addModuleWithSourceRoot("a");
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a");
  }

  private Module addModuleWithSourceRoot(final String name) {
    return myFixture.addModule(name, myFixture.createDir("src-" + name));
  }

  @Test
  public void testSimpleModuleWithMainClass() {
    final VirtualFile file = myFixture.createFile("src/A.java");
    final Module a = myFixture.addModule("a", file.getParent());
    createFromTemplate(a, "A", file.getParent().getPath(), true);

    assertLayout("a.jar\n" +
                 " module:a");
    assertManifest("A", null);
  }

  @Test
  public void testSimpleModuleWithExternalManifest() {
    final VirtualFile file = myFixture.createFile("src/A.java");
    final VirtualFile baseDir = file.getParent().getParent();
    final Module a = myFixture.addModule("a", file.getParent());
    createFromTemplate(a, "A", baseDir.getPath(), true);

    assertLayout("a.jar\n" +
                 " META-INF/\n" +
                 "  file:" + baseDir.getPath() + "/META-INF/MANIFEST.MF\n" +
                 " module:a");
    assertManifest("A", null);

  }

  @Test
  public void testModuleWithLibraryJar() {
    final Module module = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(module, "jdom", getFastUtilJar());
    createFromTemplate(module, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a\n" +
                 " extracted:" + getLocalJarPath(getFastUtilJar()) + "!/");
  }

  @Test
  public void testModuleWithLibraryJarWithManifest() {
    final VirtualFile file = myFixture.createFile("src/A.java");
    final Module module = myFixture.addModule("a", file.getParent());
    VirtualFile jDomJar = getFastUtilJar();
    myFixture.addProjectLibrary(module, "jdom", jDomJar);
    createFromTemplate(module, null, file.getParent().getPath(), false);
    assertLayout("""
                   <root>
                    a.jar
                     module:a
                    lib:jdom(project)""");
    assertManifest(null, jDomJar.getName());
  }

  @Test
  public void testSkipTestLibrary() {
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "jdom", DependencyScope.TEST, getFastUtilJar());
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a");
  }

  @Test
  public void testSkipProvidedLibrary() {
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "jdom", DependencyScope.PROVIDED, getFastUtilJar());
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a");
  }

  @Test
  public void testIncludeTests() {
    final Module a = addModuleWithSourceRoot("a");
    PsiTestUtil.addSourceRoot(a, myFixture.createDir("testSrc-a"), true);
    myFixture.addProjectLibrary(a, "jdom", DependencyScope.TEST, getFastUtilJar());
    createFromTemplate(a, null, null, true, true);
    assertLayout("a.jar\n" +
                 " module:a\n" +
                 " module-tests:a\n" +
                 " extracted:" + getLocalJarPath(getFastUtilJar()) + "!/");
  }

  @Test
  public void testDoNotIncludeTestsForModuleWithoutTestSources() {
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "jdom", DependencyScope.TEST, getFastUtilJar());
    createFromTemplate(a, null, null, true, true);
    assertLayout("a.jar\n" +
                 " module:a\n" +
                 " extracted:" + getLocalJarPath(getFastUtilJar()) + "!/");
  }

  @Test
  public void testTwoIndependentModules() {
    final Module a = addModuleWithSourceRoot("a");
    addModuleWithSourceRoot("b");
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a");
  }

  @Test
  public void testJarForProject() {
    addModuleWithSourceRoot("a");
    addModuleWithSourceRoot("b");
    createFromTemplate(null, null, null, true);
    assertLayout(myFixture.getProject().getName() + ".jar\n" +
                 " module:a\n" +
                 " module:b");
  }

  @Test
  public void testDependentModule() {
    final Module a = addModuleWithSourceRoot("a");
    final Module b = addModuleWithSourceRoot("b");
    addModuleDependency(a, b);
    createFromTemplate(a, null, null, true);
    assertLayout("""
                   a.jar
                    module:a
                    module:b""");
  }

  @Test
  public void testDependentModuleWithLibrary() {
    final Module a = addModuleWithSourceRoot("a");
    final Module b = addModuleWithSourceRoot("b");
    addModuleDependency(a, b);
    myFixture.addProjectLibrary(b, "jdom", getFastUtilJar());
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a\n" +
                 " module:b\n" +
                 " extracted:" + getLocalJarPath(getFastUtilJar()) + "!/");
  }

  @Test
  public void testExtractedLibraryWithDirectories() {
    final VirtualFile dir = myFixture.createDir("lib");
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "dir", dir);
    createFromTemplate(a, null, null, true);
    assertLayout("""
                   a.jar
                    module:a
                    lib:dir(project)""");
  }

  @Test
  public void testCopiedLibraryWithDirectories() {
    final VirtualFile dir = myFixture.createDir("lib");
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "dir", dir);
    final String basePath = myFixture.getProject().getBasePath();
    createFromTemplate(a, null, basePath, false);
    assertLayout("<root>\n" +
                 " a.jar\n" +
                 "  META-INF/\n" +
                 "   file:" + basePath + "/META-INF/MANIFEST.MF\n" +
                 "  module:a\n" +
                 "  dir:" + dir.getPath());
  }

  @Test
  public void testExtractedLibraryWithJarsAndDirs() {
    final VirtualFile dir = myFixture.createDir("lib");
    final Module a = addModuleWithSourceRoot("a");
    myFixture.addProjectLibrary(a, "dir", dir, getFastUtilJar());
    createFromTemplate(a, null, null, true);
    assertLayout("a.jar\n" +
                 " module:a\n" +
                 " dir:" + dir.getPath() + "\n" +
                 " extracted:" + getLocalJarPath(getFastUtilJar()) + "!/");
  }

  @Test
  public void testCopiedLibraryWithJarsAndDirs() {
    final VirtualFile dir = myFixture.createDir("lib");
    final Module a = addModuleWithSourceRoot("a");
    VirtualFile jDomJar = getFastUtilJar();
    myFixture.addProjectLibrary(a, "dir", dir, jDomJar);
    final String basePath = myFixture.getProject().getBasePath();
    createFromTemplate(a, null, basePath, false);
    assertLayout("<root>\n" +
                 " a.jar\n" +
                 "  META-INF/\n" +
                 "   file:" + basePath + "/META-INF/MANIFEST.MF\n" +
                 "  module:a\n" +
                 "  dir:" + dir.getPath() + "\n" +
                 " file:" + getLocalJarPath(jDomJar));
    assertManifest(null, jDomJar.getName());
  }

  private void assertManifest(final @Nullable String mainClass, final @Nullable String classpath) {
    if (myArtifact.getArtifactType() instanceof JarArtifactType) {
      ArtifactsTestUtil.assertManifest(myArtifact, myFixture.getContext(), mainClass, classpath);
    }
    else {
      final CompositePackagingElement<?> archive = (CompositePackagingElement<?>)myArtifact.getRootElement().getChildren().get(0);
      ArtifactsTestUtil.assertManifest(archive, myFixture.getContext(), myArtifact.getArtifactType(), mainClass, classpath);
    }
  }

  private void assertLayout(final String expected) {
    ArtifactsTestFixture.assertLayout(myArtifact, expected);
  }

  private void createFromTemplate(final @Nullable Module module, final @Nullable String mainClassName, final @Nullable String directoryForManifest,
                                  final boolean extractLibrariesToJar) {
    createFromTemplate(module, mainClassName, directoryForManifest, extractLibrariesToJar, false);
  }

  private void createFromTemplate(final Module module, final @Nullable String mainClassName, final @Nullable String directoryForManifest,
                                  final boolean extractLibrariesToJar, final boolean includeTests) {
    final JarFromModulesTemplate template = new JarFromModulesTemplate(myFixture.getContext());
    final Module[] modules = module != null ? new Module[]{module} : ModuleManager.getInstance(myFixture.getProject()).getModules();
    final ArtifactTemplate.NewArtifactConfiguration configuration = EdtTestUtil.runInEdtAndGet(
      () -> template.doCreateArtifact(modules, mainClassName, directoryForManifest, extractLibrariesToJar, includeTests));
    assertNotNull(configuration);
    myArtifact = myFixture.addArtifact(configuration.getArtifactName(), configuration.getArtifactType(), configuration.getRootElement());
  }
}
