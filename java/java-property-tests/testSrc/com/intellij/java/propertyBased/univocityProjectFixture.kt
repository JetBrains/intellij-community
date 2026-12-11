// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased

import com.intellij.application.options.CodeStyle
import com.intellij.application.options.PathMacrosImpl
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.ide.impl.ProjectUtil
import com.intellij.java.testFramework.backend.CompilerTestUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.PathMacros
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.compiler.CompilerMessage
import com.intellij.openapi.compiler.CompilerMessageCategory
import com.intellij.openapi.diagnostic.DefaultLogger
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.CompilerTester
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestApplicationManager
import com.intellij.testFramework.TestDataProvider
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jetCheck.Generator
import org.jetbrains.jps.model.serialization.JpsMavenSettings.getMavenRepositoryPath
import org.junit.jupiter.api.fail
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/**
 * Opens the `univocity-parsers` project from the home path for one test, with the internal JDK and [languageLevel].
 *
 * The project is a checkout of https://github.com/JetBrains/univocity-parsers.git in the home path.
 * The fixture sets the Maven repository macro and enables all inspection tools.
 * Declare the result as an instance field.
 */
@JvmOverloads
fun univocityProjectFixture(languageLevel: LanguageLevel = LanguageLevel.JDK_1_8): TestFixture<UnivocityProject> =
  testFixture("univocityProject") {
    val path = Path.of(PathManager.getHomePath(), "univocity-parsers")
    if (!Files.exists(path)) {
      fail("Cannot find univocity project in '${PathManager.getHomePath()}':" +
           "\n  execute this in the directory above: git clone https://github.com/JetBrains/univocity-parsers.git" +
           "\n  open the just cloned 'univocity-parsers' project in IntelliJ IDEA, let it download all the libraries, close the IDE" +
           "\n  execute this in the 'univocity-parsers' directory: git reset HEAD --hard")
    }
    val disposable = Disposer.newDisposable("univocityProject")
    InspectionProfileImpl.INIT_INSPECTIONS = true
    DefaultLogger.disableStderrDumping(disposable)
    val pathMacros = PathMacros.getInstance()
    val oldMacroValue = pathMacros.getValue(PathMacrosImpl.MAVEN_REPOSITORY)
    pathMacros.setMacro(PathMacrosImpl.MAVEN_REPOSITORY, getMavenRepositoryPath())
    val project = checkNotNull(ProjectUtil.openOrImportAsync(path.normalize())) { "Cannot open $path" }
    val univocityProject = UnivocityProject(project)
    withContext(Dispatchers.EDT) {
      WriteAction.run<RuntimeException> {
        ProjectRootManagerEx.getInstanceEx(project).mergeRootsChangesDuring {
          for (module in ModuleManager.getInstance(project).modules) {
            ModuleRootModificationUtil.setModuleSdk(module, null)
          }
        }
      }
      (PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx).clearUncommittedDocuments()
      val projectManager = ProjectManagerEx.getInstanceEx()
      if (projectManager.isDefaultProjectInitialized) {
        (projectManager.defaultProject.getServiceIfCreated(PsiDocumentManager::class.java) as? PsiDocumentManagerEx)?.clearUncommittedDocuments()
      }
      (FileTypeManager.getInstance() as FileTypeManagerImpl).drainReDetectQueue()
    }
    IndexingTestUtil.suspendUntilIndexesAreReady(project, 10.minutes)
    withContext(Dispatchers.EDT) {
      CodeStyle.setTemporarySettings(project, CodeStyle.createTestSettings())
      TestApplicationManager.getInstance().setDataProvider(TestDataProvider(project))
      val jdk = JavaAwareProjectJdkTableImpl.getInstanceEx().internalJdk
      WriteAction.run<RuntimeException> {
        ProjectJdkTable.getInstance().addJdk(jdk, disposable)
        ProjectRootManager.getInstance(project).projectSdk = jdk
        IdeaTestUtil.setProjectLanguageLevel(project, languageLevel)
      }
      CompilerTestUtil.saveApplicationSettings()
    }
    IndexingTestUtil.suspendUntilIndexesAreReady(project, 10.minutes)
    initialized(univocityProject) {
      withContext(Dispatchers.EDT) {
        try {
          univocityProject.compilerTester?.tearDown()
          pathMacros.setMacro(PathMacrosImpl.MAVEN_REPOSITORY, oldMacroValue)
          TestApplicationManager.getInstance().setDataProvider(null)
          PlatformTestUtil.forceCloseProjectWithoutSaving(project)
          InspectionProfileImpl.INIT_INSPECTIONS = false
        }
        finally {
          Disposer.dispose(disposable)
        }
      }
    }
  }

/**
 * The opened `univocity-parsers` project of [univocityProjectFixture].
 */
class UnivocityProject internal constructor(val project: Project) {
  /**
   * The compiler tester of the only module after [initCompiler], or `null` before it. The fixture tears it down.
   */
  var compilerTester: CompilerTester? = null
    private set

  /**
   * Creates the [compilerTester] for the only module of the project.
   */
  fun initCompiler(): CompilerTester {
    val modules = ModuleManager.getInstance(project).modules
    require(modules.size == 1) { "Only one module is expected" }
    return CompilerTester(modules[0]).also { compilerTester = it }
  }

  /**
   * Generates the Java files of the project, sorted by path.
   */
  fun psiJavaFiles(): Generator<PsiJavaFile> {
    return javaFiles().map { file ->
      ReadAction.computeBlocking<PsiJavaFile, RuntimeException> { PsiManager.getInstance(project).findFile(file) as PsiJavaFile }
    }
  }

  private fun javaFiles(): Generator<VirtualFile> {
    val allFiles = ReadAction.computeBlocking<List<VirtualFile>, RuntimeException> {
      FilenameIndex.getAllFilesByExt(project, "java", GlobalSearchScope.projectScope(project)).sortedBy { it.path }
    }
    check(allFiles.isNotEmpty()) { "No java files in project???" }
    return Generator.sampledFrom(allFiles)
  }

  /**
   * Fails with the error [messages] of a compilation, when there is one.
   */
  fun checkCompiles(messages: List<CompilerMessage>) {
    val errors = messages.filter { it.category == CompilerMessageCategory.ERROR }
    if (errors.isNotEmpty()) {
      fail(errors.joinToString("\n") { it.message })
    }
  }
}
