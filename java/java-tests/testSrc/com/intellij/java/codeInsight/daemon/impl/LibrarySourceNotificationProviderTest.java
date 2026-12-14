// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.daemon.impl;

import com.intellij.codeInsight.daemon.impl.LibrarySourcesMismatchSuppressor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.roots.FileIndexFacade;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.JarFileSystem;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.augment.PsiAugmentProvider;
import com.intellij.psi.impl.light.LightFieldBuilder;
import com.intellij.psi.impl.light.LightMethodBuilder;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.EditorNotificationProvider;
import com.intellij.util.io.Compressor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import javax.swing.JComponent;
import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class LibrarySourceNotificationProviderTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  private static final String SOURCE = """
    package lib;
    public class Foo {
    }
    """;

  private static final String SOURCE_TO_COMPILE = """
    package lib;
    public class Foo {
      public int generatedField;
      public void generatedMethod() {}
    }
    """;

  @Test
  public void testAugmentedLibrarySourceDoesNotShowMismatchNotification() throws IOException {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiAugmentProvider.EP_NAME.getPoint().registerExtension(new GeneratedMembersAugmentProvider(), myFixture.getTestRootDisposable());

    PsiJavaFile librarySource = prepareLibrarySource(SOURCE, SOURCE_TO_COMPILE);
    assertNull(collectNotificationData(librarySource));
  }

  @Test
  public void testMatchingLibrarySourceDoesNotShowNotification() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE_TO_COMPILE, SOURCE_TO_COMPILE);
    ReadAction.runBlocking(() -> assertInstanceOf(PsiCompiledElement.class, sourceFile.getClasses()[0].getOriginalElement()));
    assertNull(collectNotificationData(sourceFile));
  }

  @Test
  public void testMismatchingLibrarySourceShowsNotification() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE, SOURCE_TO_COMPILE);
    assertNotNull(collectNotificationData(sourceFile));
  }

  @Test
  public void testSuppressedLibrarySourceDoesNotShowMismatchNotification() throws IOException {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    LibrarySourcesMismatchSuppressor.EP_NAME.getPoint().registerExtension(sourceClass -> {
      assertEquals("lib.Foo", sourceClass.getQualifiedName());
      assertFalse(sourceClass instanceof PsiCompiledElement);
      return true;
    }, myFixture.getTestRootDisposable());

    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE, SOURCE_TO_COMPILE);
    assertNull(collectNotificationData(sourceFile));
  }

  @Test
  public void testAndroidSdkLibrarySourceDoesNotShowMismatchNotification() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE, SOURCE_TO_COMPILE, "platforms/android-30/android.jar");
    assertNull(collectNotificationData(sourceFile));
  }

  @Test
  public void testMismatchingLibrarySourceInOtherJarShowsNotification() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE, SOURCE_TO_COMPILE, "platforms/android-30/other.jar");
    assertNotNull(collectNotificationData(sourceFile));
  }

  private static final String SOURCE_WITH_INHERITED_NESTED_INTERFACE = """
  package lib;
  public class Foo extends Base {
    public Foo.Inner instanceVariable;
    public void take(Foo.Inner inner) {}
  }
  class Base {
    public interface Inner {}
  }
  """;

  @Test
  public void testNestedClassReferencedThroughSubclassDoesNotShowMismatchNotification() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SOURCE_WITH_INHERITED_NESTED_INTERFACE, SOURCE_WITH_INHERITED_NESTED_INTERFACE);
    ReadAction.runBlocking(() -> assertInstanceOf(PsiCompiledElement.class, sourceFile.getClasses()[0].getOriginalElement()));
    assertNull(collectNotificationData(sourceFile));
  }

  private static final String TWO_DIFFERENT_INTERFACES = """
  package lib;
  class Foo {
    public interface Inner {}
  }
  class Bar {
    public interface Inner {}
  }
  """;

  private static final String SAME_INTERFACE_THROUGH_INHERITANCE = """
  package lib;
  class Foo {
    public interface Inner {}
  }
  class Bar extends Foo {}
  """;


  private static final String TO_COMPILE_WITH_FOO_INNER = """
  class Main { public void take(Foo.Inner inner){} }
  """;

  private static final String SOURCE_WITH_BAR_INNER = """
  class Main { public void take(Bar.Inner inner){} }
  """;

  @Test
  public void differntClassReferencesAreRecognized() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(TWO_DIFFERENT_INTERFACES + SOURCE_WITH_BAR_INNER,
                                                  TWO_DIFFERENT_INTERFACES + TO_COMPILE_WITH_FOO_INNER);
    ReadAction.runBlocking(() -> assertInstanceOf(PsiCompiledElement.class, sourceFile.getClasses()[0].getOriginalElement()));
    assertNotNull(collectNotificationData(sourceFile));
  }

  @Test
  public void sameClassesThroughInheritanceAreAccepted() throws IOException {
    PsiJavaFile sourceFile = prepareLibrarySource(SAME_INTERFACE_THROUGH_INHERITANCE + SOURCE_WITH_BAR_INNER,
                                                  SAME_INTERFACE_THROUGH_INHERITANCE + TO_COMPILE_WITH_FOO_INNER);
    ReadAction.runBlocking(() -> assertInstanceOf(PsiCompiledElement.class, sourceFile.getClasses()[0].getOriginalElement()));
    assertNull(collectNotificationData(sourceFile));
  }

  private PsiJavaFile prepareLibrarySource(String source, String sourceToCompile) throws IOException {
    return prepareLibrarySource(source, sourceToCompile, null);
  }

  /**
   * Prepares a library source file in a temporary directory, compiles it, and adds it to the project as a library.
   *
   * @param source          the content of the source file to be added to the library.
   * @param sourceToCompile the content of the source file to be compiled and added as class files to the library.
   * @param jarRelativePath the path of the jar that holds the class files, relative to the library root,
   *                        or {@code null} to use the directory of the class files as the class root.
   * @return the prepared {@code PsiJavaFile} instance representing the library source.
   * @throws IOException if an error occurs during file creation or writing.
   */
  private PsiJavaFile prepareLibrarySource(String source, String sourceToCompile, @Nullable String jarRelativePath) throws IOException {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String libraryName = myFixture.getTestName(true);
    File libraryRoot = FileUtil.createTempDirectory(libraryName, null);
    Disposer.register(myFixture.getTestRootDisposable(), () -> FileUtil.delete(libraryRoot));

    File classesPath = new File(libraryRoot, "classes");
    File sourcesPath = new File(libraryRoot, "sources");
    File compilationSourcePath = new File(libraryRoot, "compiler/lib/Foo.java");
    File librarySourcePath = new File(sourcesPath, "lib/Foo.java");

    FileUtil.createDirectory(classesPath);
    FileUtil.createParentDirs(compilationSourcePath);
    FileUtil.writeToFile(compilationSourcePath, sourceToCompile);
    FileUtil.createParentDirs(librarySourcePath);
    FileUtil.writeToFile(librarySourcePath, source);

    IdeaTestUtil.compileFile(compilationSourcePath, classesPath);

    VirtualFile classesRoot = jarRelativePath == null
                              ? refreshAndFind(classesPath)
                              : packIntoJar(classesPath, new File(libraryRoot, jarRelativePath));
    VirtualFile sourcesDir = refreshAndFind(sourcesPath);
    VirtualFile librarySourceFile = refreshAndFind(librarySourcePath);
    PsiTestUtil.addProjectLibrary(myFixture.getModule(), libraryName, List.of(classesRoot), List.of(sourcesDir));
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());

    PsiJavaFile librarySource = ReadAction.computeBlocking(() -> (PsiJavaFile)PsiManager.getInstance(myFixture.getProject()).findFile(librarySourceFile));
    assertNotNull(librarySource);
    assertTrue(FileIndexFacade.getInstance(myFixture.getProject()).isInLibrarySource(librarySource.getVirtualFile()));
    return librarySource;
  }

  private static VirtualFile packIntoJar(File classesPath, File jarPath) throws IOException {
    FileUtil.createParentDirs(jarPath);
    try (Compressor.Zip jar = new Compressor.Zip(jarPath.toPath())) {
      jar.addDirectory(classesPath.toPath());
    }

    VirtualFile jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(refreshAndFind(jarPath));
    assertNotNull(jarRoot, jarPath.getPath());
    return jarRoot;
  }

  private static VirtualFile refreshAndFind(File path) {
    VirtualFile file = StandardFileSystems.local().refreshAndFindFileByPath(path.getAbsolutePath());
    assertNotNull(file, path.getPath());
    return file;
  }

  private static Function<? super FileEditor, ? extends JComponent> collectNotificationData(PsiJavaFile librarySource) {
    return ReadAction.computeBlocking(() -> createLibrarySourceNotificationProvider().collectNotificationData(librarySource.getProject(), librarySource.getVirtualFile()));
  }

  private static final class GeneratedMembersAugmentProvider extends PsiAugmentProvider {
    @Override
    protected <Psi extends PsiElement> @NotNull List<Psi> getAugments(@NotNull PsiElement element,
                                                                      @NotNull Class<Psi> type,
                                                                      @Nullable String nameHint) {
      if (!(element instanceof PsiClass psiClass) || element instanceof PsiCompiledElement ||
          !Objects.equals("lib.Foo", psiClass.getQualifiedName()) || !(psiClass.getContainingFile() instanceof PsiJavaFile)) {
        return Collections.emptyList();
      }

      if (type == PsiField.class) {
        var field = new LightFieldBuilder(psiClass.getManager(), "generatedField", PsiTypes.intType()).setContainingClass(psiClass);
        return List.of(type.cast(field));
      }

      if (type == PsiMethod.class) {
        LightMethodBuilder method = new LightMethodBuilder(psiClass.getManager(), "generatedMethod");
        method.setMethodReturnType(PsiTypes.voidType());
        method.setContainingClass(psiClass);
        return List.of(type.cast(method));
      }

      return Collections.emptyList();
    }
  }

  private static EditorNotificationProvider createLibrarySourceNotificationProvider() {
    try {
      String providerFqn = "com.intellij.codeInsight.daemon.impl.LibrarySourceNotificationProvider";
      return (EditorNotificationProvider)Class.forName(providerFqn)
        .getDeclaredConstructor().newInstance();
    }
    catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }
}
