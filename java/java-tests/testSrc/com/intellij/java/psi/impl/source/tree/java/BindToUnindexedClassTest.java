// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.impl.source.tree.java;

import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.impl.source.PostprocessReformattingAspect;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Binds a reference to a class which the index does not know: a class which a {@link ModCommand} creates in a copy of a directory, or a
 * class of a file without a directory.
 */
@TestApplication
public class BindToUnindexedClassTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testClassInAnotherPackage() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package b; public class Existing {}");
    configure("""
                package a;

                class Test {
                  Foo foo;
                }
                """);
    bindToNewClass("b");
    myFixture.checkResult("""
                            package a;

                            import b.Foo;

                            class Test {
                              Foo foo;
                            }
                            """);
    assertNotNull(ReadAction.computeBlocking(
      () -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("b.Foo", GlobalSearchScope.projectScope(myFixture.getProject()))));
  }

  @Test
  public void testClassInSamePackage() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String text = """
      package a;

      class Test {
        Foo foo;
      }
      """;
    configure(text);
    bindToNewClass("a");
    myFixture.checkResult(text);
    assertNotNull(ReadAction.computeBlocking(
      () -> JavaPsiFacade.getInstance(myFixture.getProject()).findClass("a.Foo", GlobalSearchScope.projectScope(myFixture.getProject()))));
  }

  /** A ModPlan copy of a class is in a non-physical copy of its file, which has no directory. */
  @Test
  public void testClassOfAFileWithoutADirectory() {
    String text = ReadAction.computeBlocking(() -> {
      PsiJavaFile file = fileWithoutDirectory("""
                                                package a;

                                                class Test {
                                                  b.Existing foo;
                                                }
                                                """);
      PsiClass aClass = fileWithoutDirectory("package c; public class Foo {}").getClasses()[0];
      // The file is not physical, so its edits are formatted on demand, as in a ModPlan copy.
      PostprocessReformattingAspect formattingAspect = PostprocessReformattingAspect.getInstance(file.getProject());
      formattingAspect.forcePostprocessFormatInside(
        file, () -> formattingAspect.postponeFormattingInside(() -> {
          fieldTypeReference(file).bindToElement(aClass);
        }));
      return file.getText();
    });
    assertEquals("""
                   package a;

                   import c.Foo;

                   class Test {
                     Foo foo;
                   }
                   """, text);
  }

  @Test
  public void testClassOfTheSameFile() {
    String text = ReadAction.computeBlocking(() -> {
      PsiJavaFile file = fileWithoutDirectory("""
                                                package a;

                                                class Test {
                                                  b.Existing foo;
                                                }
                                                class Bar {}
                                                """);
      fieldTypeReference(file).bindToElement(file.getClasses()[1]);
      return file.getText();
    });
    assertEquals("""
                   package a;

                   class Test {
                     Bar foo;
                   }
                   class Bar {}
                   """, text);
  }

  @Test
  public void testImportKeepsTheQualifiedName() {
    String text = ReadAction.computeBlocking(() -> {
      PsiJavaFile file = fileWithoutDirectory("""
                                                package a;

                                                import b.Existing;

                                                class Test {
                                                  Existing foo;
                                                }
                                                """);
      PsiJavaCodeReferenceElement importReference =
        Objects.requireNonNull(Objects.requireNonNull(file.getImportList()).getImportStatements()[0].getImportReference());
      importReference.bindToElement(fileWithoutDirectory("package c; public class Foo {}").getClasses()[0]);
      return file.getText();
    });
    assertEquals("""
                   package a;

                   import c.Foo;

                   class Test {
                     Existing foo;
                   }
                   """, text);
  }

  /** An imported class of the same name hides the class, so the reference keeps the qualified name, and no import is added. */
  @Test
  public void testClassHiddenByAnImportKeepsTheQualifiedName() {
    codeInsightFixture.get().addClass("package b; public class Foo {}");
    assertEquals("""
                   package a;

                   import b.Foo;

                   class Test {
                     c.Foo foo;
                     Foo used;
                   }
                   """, bindFieldTypeToClassOfAFileWithoutADirectory("""
                                                                        package a;

                                                                        import b.Foo;

                                                                        class Test {
                                                                          b.Existing foo;
                                                                          Foo used;
                                                                        }
                                                                        """));
  }

  /** A nested class of the same name hides the class. */
  @Test
  public void testClassHiddenByANestedClassKeepsTheQualifiedName() {
    assertEquals("""
                   package a;

                   class Test {
                     c.Foo foo;
                     static class Foo {}
                   }
                   """, bindFieldTypeToClassOfAFileWithoutADirectory("""
                                                                        package a;

                                                                        class Test {
                                                                          b.Existing foo;
                                                                          static class Foo {}
                                                                        }
                                                                        """));
  }

  /** A class of the same name in the package of the file hides the class. */
  @Test
  public void testClassHiddenByAClassOfThePackageKeepsTheQualifiedName() {
    codeInsightFixture.get().addClass("package a; public class Foo {}");
    assertEquals("""
                   package a;

                   class Test {
                     c.Foo foo;
                   }
                   """, bindFieldTypeToClassOfAFileWithoutADirectory("""
                                                                        package a;

                                                                        class Test {
                                                                          b.Existing foo;
                                                                        }
                                                                        """));
  }

  /** A class that a ModCommand creates in another package is hidden by a class of the same name in the package of the file. */
  @Test
  public void testNewClassHiddenByAClassOfThePackageKeepsTheQualifiedName() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addClass("package a; public class Foo {}");
    myFixture.addClass("package b; public class Existing {}");
    configure("""
                package a;

                class Test {
                  Foo foo;
                }
                """);
    bindToNewClass("b");
    myFixture.checkResult("""
                            package a;

                            class Test {
                              b.Foo foo;
                            }
                            """);
  }

  /** Binds the type of the first field of {@code text}, a file without a directory, to {@code c.Foo}, a class of another such file. */
  private @NotNull String bindFieldTypeToClassOfAFileWithoutADirectory(@NotNull String text) {
    return ReadAction.computeBlocking(() -> {
      PsiJavaFile file = fileWithoutDirectory(text);
      fieldTypeReference(file).bindToElement(fileWithoutDirectory("package c; public class Foo {}").getClasses()[0]);
      return file.getText();
    });
  }

  private @NotNull PsiJavaFile fileWithoutDirectory(@NotNull String text) {
    return (PsiJavaFile)PsiFileFactory.getInstance(codeInsightFixture.get().getProject())
      .createFileFromText("Test.java", JavaFileType.INSTANCE, text);
  }

  private static @NotNull PsiJavaCodeReferenceElement fieldTypeReference(@NotNull PsiJavaFile file) {
    PsiTypeElement typeElement = Objects.requireNonNull(file.getClasses()[0].getFields()[0].getTypeElement());
    return Objects.requireNonNull(typeElement.getInnermostComponentReferenceElement());
  }

  private void configure(@NotNull String text) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.addFileToProject("a/Test.java", text);
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
  }

  /**
   * Creates the class {@code Foo} in the package, and binds the type of the field to it in the same command.
   */
  private void bindToNewClass(@NotNull String packageName) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiJavaFile file = (PsiJavaFile)myFixture.getFile();
      PsiTypeElement typeElement = Objects.requireNonNull(file.getClasses()[0].getFields()[0].getTypeElement());
      PsiJavaCodeReferenceElement reference = Objects.requireNonNull(typeElement.getInnermostComponentReferenceElement());
      PsiPackage aPackage = Objects.requireNonNull(JavaPsiFacade.getInstance(myFixture.getProject()).findPackage(packageName));
      PsiDirectory directory = aPackage.getDirectories()[0];
      ActionContext context = ActionContext.from(myFixture.getEditor(), file);
      ModCommand command = ModCommand.psiUpdate(context, updater -> {
        PsiJavaCodeReferenceElement writableReference = updater.getWritable(reference);
        PsiClass aClass = JavaDirectoryService.getInstance().createClass(updater.getWritable(directory), "Foo");
        writableReference.bindToElement(aClass);
      });
      ModCommandExecutor.executeInteractively(context, "", myFixture.getEditor(), () -> command);
    });
  }
}
