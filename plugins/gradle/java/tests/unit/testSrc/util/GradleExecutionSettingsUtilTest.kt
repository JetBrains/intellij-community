// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.plugins.gradle.util

import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.java.LanguageLevel
import com.intellij.project.IntelliJProjectConfiguration
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiImportList
import com.intellij.psi.PsiImportStatement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.setUpJdk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import kotlin.io.path.createDirectories

@TestApplication
class GradleExecutionSettingsUtilTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture(tempPathFixture(), moduleTypeId = JavaModuleType.getModuleType().id)
  private val tempDirFixture = tempPathFixture()
  private val jdkDisposableFixture = disposableFixture()

  private val project get() = projectFixture.get()
  private val module get() = moduleFixture.get()
  private var dirCount = 0

  @BeforeEach
  fun setUp() {
    setUpJdk(LanguageLevel.JDK_1_7, project, module, jdkDisposableFixture.get())
  }

  @Test
  fun `test filter generation by name`() {
    assertEquals("""--tests *""", createTestFilterFromPackage(""))
    assertEquals("""--tests *""", createTestFilter(null, null, null))
    assertEquals("""--tests "org.jetbrains.test.*"""", createTestFilterFromPackage("org.jetbrains.test"))
    assertEquals("""--tests "org.jetbrains.te*st.*"""", createTestFilterFromPackage("org.jetbrains.te\"st"))
    assertEquals("""--tests "org.jetbrains.te\st.*"""", createTestFilterFromPackage("org.jetbrains.te\\st"))
    assertEquals("""--tests "My favorite test case"""", createTestFilter("My favorite test case", null, null))
    assertEquals("""--tests "It isn't a favorite * test case"""", createTestFilter("It isn't a favorite \" test case", null, null))
    assertEquals("""--tests "Test case.it is my favorite test"""", createTestFilter("Test case", "it is my favorite test", null))
    assertEquals("""--tests "Test.it isn't a favorite * test"""", createTestFilter("Test", "it isn't a favorite . test", null))
  }

  @Test
  fun `test filter generation for Java inner class`() {
    val psiFile = createFile("TestCase.java", """
      |package org.example;
      |
      |import org.junit.Test;
      |
      |public class TestCase {
      |  @Test public void test() {}
      |  @Test public void test0() {}
      |  @Test public void super_test() {}
      |  @Test public void super${'$'}test() {}
      |
      |  public static class InnerClass {
      |    @Test public void test1() {}
      |
      |    public static class InnerInnerClass {
      |      @Test public void test2() {}
      |    }
      |  }
      |}
    """.trimMargin())

    val testClass = runReadAction { psiFile.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase"""", testClass)

    val testMethods = runReadAction { testClass.findChildrenByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase.test"""", testMethods[0])
    assertMethodTestFilter("""--tests "org.example.TestCase.test0"""", testMethods[1])
    assertMethodTestFilter("""--tests "org.example.TestCase.super_test"""", testMethods[2])
    assertMethodTestFilter("""--tests "org.example.TestCase.super${'$'}test"""", testMethods[3])

    val innerClass = runReadAction { testClass.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase${'$'}InnerClass"""", innerClass)

    val innerMethod = runReadAction { innerClass.findChildByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase${'$'}InnerClass.test1"""", innerMethod)

    val innerInnerClass = runReadAction { innerClass.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase${'$'}InnerClass${'$'}InnerInnerClass"""", innerInnerClass)

    val innerInnerMethod = runReadAction { innerInnerClass.findChildByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase${'$'}InnerClass${'$'}InnerInnerClass.test2"""", innerInnerMethod)
  }

  @Test
  fun `test filter generation for Groovy class`() {
    val psiFile = createFile("TestCase.groovy", """
      |package org.example
      |
      |import org.junit.Test
      |import spock.lang.Specification
      |
      |class TestCase {
      |  def test() {}
      |  def 'te st'() {}
      |  def 'tes\'t'() {}
      |  def 'tes\\\'t'() {}
      |  def 'tes\\t'() {}
      |  def 'tes\\\\t'() {}
      |  def 't\\es\\t'() {}
      |
      |  static class InnerClass extends Specification {
      |    def test1() {}
      |
      |    static class InnerInnerClass extends Specification {
      |      def test2() {}
      |    }
      |  }
      |}
    """.trimMargin())

    val testClass = runReadAction { psiFile.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase"""", testClass)

    val testClassBody = runReadAction { testClass.findChildByElementType("CLASS_BODY") }
    val testMethods = runReadAction { testClassBody.findChildrenByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase.test"""", testMethods[0])
    assertMethodTestFilter("""--tests "org.example.TestCase.te st"""", testMethods[1])
    assertMethodTestFilter("""--tests "org.example.TestCase.tes't"""", testMethods[2])
    assertMethodTestFilter("""--tests "org.example.TestCase.tes\'t"""", testMethods[3])
    assertMethodTestFilter("""--tests "org.example.TestCase.tes\t"""", testMethods[4])
    assertMethodTestFilter("""--tests "org.example.TestCase.tes\\t"""", testMethods[5])
    assertMethodTestFilter("""--tests "org.example.TestCase.t\es\t"""", testMethods[6])

    val innerClass = runReadAction { testClassBody.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase${'$'}InnerClass"""", innerClass)

    val innerClassBody = runReadAction { innerClass.findChildByElementType("CLASS_BODY") }
    val innerMethod = runReadAction { innerClassBody.findChildByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase${'$'}InnerClass.test1"""", innerMethod)

    val innerInnerClass = runReadAction { innerClassBody.findChildByType<PsiClass>() }
    assertClassTestFilter("""--tests "org.example.TestCase${'$'}InnerClass${'$'}InnerInnerClass"""", innerInnerClass)

    val innerInnerClassBody = runReadAction { innerInnerClass.findChildByElementType("CLASS_BODY") }
    val innerInnerMethod = runReadAction { innerInnerClassBody.findChildByType<PsiMethod>() }
    assertMethodTestFilter("""--tests "org.example.TestCase${'$'}InnerClass${'$'}InnerInnerClass.test2"""", innerInnerMethod)
  }

  @Test
  fun `test filter generation for the Junit 4 parametrized tests`() {
    addLibrary(
      moduleName = "intellij.libraries.junit4",
      libraryName = "JUnit4",
      bazelLabel = "@lib//:junit/junit-4.13.2.jar"
    )
    requireResolvedJavaClass("org.junit.Test")
    requireResolvedJavaClass("org.junit.runner.RunWith")
    requireResolvedJavaClass("org.junit.runners.Parameterized")

    val psiFile = createFile("TestCase.java", """
      |package org.example;
      |
      |import org.junit.Test;
      |import org.junit.runner.RunWith;
      |import org.junit.runners.Parameterized;
      |
      |@RunWith(Parameterized.class)
      |public class TestCase {
      |
      |  @Test
      |  public void test() {}
      |}
    """.trimMargin())

    val testClass = runReadAction { psiFile.findChildByType<PsiClass>() }
    val testMethod = runReadAction { testClass.findChildByType<PsiMethod>() }
    val testClassLocation = runReadAction { PsiLocation.fromPsiElement(project, testClass) }
    val testMethodLocation = runReadAction { PsiLocation.fromPsiElement(project, testMethod) }

    assertTestFilter("--tests \"org.example.TestCase\"", testClassLocation, testClass, null)
    assertTestFilter("--tests \"org.example.TestCase.test[*]\"", testMethodLocation, testClass, testMethod)
  }

  @Test
  fun `test filter generation for the Junit 5 parametrized tests`() {
    addLibrary(
      moduleName = "intellij.libraries.junit6.params",
      libraryName = "JUnit6Params",
      bazelLabel = "@lib//:org.junit.jupiter/junit-jupiter-params-6.1.3.jar"
    )
    requireResolvedJavaClass("org.junit.jupiter.params.ParameterizedTest")
    requireResolvedJavaClass("org.junit.jupiter.params.provider.CsvSource")

    val psiFile = createFile("TestCase.java", """
      |package org.example;
      |
      |import org.junit.jupiter.params.ParameterizedTest;
      |import org.junit.jupiter.params.provider.CsvSource;
      |
      |public class TestCase {
      |
      |  @ParameterizedTest
      |  @CsvSource({"1, 'first'", "2, 'second'"})
      |  public void test(int value, String name) {}
      |}
    """.trimMargin())

    val testClass = runReadAction { psiFile.findChildByType<PsiClass>() }
    val testMethod = runReadAction { testClass.findChildByType<PsiMethod>() }
    val testClassLocation = runReadAction { PsiLocation.fromPsiElement(project, testClass) }
    val testMethodLocation = runReadAction { PsiLocation.fromPsiElement(project, testMethod) }

    assertTestFilter("--tests \"org.example.TestCase\"", testClassLocation, testClass, null)
    assertTestFilter("--tests \"org.example.TestCase.test\"", testMethodLocation, testClass, testMethod)
  }

  private fun addLibrary(moduleName: String, libraryName: String, bazelLabel: String) {
    if (BazelTestUtil.isUnderBazelTest) {
      val libraryJar = BazelTestUtil.getFileFromBazelRuntime(bazelLabel).toString()
      ModuleRootModificationUtil.addModuleLibrary(module, "jar://$libraryJar!/")
    }
    else {
      val library = IntelliJProjectConfiguration.getModuleLibrary(moduleName, libraryName)
      for (classesUrl in library.classesUrls) {
        ModuleRootModificationUtil.addModuleLibrary(module, classesUrl)
      }
    }
  }

  private fun createFile(fileName: String, text: String): PsiFile {
    val dir = tempDirFixture.get().resolve("dir${dirCount++}").createDirectories()
    val vDir = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir))
    val virtualFile = WriteAction.computeAndWait<VirtualFile, IOException> {
      if (!ModuleRootManager.getInstance(module).fileIndex.isInSourceContent(vDir)) {
        PsiTestUtil.addSourceContentToRoots(module, vDir)
      }
      val vFile = vDir.createChildData(vDir, fileName)
      VfsUtil.saveText(vFile, text)
      vFile
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return runReadAction { requireNotNull(PsiManager.getInstance(project).findFile(virtualFile)) }
  }

  private fun assertClassTestFilter(expectedFilter: String, psiClass: PsiClass) {
    assertEquals(expectedFilter, runReadAction { createTestFilterFrom(psiClass) })
  }

  private fun assertMethodTestFilter(expectedFilter: String, psiMethod: PsiMethod) {
    assertEquals(expectedFilter, runReadAction { createTestFilterFrom(psiMethod) })
  }

  private fun assertTestFilter(expectedFilter: String, location: Location<*>?, psiClass: PsiClass?, psiMethod: PsiMethod?) {
    assertEquals(expectedFilter, runReadAction { createTestFilterFrom(location, psiClass, psiMethod) })
  }

  private fun requireResolvedJavaClass(qualifiedName: String) {
    val psiFile = createFile("resolve.java", "import $qualifiedName;")
    runReadAction {
      val psiImport = psiFile.findChildByType<PsiImportList>()
        .findChildrenByType<PsiImportStatement>()
        .find { qualifiedName == it.qualifiedName }
      requireNotNull(psiImport) {
        "The import for the ParameterizedTest annotation cannot be found"
      }
      val psiClass = psiImport.resolve()
      requireNotNull(psiClass) {
        "The $qualifiedName class cannot be resolved"
      }
      require(psiClass is PsiClass) {
        "The $qualifiedName class cannot be resolved as PsiClass ($psiClass)"
      }
      val resolvedQualifiedName = psiClass.qualifiedName
      require(qualifiedName == resolvedQualifiedName) {
        "The $qualifiedName class is resolved to incorrect class $resolvedQualifiedName"
      }
    }
  }
}