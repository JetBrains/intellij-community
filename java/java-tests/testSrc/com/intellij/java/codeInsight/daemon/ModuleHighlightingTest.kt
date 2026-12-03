// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.daemon

import com.intellij.JavaTestUtil
import com.intellij.codeInsight.daemon.impl.JavaHighlightInfoTypes
import com.intellij.codeInsight.daemon.impl.analysis.JavaModuleGraphUtil
import com.intellij.codeInsight.intention.IntentionActionDelegate
import com.intellij.codeInspection.IllegalDependencyOnInternalPackageInspection
import com.intellij.codeInspection.deprecation.DeprecationInspection
import com.intellij.codeInspection.deprecation.MarkedForRemovalInspection
import com.intellij.codeInspection.java19modules.JavaModuleDefinitionInspection
import com.intellij.java.codeserver.core.JavaPsiModuleUtil
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.INTERNAL_MAIN
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M2
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M3
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M4
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M5
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M6
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M7
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M8
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.MAIN
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.MR_JAVA9
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.MR_MAIN
import com.intellij.java.testFramework.fixtures.MultiModuleJava9ProjectDescriptor.ModuleDescriptor.M_TEST
import com.intellij.java.testFramework.fixtures.lightJava9ModulesFixture
import com.intellij.java.testFramework.fixtures.lightJava9ModulesProjectFixture
import com.intellij.java.workspace.entities.JavaModuleSettingsEntity
import com.intellij.java.workspace.entities.javaSettings
import com.intellij.mock.MockLocalFileSystem
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.diagnostic.ReportingClassSubstitutor
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.JavaSdk
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl
import com.intellij.openapi.projectRoots.impl.JavaSdkImpl
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.pom.java.JavaFeature
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.JavaCompilerConfigurationProxy
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiJavaModule
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiResolveHelper
import com.intellij.psi.impl.PsiImplUtil
import com.intellij.psi.impl.file.impl.JavaFileManager
import com.intellij.psi.impl.file.impl.JavaFileManagerImpl
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.ProjectScope
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.workspaceModel.updateProjectModel
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Path
import java.util.jar.JarFile

@TestApplication
class ModuleHighlightingTest {
  companion object {
    private val projectFixture = lightJava9ModulesProjectFixture()
  }

  private val java9 by lightJava9ModulesFixture(projectFixture)
  private val myFixture get() = java9.fixture

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(JavaModuleDefinitionInspection())

    java9.addFile("module-info.java", "module M2 { }", M2)
    java9.addFile("module-info.java", "module M3 { }", M3)
  }

  private fun withCompileArguments(module: Module = myFixture.module, vararg arguments: String, test: () -> Unit) {
    try {
      JavaCompilerConfigurationProxy.setAdditionalOptions(myFixture.project, module, arguments.toList())
      test()
    }
    finally {
      JavaCompilerConfigurationProxy.setAdditionalOptions(myFixture.project, module, emptyList())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck23() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23) {
      highlight("Test.java", """
        <error descr="Module Import Declarations are not supported at language level '23'">import module java.sql;</error>
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck23Preview() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      highlight("Test.java", """
        import module java.base;
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck24() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_24) {
      highlight("Test.java", """
        <error descr="Module Import Declarations are not supported at language level '24'">import module java.sql;</error>
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck24Preview() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_24_PREVIEW) {
      highlight("Test.java", """
        import module java.base;
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck25() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_25) {
      highlight("Test.java", """
        import module java.base;
        import module java.base;
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationLevelCheck25Preview() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_25) {
      highlight("Test.java", """
        import module java.base;
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationInModuleInfoFile() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      highlight("module-info.java", """
        <error descr="Module import is not allowed">import module M2;</error>
        module my.module {
          requires M2;
        }
      """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationInModuleInfoFileFix() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      val actionName = "ReplaceOnDemandImportAction"

      java9.addFile("pkg/A.java", "package pkg;\npublic class A extends java.util.Random {}")

      highlight("module-info.java", """
        <error descr="Module import is not allowed">import module java.<caret>base;</error>
        module my.module {
          requires M2;
          provides Random with pkg.A;
        }
      """.trimIndent())

      val availableIntentions = myFixture.availableIntentions
      val available = availableIntentions
        .map { (it.asModCommandAction() ?: IntentionActionDelegate.unwrap(it))::class.java }
        .map { it.simpleName }

      assertThat(available).describedAs(availableIntentions.toString()).contains(actionName)

      WriteCommandAction.runWriteCommandAction(null) {
        availableIntentions.first {
          (it.asModCommandAction() ?: IntentionActionDelegate.unwrap(it))::class.java.simpleName == actionName
        }.invoke(myFixture.project, myFixture.editor, myFixture.file)
      }

      myFixture.checkResult("""
        import java.util.Random;
        
        module my.module {
          requires M2;
          provides Random with pkg.A;
        }
        """.trimIndent())
    }
  }

  @Test
  fun testModuleImportDeclarationUnresolvedModule() {
    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      java9.addFile("moodule-info.java", "module current.module.name {}")
      highlight("Test.java", """
        import module M2;
        import module current.module.name;
        import module <error descr="Module is not in dependencies: M3">M3</error>;
        import module <error descr="Module not found: M4">M4</error>;
        
        class Test {}
      """.trimIndent())
    }
  }

  @Test
  fun testPackageStatement() {
    highlight("package pkg;")
    highlight("""
        <error descr="A module file should not have a 'package' statement">package pkg;</error>
        module M { }""".trimIndent())
    fixes("<caret>package pkg;\nmodule M { }", arrayOf("DeleteElementFix", "FixAllHighlightingProblems"))
  }

  @Test
  fun testSoftKeywords() {
    java9.addFile("pkg/module/C.java", "package pkg.module;\npublic class C { }")
    myFixture.configureByText("module-info.java", "module M { exports pkg.module; }")
    val keywords = myFixture.doHighlighting().filter { it.type == JavaHighlightInfoTypes.JAVA_KEYWORD }
    assertEquals(2, keywords.size)
    assertEquals(TextRange(0, 6), TextRange(keywords[0].startOffset, keywords[0].endOffset))
    assertEquals(TextRange(11, 18), TextRange(keywords[1].startOffset, keywords[1].endOffset))
  }

  @Test
  fun testDependencyOnIllegalPackage() {
    java9.addFile("a/secret/Secret.java", "package a.secret;\npublic class Secret {}", M4)
    java9.addFile("module-info.java", "module M4 { exports pkg.module; }", M4)
    myFixture.enableInspections(IllegalDependencyOnInternalPackageInspection())
    myFixture.configureByText("C.java", "package pkg;\n" +
                                        "import a.secret.*;\n" +
                                        "public class C {<error descr=\"Illegal dependency: module 'M4' doesn't export package 'a.secret'\">Secret</error> s; }")
    myFixture.checkHighlighting()
  }

  @Test
  fun testWrongFileName() {
    highlight("M.java", """/* ... */ <error descr="Module declarations only allowed in a 'module-info.java' file">module M</error> { }""")
  }

  @Test
  fun testFileDuplicate() {
    java9.addFile("pkg/module-info.java", """module M.bis { }""")
    highlight("""<error descr="'module-info.java' already exists in the module">module M</error> { }""")
  }

  @Test
  fun testFileDuplicateInTestRoot() {
    java9.addTestFile("module-info.java", """module M.test { }""")
    highlight("""module M { }""")
  }

  @Test
  fun testFileDuplicateInResourceRoot() {
    java9.addResourceFile("module-info.java", """module M.test { }""")
    highlight("""module M { }""")
  }

  @Test
  fun testWrongFileLocation() {
    highlight("pkg/module-info.java", """<error descr="Module declaration should be located in a module's source root">module M</error> { }""")
  }

  @Test
  fun testIncompatibleModifiers() {
    highlight("""
        module M {
          requires static transitive M2;
          requires <error descr="Modifier 'private' not allowed here">private</error> <error descr="Modifier 'volatile' not allowed here">volatile</error> M3;
        }""".trimIndent())
  }

  @Test
  fun testAnnotations() {
    highlight("""@Deprecated <error descr="'@Override' not applicable to module">@Override</error> module M { }""")
  }

  @Test
  fun testDuplicateStatements() {
    java9.addFile("pkg/main/C.java", "package pkg.main;\npublic class C { }")
    java9.addFile("pkg/main/Impl.java", "package pkg.main;\npublic class Impl extends C { }")
    highlight("""
        import pkg.main.C;
        module M {
          requires M2;
          <error descr="Duplicate 'requires': M2">requires M2;</error>
          exports pkg.main;
          <error descr="Duplicate 'exports': pkg.main">exports pkg. main;</error>
          opens pkg.main;
          <error descr="Duplicate 'opens': pkg.main">opens pkg. main;</error>
          uses C;
          <error descr="Duplicate 'uses': pkg.main.C">uses pkg. main . /*...*/ C;</error>
          provides pkg .main .C with pkg.main.Impl;
          <error descr="Duplicate 'provides': pkg.main.C">provides C with pkg. main. Impl;</error>
        }""".trimIndent())
  }

  @Test
  fun testUnusedServices() {
    java9.addFile("pkg/main/C1.java", "package pkg.main;\npublic class C1 { }")
    java9.addFile("pkg/main/C2.java", "package pkg.main;\npublic class C2 { }")
    java9.addFile("pkg/main/C3.java", "package pkg.main;\npublic class C3 { }")
    java9.addFile("pkg/main/Impl1.java", "package pkg.main;\npublic class Impl1 extends C1 { }")
    java9.addFile("pkg/main/Impl2.java", "package pkg.main;\npublic class Impl2 extends C2 { }")
    java9.addFile("pkg/main/Impl3.java", "package pkg.main;\npublic class Impl3 extends C3 { }")
    highlight("""
        import pkg.main.C2;
        import pkg.main.C3;
        module M {
          uses C2;
          uses pkg.main.C3;
          provides pkg.main.<warning descr="Service interface provided but not exported or used">C1</warning> with pkg.main.Impl1;
          provides pkg.main.C2 with pkg.main.Impl2;
          provides C3 with pkg.main.Impl3;
        }""".trimIndent())
  }

  @Test
  fun testRequires() {
    java9.addFile("module-info.java", "module M2 { requires M1 }", M2)
    java9.addFile(JarFile.MANIFEST_NAME, "Manifest-Version: 1.0\nAutomatic-Module-Name: all.fours\n", M4)
    highlight("""
        module M1 {
          requires <error descr="Module not found: M.missing">M.missing</error>;
          requires <error descr="Cyclic dependency: M1">M1</error>;
          requires <error descr="Cyclic dependency: M1, M2">M2</error>;
          requires <error descr="Module is not in dependencies: M3">M3</error>;
          requires <warning descr="Ambiguous module reference: lib.auto">lib.auto</warning>;
          requires lib.multi.release;
          requires <warning descr="Ambiguous module reference: lib.named">lib.named</warning>;
          requires lib.claimed;
          requires all.fours;
        }""".trimIndent())
    java9.addFile(JarFile.MANIFEST_NAME, "Manifest-Version: 1.0\n", M4)
    highlight("""module M1 { requires <error descr="Module not found: all.fours">all.fours</error>; }""")
    java9.addFile(JarFile.MANIFEST_NAME, "Manifest-Version: 1.0\nAutomatic-Module-Name: all.fours\n", M4)
    highlight("""module M1 { requires all.fours; }""")
  }

  @Test
  fun testAmbiguousAutomaticModulesKeepStableOrder() {
    runReadActionBlocking {
      val scope = GlobalSearchScope.allScope(myFixture.project)
      val modules = JavaFileManager.getInstance(myFixture.project).findModules("lib.auto", scope).toList()
      for (input in listOf(modules, modules.reversed())) {
        val sorted = JavaFileManagerImpl.sortModules(input, scope)
        assertEquals(listOf("lib-auto-1.0.jar", "lib-auto-2.0.jar"), sorted.map { PsiImplUtil.getModuleVirtualFile(it).name })
      }
    }
  }

  @Test
  fun testDumbMode() {
    myFixture.configureFromExistingVirtualFile(java9.addFile("org/test/Test.java", """
        package org.test;
        class Test {}""".trimIndent(), M2))
    val psiPackage = myFixture.findPackage("org.test")

    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      java9.addFile("module-info.java", """
        module M1 {
          requires M.missing;
        }""".trimIndent())
      myFixture.configureByText("A.java", """
        package com.example;
        public class A {
          public static void main(String[] args) {
            System.out.println(Tes<caret>);
          }
        }""".trimIndent())

      val accessible = runReadActionBlocking { PsiResolveHelper.getInstance(myFixture.getProject()).isAccessible(psiPackage, myFixture.file) }
      assertFalse(accessible)
    }
  }

  @Test
  fun testExports() {
    java9.addFile("pkg/empty/package-info.java", "package pkg.empty;")
    java9.addFile("pkg/main/C.java", "package pkg.main;\nclass C { }")
    highlight("""
        module M {
          exports <error descr="Package not found: pkg.missing.unknown">pkg.missing.unknown</error>;
          exports <error descr="Package is empty: pkg.empty">pkg.empty</error>;
          exports pkg.main to <warning descr="Module not found: M.missing">M.missing</warning>, M2, <error descr="Duplicate 'exports' target: M2">M2</error>;
        }""".trimIndent())

    java9.addTestFile("pkg/tests/T.java", "package pkg.tests;\nclass T { }", M_TEST)
    highlight("module-info.java", "module M { exports pkg.tests; }".trimIndent(), M_TEST, true)
  }

  @Test
  fun testOpens() {
    java9.addFile("pkg/main/C.java", "package pkg.main;\nclass C { }")
    java9.addFile("pkg/resources/resource.txt", "...")
    highlight("""
        module M {
          opens <warning descr="Package not found: pkg.missing.unknown">pkg.missing.unknown</warning>;
          opens pkg.main to <warning descr="Module not found: M.missing">M.missing</warning>, M2, <error descr="Duplicate 'opens' target: M2">M2</error>;
          opens pkg.resources;
        }""".trimIndent())

    java9.addTestFile("pkg/tests/T.java", "package pkg.tests;\nclass T { }", M_TEST)
    highlight("module-info.java", "module M { opens pkg.tests; }".trimIndent(), M_TEST, true)
  }

  @Test
  fun testWeakModule() {
    highlight("""open module M { <error descr="'opens' is not allowed in an open module">opens <warning descr="Package not found: pkg.missing">pkg.missing</warning>;</error> }""")
  }

  @Test
  fun testUses() {
    java9.addFile("pkg/main/C.java", "package pkg.main;\nclass C { void m(); }")
    java9.addFile("pkg/main/O.java", "package pkg.main;\npublic class O {\n public class I { void m(); }\n}")
    java9.addFile("pkg/main/E.java", "package pkg.main;\npublic enum E { }")
    highlight("""
        module M {
          uses pkg.<error descr="Cannot resolve symbol 'main'">main</error>;
          uses pkg.main.<error descr="Cannot resolve symbol 'X'">X</error>;
          uses pkg.main.<error descr="'pkg.main.C' is not public in 'pkg.main'. Cannot be accessed from outside package">C</error>;
          uses pkg.main.<error descr="The service definition is an enum: E">E</error>;
          uses pkg.main.O.I;
          uses pkg.main.O.I.<error descr="Cannot resolve symbol 'm'">m</error>;
        }""".trimIndent())
  }

  @Test
  fun testProvides() {
    java9.addFile("pkg/main/C.java", "package pkg.main;\npublic interface C { }")
    java9.addFile("pkg/main/CT.java", "package pkg.main;\npublic interface CT<T> { }")
    java9.addFile("pkg/main/Impl1.java", "package pkg.main;\nclass Impl1 { }")
    java9.addFile("pkg/main/Impl2.java", "package pkg.main;\npublic class Impl2 { }")
    java9.addFile("pkg/main/Impl3.java", "package pkg.main;\npublic abstract class Impl3 implements C { }")
    java9.addFile("pkg/main/Impl4.java", "package pkg.main;\npublic class Impl4 implements C {\n public Impl4(String s) { }\n}")
    java9.addFile("pkg/main/Impl5.java", "package pkg.main;\npublic class Impl5 implements C {\n protected Impl5() { }\n}")
    java9.addFile("pkg/main/Impl6.java", "package pkg.main;\npublic class Impl6 implements C { }")
    java9.addFile("pkg/main/Impl7.java", "package pkg.main;\npublic class Impl7 {\n public static void provider();\n}")
    java9.addFile("pkg/main/Impl8.java", "package pkg.main;\npublic class Impl8 {\n public static C provider();\n}")
    java9.addFile("pkg/main/Impl9.java", "package pkg.main;\npublic class Impl9 {\n public class Inner implements C { }\n}")
    java9.addFile("pkg/main/Impl10.java", "package pkg.main;\npublic class Impl10<T> implements CT<T> {\n private Impl10() { }\n public static CT provider();\n}")
    java9.addFile("module-info.java", "module M2 {\n exports pkg.m2;\n}", M2)
    java9.addFile("pkg/m2/C.java", "package pkg.m2;\npublic class C { }", M2)
    java9.addFile("pkg/m2/Impl.java", "package pkg.m2;\npublic class Impl extends C { }", M2)
    highlight("""
        import pkg.main.Impl6;
        module M {
          requires M2;
          exports pkg.main;
          provides pkg.main.C with pkg.main.<error descr="Cannot resolve symbol 'NoImpl'">NoImpl</error>;
          provides pkg.main.C with pkg.main.<error descr="'pkg.main.Impl1' is not public in 'pkg.main'. Cannot be accessed from outside package">Impl1</error>;
          provides pkg.main.C with pkg.main.<error descr="The service implementation type must be a subtype of the service interface type, or have a public static no-args 'provider' method">Impl2</error>;
          provides pkg.main.C with pkg.main.<error descr="The service implementation is an abstract class: Impl3">Impl3</error>;
          provides pkg.main.C with pkg.main.<error descr="The service implementation does not have a public default constructor: Impl4">Impl4</error>;
          provides pkg.main.C with pkg.main.<error descr="The service implementation does not have a public default constructor: Impl5">Impl5</error>;
          provides pkg.main.C with pkg.main.Impl6, <error descr="Duplicate implementation: pkg.main.Impl6">Impl6</error>;
          provides pkg.main.C with pkg.main.<error descr="The 'provider' method return type must be a subtype of the service interface type: Impl7">Impl7</error>;
          provides pkg.main.C with pkg.main.Impl8;
          provides pkg.main.C with pkg.main.Impl9.<error descr="The service implementation is an inner class: Inner">Inner</error>;
          provides pkg.main.CT with pkg.main.Impl10;
          provides pkg.m2.C with pkg.m2.<error descr="The service implementation must be defined in the same module as the provides directive">Impl</error>;
        }""".trimIndent())
  }

  @Test
  fun testQuickFixes() {
    java9.addFile("pkg/main/impl/X.java", "package pkg.main.impl;\npublic class X { }")
    java9.addFile("module-info.java", "module M2 { exports pkg.m2; }", M2)
    java9.addFile("pkg/m2/C2.java", "package pkg.m2;\npublic class C2 { }", M2)
    java9.addFile("pkg/m3/C3.java", "package pkg.m3;\npublic class C3 { }", M3)
    java9.addFile("module-info.java", "module M6 { exports pkg.m6; }", M6)
    java9.addFile("pkg/m6/C6.java", """package pkg.m6;
      import pkg.m8.*;
      import java.util.function.*;
      public class C6 { 
        public void m(Consumer<C8> c) { } 
      }""".trimIndent(), M6)
    java9.addFile("module-info.java", "module M8 { exports pkg.m8; }", M8)
    java9.addFile("pkg/m8/C8.java", "package pkg.m8;\npublic class C8 { }", M8)

    fixes("module M { requires <caret>M.missing; }", arrayOf())
    fixes("module M { requires <caret>M3; }", arrayOf("AddModuleDependencyFix"))
    fixes("module M { exports pkg.main.impl to <caret>M3; }", arrayOf())
    fixes("module M { exports <caret>pkg.missing; }", arrayOf("CreateClassInPackageInModuleFix"))
    fixes("module M { exports <caret>pkg.m3; }", arrayOf())
    fixes("module M { uses pkg.m3.<caret>C3; }", arrayOf("AddModuleDependencyFix"))
    fixes("pkg/main/C.java", "package pkg.main;\nimport <caret>pkg.m2.C2;", arrayOf("AddRequiresDirectiveFix"))

    java9.addFile("module-info.java", "module M { requires M6; }")
    java9.addFile("pkg/main/Util.java", """package pkg.main;
      class Util {
        static <T> void sink(T t) { }
      }""".trimIndent())
    fixes("pkg/main/C.java", """package pkg.main;
      import pkg.m6.*;
      class C {{
        new C6().m(<caret>Util::sink);
      }}""".trimIndent(), arrayOf("AddRequiresDirectiveFix"))
    fixes("pkg/main/C.java", """package pkg.main;
      import pkg.m6.*;
      class C {{ 
        new C6().m(<caret>t -> Util.sink(t)); 
      }}""".trimIndent(), arrayOf("AddRequiresDirectiveFix"))

    java9.addFile("module-info.java", "module M2 { }", M2)
    fixes("module M { requires M2; uses <caret>pkg.m2.C2; }", arrayOf("AddExportsDirectiveFix"))
    fixes("pkg/main/C.java", "package pkg.main;\nimport <caret>pkg.m2.C2;", arrayOf("AddExportsDirectiveFix"))

    java9.addFile("pkg/main/S.java", "package pkg.main;\npublic class S { }")
    fixes("module M { provides pkg.main.<caret>S with pkg.main.S; }", arrayOf("AddExportsDirectiveFix", "AddUsesDirectiveFix"))
  }

  @Test
  fun testPackageAccessibility(): Unit = doTestPackageAccessibility(moduleFileInTests = false, checkFileInTests = false)
  @Test
  fun testPackageAccessibilityInNonModularTest(): Unit = doTestPackageAccessibility(moduleFileInTests = true, checkFileInTests = false)
  @Test
  fun testPackageAccessibilityInModularTest(): Unit = doTestPackageAccessibility(moduleFileInTests = true, checkFileInTests = true)

  private fun doTestPackageAccessibility(moduleFileInTests: Boolean = false, checkFileInTests: Boolean = false) {
    val moduleFileText = """module M { 
      requires M2; 
      requires M6; 
      requires lib.named; 
      requires lib.auto; 
    }""".trimIndent()
    if (moduleFileInTests) java9.addTestFile("module-info.java", moduleFileText) else java9.addFile("module-info.java", moduleFileText)

    java9.addFile("module-info.java", """module M2 { 
        exports pkg.m2; 
        exports pkg.m2.impl to close.friends.only;
      }""".trimIndent(), M2)

    java9.addFile("pkg/m2/C2.java", """package pkg.m2;
      public class C2 { }""".trimMargin(), M2)

    java9.addFile("pkg/m2/impl/C2Impl.java", """package pkg.m2.impl;
      import pkg.m2.C2;
      public class C2Impl { 
        public static int I; 
        public static C2 make() {} }""".trimIndent(), M2)

    java9.addFile("pkg/sub/C2X.java", """package pkg.sub;
      public class C2X { }""".trimIndent(), M2)

    java9.addFile("pkg/unreachable/C3.java", """package pkg.unreachable;
      public class C3 { }""".trimIndent(), M3)

    java9.addFile("pkg/m4/C4.java", """package pkg.m4;
      public class C4 { }""".trimIndent(), M4)

    java9.addFile("module-info.java", """module M5 { 
        exports pkg.m5; 
      }""".trimIndent(), M5)

    java9.addFile("pkg/m5/C5.java", """package pkg.m5;
      public class C5 { }""".trimIndent(), M5)

    java9.addFile("module-info.java", """module M6 { 
        requires transitive M7; 
        exports pkg.m6.inner; 
      }""".trimIndent(), M6)

    java9.addFile("pkg/sub/C6X.java", """package pkg.sub;
      public class C6X { }""".trimIndent(), M6)

    java9.addFile("pkg/m6/C6_1.java", """package pkg.m6.inner;
      public class C6_1 {}""".trimIndent(), M6) //addFile("pkg/m6/C6_2.kt", "package pkg.m6.inner\n class C6_2", M6) TODO: uncomment to fail the test

    java9.addFile("module-info.java", """module M7 {
        exports pkg.m7;
      }""".trimIndent(), M7)

    java9.addFile("pkg/m7/C7.java", """package pkg.m7;
      public class C7 { }""".trimIndent(), M7)

    @Language("JAVA")
    var checkFileText = """
        import pkg.m2.C2;
        import pkg.m2.*;
        import <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl;
        import <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.*;
        import <error descr="Package 'pkg.m4' is declared in the unnamed module, but module 'M' does not read it">pkg.m4</error>.C4;
        import <error descr="Package 'pkg.m5' is declared in module 'M5', but module 'M' does not read it">pkg.m5</error>.C5;
        import pkg.m7.C7;
        import <error descr="Package 'pkg.sub' is declared in module 'M2', which does not export it to module 'M'">pkg.sub</error>.*;
        import <error descr="Package not found: pkg.unreachable">pkg.unreachable</error>.*;

        import pkg.lib1.LC1;
        import <error descr="Package 'pkg.lib1.impl' is declared in module 'lib.named', which does not export it to module 'M'">pkg.lib1.impl</error>.LC1Impl;
        import <error descr="Package 'pkg.lib1.impl' is declared in module 'lib.named', which does not export it to module 'M'">pkg.lib1.impl</error>.*;

        import pkg.lib2.LC2;
        import pkg.lib2.impl.LC2Impl;

        import static <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl.make;

        import java.util.List;
        import java.util.function.Supplier;

        import <error descr="Package 'pkg.libInvalid' is declared in module with an invalid name ('lib.invalid.1.2')">pkg.libInvalid</error>.LCInv;
        
        import pkg.m6.inner.C6_1;
        //import pkg.m6.inner.C6_2;

        /** See also {@link C2Impl#I} and {@link C2Impl#make} */
        class C {{
          <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">C2Impl</error>.I = 0;
          <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">C2Impl</error>.make();
          <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl.I = 1;
          <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl.make();

          List<<error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">C2Impl</error>> l1 = null;
          List<<error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl> l2 = null;

          Supplier<C2> s1 = <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">C2Impl</error>::make;
          Supplier<C2> s2 = <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M'">pkg.m2.impl</error>.C2Impl::make;
        }}
        """.trimIndent()
    if (moduleFileInTests != checkFileInTests) {
      checkFileText = Regex("(<error [^>]+>)([^<]+)(</error>)").replace(checkFileText) {
        if (it.value.contains("unreachable")) it.value else it.groups[2]!!.value
      }
    }
    highlight("test.java", checkFileText, isTest = checkFileInTests)
  }

  @Test
  fun testLightModulePackageAccessibility() {
    fun getModuleName(file: VirtualFile, importName: String): String? = runReadActionBlocking {
      val psiFile = PsiManager.getInstance(myFixture.project).findFile(file) as? PsiJavaFile
      val importStatement = psiFile?.importList?.allImportStatements?.first { i -> i.importReference?.text == importName }
      val resolved = importStatement?.resolve()
      JavaPsiModuleUtil.findDescriptorByElement(resolved)?.name
    }

    java9.addFile("pkg/sub/C2X.java", """package pkg.sub;
      public class C2X { }""".trimIndent(), M5)
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m5.bar\n", module = M5)

    java9.addFile("pkg/sub/C2X.java", """package pkg.sub;
      public class C2X { }""".trimIndent(), M6)
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)

    val cFile = java9.addFile("C.java", """
        import pkg.sub.C2X;
        
        class C {
          C2X c2 = new C2X();
        }
        """.trimIndent())

    // first check
    java9.addFile("module-info.java", """module M { 
      requires m5.bar;
    }""".trimIndent())
    highlight(cFile)
    assertEquals("m5.bar", getModuleName(cFile, "pkg.sub.C2X"))

    // change module-info and check again
    java9.addFile("module-info.java", """module M { 
      requires m6.bar;
    """)
    highlight(cFile)
    assertEquals("m6.bar", getModuleName(cFile, "pkg.sub.C2X"))
  }

  @Test
  fun testPackageAccessibilityOverTestScope() {
    java9.addFile("module-info.java", "module M2 { exports pkg.m2; exports pkg.m2.impl to close.friends.only; }", M2)
    java9.addFile("pkg/m2/C2.java", "package pkg.m2;\npublic class C2 { }", M2)
    java9.addFile("pkg/m2/impl/C2Impl.java", "package pkg.m2.impl;\nimport pkg.m2.C2;\npublic class C2Impl { public static int I; public static C2 make() {} }", M2)

    highlight("module-info.java", "module M.test { requires M2; }", M_TEST, isTest = true)

    val highlightText = """
        import pkg.m2.C2;
        import pkg.m2.*;
        import <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M.test'">pkg.m2.impl</error>.C2Impl;
        import <error descr="Package 'pkg.m2.impl' is declared in module 'M2', which does not export it to module 'M.test'">pkg.m2.impl</error>.*;
        """.trimIndent()
    highlight("test.java", highlightText, M_TEST, isTest = true)
  }

  @Test
  fun testPatchingJavaBase() {
    highlight("Main.java", """
      package <error descr="Package 'java.lang' exists in another module: java.base">java.lang</error>;
      public class Main {}
    """.trimIndent())
    withCompileArguments(myFixture.module, "--patch-module=java.base=${java9.sourceRoot(MAIN).path}") {
      highlight("Main.java", """
       package java.lang;
       public class Main {}
     """.trimIndent())
    }

    highlight("Main.java", """
      package java;
      public class Main {}
    """.trimIndent())

    highlight("Main.java", """
      package java.lang.my;
      public class Main {}
    """.trimIndent())

  }

  @Test
  fun testExcludedSrc(): Unit = timeoutRunBlocking {
    val sourceRoot = java9.sourceRoot(M2)
    VfsTestUtil.createFile(sourceRoot, "java/lang/annotation/TestClass.java", """
      package java.lang.annotation;     
      public class TestClass { }
    """.trimIndent())
    VfsTestUtil.createFile(sourceRoot, "module-info.java", """
      module java.base { exports exports java.lang.annotation; }
    """.trimIndent())

    val altSourceRoot = edtWriteAction { M2.createSourceRoot("alt") } ?: throw AssertionError("No alt-source root")
    VfsTestUtil.createFile(altSourceRoot, "module-info.java", """
      module java.base { exports exports java.lang.annotation; }
    """.trimIndent())

    highlight("TestClassA.java", """
      package <error descr="Package 'java.lang.annotation' exists in another module: java.base">java.lang.annotation</error>;          
      public class TestClassA { }
    """.trimIndent(), M2)

    edtWriteAction {
      val model = ModuleRootManager.getInstance(ModuleManager.getInstance(myFixture.project).findModuleByName(M2.moduleName)!!).getModifiableModel()
      model.contentEntries[0].addExcludeFolder(altSourceRoot)
      model.commit()
    }

    highlight("TestClassA.java", """
      package java.lang.annotation;     
      public class TestClassA { }
    """.trimIndent(), M2)
  }

  @Test
  fun testAddReadsDependingOnSourceModule() {
    java9.addFile("pkg/m4/C4.java", """
      package pkg.m4;     
      public class C4 { }
    """.trimIndent(), M4)
    myFixture.addFileToProject("module-info.java", "module M { }")
    highlight("TestFoo.java", """
      import <error descr="Package 'pkg.m4' is declared in the unnamed module, but module 'M' does not read it">pkg.m4</error>.C4;
      public class TestFoo { }
    """.trimIndent())
    withCompileArguments(myFixture.module, "--add-reads", "M=ALL-UNNAMED") {
      highlight("TestBar.java", """
        import pkg.m4.C4;
        public class TestBar { }
    """.trimIndent())
    }
  }

  @Test
  fun testAddReadsDependingOnLibrary() {
    myFixture.addFileToProject("module-info.java", "module M { }")
    highlight("TestFoo.java", """
      import <error descr="Package 'pkg.lib2' is declared in module 'lib.auto', but module 'M' does not read it">pkg.lib2</error>.LC2;
      public class TestFoo { }
    """.trimIndent())
    withCompileArguments(myFixture.module, "--add-reads", "M=ALL-UNNAMED") {
      highlight("TestBar.java", """
        import pkg.lib2.LC2; 
        public class TestBar { }
    """.trimIndent())
    }
  }

  @Test
  fun testNoModuleInfoSamePackageAsInAttachedLibraryWithModuleInfo() {
    highlight("Main.java", """
      package lib.named;
      public class Main {}
    """.trimIndent())
  }

  @Test
  fun testPrivateJdkPackage() {
    java9.addFile("module-info.java", "module M { }")
    highlight("test.java", """
        import <error descr="Package 'jdk.internal' is declared in module 'java.base', which does not export it to module 'M'">jdk.internal</error>.*;
        """.trimIndent())
  }

  @Test
  fun testPrivateJdkPackageFromUnnamed() {
    highlight("test.java", """
        import <error descr="Package 'jdk.internal' is declared in module 'java.base', which does not export it to the unnamed module">jdk.internal</error>.*;
        """.trimIndent())
  }

  @Test
  fun testNonRootJdkModule() {
    highlight("test.java", """
        import <error descr="Package 'java.non.root' is declared in module 'java.non.root', which is not in the module graph">java.non.root</error>.*;
        """.trimIndent())
  }

  @Test
  fun testUpgradeableModuleOnClasspath() {
    highlight("test.java", """
        import java.xml.bind.*;
        import java.xml.bind.C;
        """.trimIndent())
  }

  @Test
  fun testUpgradeableModuleOnModulePath() {
    myFixture.enableInspections(DeprecationInspection(), MarkedForRemovalInspection())
    highlight("""
        module M {
          requires <error descr="'java.xml.bind' is deprecated and marked for removal">java.xml.bind</error>;
          requires java.xml.ws;
        }""".trimIndent())
  }

  @Test
  fun testLinearModuleGraphBug() {
    java9.addFile("module-info.java", "module M6 { requires M7; }", M6)
    java9.addFile("module-info.java", "module M7 { }", M7)
    highlight("module M { requires M6; }")
  }

  @Test
  fun testCorrectedType() {
    java9.addFile("module-info.java", "module M { requires M6; requires lib.named; }")

    java9.addFile("module-info.java", "module M6 {  requires lib.named; exports pkg;}", M6)
    java9.addFile("pkg/A.java", "package pkg; public class A {public static void foo(java.util.function.Supplier<pkg.lib1.LC1> f){}}", M6)
    highlight("pkg/Usage.java", "import pkg.lib1.LC1; class Usage { {pkg.A.foo(LC1::new);} }")
  }

  @Test
  fun testDeprecations() {
    myFixture.enableInspections(DeprecationInspection(), MarkedForRemovalInspection())
    java9.addFile("module-info.java", "@Deprecated module M2 { }", M2)
    highlight("""module M { requires <warning descr="'M2' is deprecated">M2</warning>; }""")
  }

  @Test
  fun testMarkedForRemoval() {
    myFixture.enableInspections(DeprecationInspection(), MarkedForRemovalInspection())
    java9.addFile("module-info.java", "@Deprecated(forRemoval=true) module M2 { }", M2)
    highlight("""module M { requires <error descr="'M2' is deprecated and marked for removal">M2</error>; }""")
  }

  @Test
  fun testPackageConflicts() {
    java9.addFile("pkg/collision2/C2.java", "package pkg.collision2;\npublic class C2 { }", M2)
    java9.addFile("pkg/collision4/C4.java", "package pkg.collision4;\npublic class C4 { }", M4)
    java9.addFile("pkg/collision7/C7.java", "package pkg.collision7;\npublic class C7 { }", M7)
    java9.addFile("module-info.java", "module M2 { exports pkg.collision2; }", M2)
    java9.addFile("module-info.java", "module M4 { exports pkg.collision4 to M88; }", M4)
    java9.addFile("module-info.java", "module M6 { requires transitive M7; }", M6)
    java9.addFile("module-info.java", "module M7 { exports pkg.collision7 to M6; }", M7)
    java9.addFile("module-info.java", "module M { requires M2; requires M4; requires M6; requires lib.auto; }")
    highlight("test1.java", """package <error descr="Package 'pkg.collision2' exists in another module: M2">pkg.collision2</error>;""")
    highlight("test2.java", """package pkg.collision4;""")
    highlight("test3.java", """package pkg.collision7;""")
    highlight("test4.java", """package <error descr="Package 'java.util' exists in another module: java.base">java.util</error>;""")
    highlight("test5.java", """package <error descr="Package 'pkg.lib2' exists in another module: lib.auto">pkg.lib2</error>;""")
  }

  @Test
  fun testClashingReads1() {
    java9.addFile("pkg/collision/C2.java", "package pkg.collision;\npublic class C2 { }", M2)
    java9.addFile("pkg/collision/C7.java", "package pkg.collision;\npublic class C7 { }", M7)
    java9.addFile("module-info.java", "module M2 { exports pkg.collision; }", M2)
    java9.addFile("module-info.java", "module M6 { requires transitive M7; }", M6)
    java9.addFile("module-info.java", "module M7 { exports pkg.collision; }", M7)
    highlight("""
        <error descr="Module 'M' reads package 'pkg.collision' from both 'M2' and 'M7'">module M</error> {
          requires M2;
          requires M6;
        }""".trimIndent())
  }

  @Test
  fun testClashingReads2() {
    java9.addFile("pkg/collision/C2.java", "package pkg.collision;\npublic class C2 { }", M2)
    java9.addFile("pkg/collision/C4.java", "package pkg.collision;\npublic class C4 { }", M4)
    java9.addFile("module-info.java", "module M2 { exports pkg.collision; }", M2)
    java9.addFile("module-info.java", "module M4 { exports pkg.collision to somewhere; }", M4)
    highlight("module M { requires M2; requires M4; }")
  }

  @Test
  fun testClashingReads3() {
    java9.addFile("pkg/lib2/C2.java", "package pkg.lib2;\npublic class C2 { }", M2)
    java9.addFile("module-info.java", "module M2 { exports pkg.lib2; }", M2)
    highlight("""
        <error descr="Module 'M' reads package 'pkg.lib2' from both 'M2' and 'lib.auto'">module M</error> {
          requires M2;
          requires <warning descr="Ambiguous module reference: lib.auto">lib.auto</warning>;
        }""".trimIndent())
  }

  @Test
  fun testClashingReads4() {
    java9.addFile("module-info.java", "module M2 { requires transitive lib.auto; }", M2)
    java9.addFile("module-info.java", "module M4 { requires transitive lib.auto; }", M4)
    highlight("module M { requires M2; requires M4; }")
  }

  @Test
  fun testInaccessibleMemberType() {
    java9.addFile("module-info.java", "module C { exports pkg.c; }", M8)
    java9.addFile("module-info.java", "module B { requires C; exports pkg.b; }", M6)
    java9.addFile("module-info.java", "module A { requires B; }")
    java9.addFile("pkg/c/C.java", "package pkg.c;\npublic class C { }", M8)
    java9.addFile("pkg/b/B.java", """
        package pkg.b;
        import pkg.c.C;
        public class B {
          private static class I { }
          public C f1;
          public I f2;
          public C m1(C p1, Class<? extends C> p2) { return new C(); }
          public I m2(I p1, Class<? extends I> p2) { return new I(); }
        }""".trimIndent(), M6)
    highlight("pkg/a/A.java", """
        package pkg.a;
        import pkg.b.B;
        public class A {
          void test() {
            B exposer = new B();
            exposer.f1 = null;
            exposer.f2 = null;
            Object o1 = exposer.m1(null, null);
            Object o2 = exposer.m2(null, null);
          }
        }""".trimIndent())
  }

  @Test
  fun testAccessingDefaultPackage() {
    java9.addFile("X.java", "public class X {\n  public static class XX extends X { }\n}")
    highlight("""
        module M {
          uses <error descr="Class 'X' is in the default package">X</error>;
          provides <error descr="Class 'X' is in the default package">X</error> with <error descr="Class 'X' is in the default package">X</error>.XX;
        }""".trimIndent())
  }

  @Test
  fun testAutomaticModuleFromIdeaModule() {
    highlight("module-info.java", """
        module M {
          requires ${M6.moduleName.replace('_', '.')};  // `light.idea.test.m6`
          requires <error descr="Module not found: m42">m42</error>;
        }""".trimIndent())

    java9.addFile("p/B.java", "package p; public class B {}", module = M6)
    java9.addFile("p/C.java", "package p; public class C {}", module = M4)
    highlight("A.java", """
        public class A extends p.B {
          private <error descr="Package 'p' is declared in the unnamed module, but module 'M' does not read it">p</error>.C c;
        }
        """.trimIndent())
  }

  @Test
  fun testAutomaticModuleFromManifest() {
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)
    highlight("module-info.java", "module M { requires m6.bar; }")

    java9.addFile("p/B.java", "package p; public class B {}", module = M6)
    java9.addFile("p/C.java", "package p; public class C {}", module = M4)
    highlight("A.java", """
        public class A extends p.B {
          private <error descr="Package 'p' is declared in the unnamed module, but module 'M' does not read it">p</error>.C c;
        }
        """.trimIndent())
  }

  @Test
  fun testAutoModuleNameChangesOnManifestRemoval() {
    val manifest = java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)
    highlight("module-info.java", "module M { requires m6.bar; requires  <error descr=\"Module not found: light.idea.test.m6\">light.idea.test.m6</error>; }")

    runWriteActionAndWait { manifest.delete(this) }

    highlight("module-info.java", "module M { requires <error descr=\"Module not found: m6.bar\">m6.bar</error>; requires light.idea.test.m6; }")
  }

  @Test
  fun testAutoModuleNameChangesOnManifestAddition() {
    highlight("module-info.java", "module M { requires light.idea.test.m6; requires  <error descr=\"Module not found: m6.bar\">m6.bar</error>; }")

    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)

    highlight("module-info.java", "module M { requires <error descr=\"Module not found: light.idea.test.m6\">light.idea.test.m6</error>; requires m6.bar; }")
  }

  @Test
  fun testAutoModuleNameChangesOnAutoModuleNameRemoval() {
    val manifest = java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)
    highlight("module-info.java", "module M { requires m6.bar; requires  <error descr=\"Module not found: light.idea.test.m6\">light.idea.test.m6</error>; }")

    runWriteActionAndWait { manifest.setBinaryContent("Manifest-Version: 1.0\n\n".toByteArray()) }

    // Automatic-Module-Name removed; the manifest is inside a source root, not a real JAR, so it has no
    // further effect on naming and the module falls back to its default name.
    highlight("module-info.java", "module M { requires <error descr=\"Module not found: m6.bar\">m6.bar</error>; requires light.idea.test.m6; }")
  }

  @Test
  fun testManifestWithoutAutoModuleNameDoesNotShadowSourceModuleName() {
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Manifest-Version: 1.0\n\n", module = M6)
    highlight("module-info.java", "module M { requires light.idea.test.m6; requires  <error descr=\"Module not found: res.m6\">res.m6</error>; }")
  }

  @Test
  fun testAutoModuleNameChangesOnAutoModuleNameChanged() {
    val manifest = java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)
    highlight("module-info.java", "module M { requires m6.bar; requires  <error descr=\"Module not found: m61.bar\">m61.bar</error>; }")

    runWriteActionAndWait { manifest.setBinaryContent("Automatic-Module-Name: m61.bar\n".toByteArray()) }

    highlight("module-info.java", "module M { requires <error descr=\"Module not found: m6.bar\">m6.bar</error>; requires m61.bar; }")
  }

  @Test
  fun testBrokenImportModuleStatement() {
    IdeaTestUtil.withLevel(myFixture.module, JavaFeature.MODULE_IMPORT_DECLARATIONS.minimumLevel) {
      highlight("A.java", """
        package a;
        
        import module<error descr="Identifier or ';' expected"> </error>
        
        public class A {
        }
        """.trimIndent())
    }
  }

  private fun addVirtualManifest(moduleName: String, attributes: Map<String, String>) {
    runWriteActionAndWait {
      WorkspaceModel.getInstance(myFixture.project).updateProjectModel { storage ->
        val moduleEntity = storage.resolve(ModuleId(moduleName)) ?: return@updateProjectModel
        storage.modifyModuleEntity(moduleEntity) {
          this.javaSettings = JavaModuleSettingsEntity(false, false, moduleEntity.entitySource) {
            manifestAttributes = attributes
          }
        }
      }
    }
  }

  @Test
  fun testAutomaticModuleFromVirtualManifest() {
    addVirtualManifest(M6.moduleName, mapOf(PsiJavaModule.AUTO_MODULE_NAME to "m6.bar"))
    highlight("module-info.java", "module M { requires m6.bar; }")

    java9.addFile("p/B.java", "package p; public class B {}", module = M6)
    java9.addFile("p/C.java", "package p; public class C {}", module = M4)
    highlight("A.java", """
        public class A extends p.B {
          private <error descr="Package 'p' is declared in the unnamed module, but module 'M' does not read it">p</error>.C c;
        }
        """.trimIndent())
  }

  @Test
  fun testAutomaticModuleWithoutVirtualManifest() {
    addVirtualManifest(M6.moduleName, emptyMap())
    highlight("module-info.java", "module M { requires <error descr=\"Module not found: m6.bar\">m6.bar</error>; }")

    java9.addFile("p/B.java", "package p; public class B {}", module = M6)
    java9.addFile("p/C.java", "package p; public class C {}", module = M4)
    highlight("A.java", """
        public class A extends <error descr="Package 'p' is declared in the unnamed module, but module 'M' does not read it">p</error>.B {
          private <error descr="Package 'p' is declared in the unnamed module, but module 'M' does not read it">p</error>.C c;
        }
        """.trimIndent())
  }

  @Test
  fun testImportModule() {
    java9.addFile("module-info.java", """
      module current.module.name { 
        requires first.module.name; 
      }""".trimIndent())
    java9.addFile("module-info.java", """
      module first.module.name { 
        requires transitive first.auto.module.name;
        requires second.auto.module.name;
      }""".trimIndent(), M2)
    java9.addFile("module-info.java", "module second.module.name {}", M4)

    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: first.auto.module.name\n", module = M5)
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: second.auto.module.name\n", module = M6)

    addM2DependencyForTest(M5)
    addM2DependencyForTest(M6)

    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      highlight("A.java", """
        import module current.module.name;
        import module first.module.name;
        <error descr="Module 'second.module.name' fails to read 'current.module.name'">import module second.module.name;</error>
        import module first.auto.module.name;
        <error descr="Module 'second.auto.module.name' fails to read 'current.module.name'">import module second.auto.module.name;</error>
        
        public class A {
        }
        """.trimIndent())
    }
  }

  @Test
  fun testImportModuleWithoutTopModule() {
    java9.addFile("module-info.java", """
      module first.module.name { 
        requires transitive first.auto.module.name;
        requires second.auto.module.name;
      }""".trimIndent(), M2)
    java9.addFile("module-info.java", "module second.module.name {}", M4)
    java9.addFile("module-info.java", "module third.module.name {}", M3)

    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: first.auto.module.name\n", module = M5)
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: second.auto.module.name\n", module = M6)

    addM2DependencyForTest(M5)
    addM2DependencyForTest(M6)

    IdeaTestUtil.withLevel(myFixture.module, LanguageLevel.JDK_23_PREVIEW) {
      highlight("A.java", """
        import module <error descr="Module not found: current.module.name">current.module.name</error>;
        import module first.module.name;
        import module second.module.name;
        import module <error descr="Module is not in dependencies: third.module.name">third.module.name</error>;
        import module first.auto.module.name;
        import module second.auto.module.name;
        
        public class A {
        }
        """.trimIndent())
    }
  }

  @Test
  fun testAutomaticModuleFromManifestHighlighting() {
    java9.addResourceFile(JarFile.MANIFEST_NAME, "Automatic-Module-Name: m6.bar\n", module = M6)
    java9.addFile("p/B.java", "package p; public class B {}", M7)
    java9.addFile("module-info.java", "module M4 { exports p; }", M7)
    highlight("A.java", """
        public class A extends p.B {}
        """.trimIndent(), M6, false)
  }

  @Test
  fun testLightModuleDescriptorCaching(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val libClass = myFixture.javaFacade.findClass("pkg.lib2.LC2", ProjectScope.getLibrariesScope(myFixture.project))!!
    val libModule = JavaModuleGraphUtil.findDescriptorByElement(libClass)!!

    PsiManager.getInstance(myFixture.project).dropPsiCaches()
    assertSame(libModule, JavaModuleGraphUtil.findDescriptorByElement(libClass)!!)

    ProjectRootManager.getInstance(myFixture.project).incModificationCount()
    assertNotSame(libModule, JavaModuleGraphUtil.findDescriptorByElement(libClass)!!)
  }

  @Test
  fun testModuleInSources(): Unit = runReadActionBlocking {
    val classInLibrary = myFixture.javaFacade.findClass("lib.named.C", GlobalSearchScope.allScope(myFixture.project))!!
    val elementInSources = classInLibrary.navigationElement
    assertThat(JavaModuleGraphUtil.findDescriptorByFile(PsiUtilCore.getVirtualFile(elementInSources), myFixture.project)).isNotNull
  }

  @Test
  fun testMultiReleaseJarParts() {
    java9.addFile("pkg/I.java", """
      package pkg;
      public interface I {
        String m();
      }""".trimIndent(), MR_MAIN)
    java9.addFile("pkg/Impl.java", """
      package pkg;
      public class Impl implements I {
        public String m() { return "main impl"; }
      }""".trimIndent(), MR_MAIN)
    java9.addFile("module-info.java", "module light.idea.test.mr { }", MR_JAVA9)
    highlight("pkg/Impl.java", """
      package pkg;
      public class Impl implements I {
        public String m() { return "alt impl"; }
      }""".trimIndent(), MR_JAVA9)
  }

  @Test
  fun testImportJavaSe() {
    withInternalJdk(INTERNAL_MAIN, LanguageLevel.JDK_23_PREVIEW) {
      highlight("Main.java", """
        <error descr="Module 'java.se' is missing from the module graph">import module java.se;</error>
        import module jdk.httpserver;
        import module java.smartcardio;

        public class Main {
          private <error descr="Reference to 'Date' is ambiguous, both 'java.sql.Date' and 'java.util.Date' match">Date</error> date;
          private HttpsServer http;
          private ATR attr;
        }""".trimIndent(), INTERNAL_MAIN)
    }
  }

  @Test
  fun testSmartCardio9() {
    withInternalJdk(INTERNAL_MAIN, LanguageLevel.JDK_1_9) {
      highlight("Main.java", """
        public class Main {
          private <error descr="Package 'javax.smartcardio' is declared in module 'java.smartcardio', which is not in the module graph">javax.smartcardio</error>.ATR attr;
        }""".trimIndent(), INTERNAL_MAIN)
    }
  }

  @Test
  fun testSmartCardio11() {
    withInternalJdk(INTERNAL_MAIN, LanguageLevel.JDK_11) {
      highlight("Main.java", """
        public class Main {
          private javax.smartcardio.ATR attr;
        }""".trimIndent(), INTERNAL_MAIN)
    }
  }

  @Test
  fun testIsJdkModuleCaseInsensitiveForWindows() {
    if (!SystemInfo.isWindows && !SystemInfo.isMac) return // fix it later
    withCaseInsensitiveFs {
      withInternalJdk(INTERNAL_MAIN, LanguageLevel.JDK_11, true) {
        highlight("Main.java", """
          public class Main {
            private javax.smartcardio.ATR attr;
          }
        """.trimIndent(), INTERNAL_MAIN)
      }
    }
  }

  @Test
  fun testMultiReleaseJarWithDifferentJavaVersions(): Unit = timeoutRunBlocking {
    val location = JavaTestUtil.getJavaTestDataPath() + "/codeInsight/jigsaw/multi-release.jar"
    val libraryFile = StandardFileSystems.local().refreshAndFindFileByPath(File(location).absolutePath)!!
    val libClasses = JarFileSystem.getInstance().getJarRootForLocalFile(libraryFile)!!
    val module = ModuleManager.getInstance(myFixture.project).findModuleByName(MAIN.moduleName)!!
    edtWriteAction {
      val library = LibraryTablesRegistrar.getInstance().getLibraryTable(myFixture.project).createLibrary("MultiReleaseLib")
      val model = library.getModifiableModel()
      model.addRoot(libClasses, OrderRootType.CLASSES)
      model.commit()
      ModuleRootModificationUtil.addDependency(module, library)
    }

    java9.addFile("module-info.java", """
      module my.module.name { 
        requires org.example.multi.release.jar;
      }""".trimIndent())

    IdeaTestUtil.withLevel(module, LanguageLevel.JDK_1_9) {
      highlight("Main.java", """
      import <error descr="Package 'org.example.first' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.first</error>.First;
      import org.example.second.Second;
      import <error descr="Package 'org.example.third' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.third</error>.Third;

        public class Main {
        }""".trimIndent())
    }

    IdeaTestUtil.withLevel(module, LanguageLevel.JDK_11) {
      highlight("Main.java", """
        import <error descr="Package 'org.example.first' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.first</error>.First;
        import org.example.second.Second;
        import <error descr="Package 'org.example.third' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.third</error>.Third;

        public class Main {
        }""".trimIndent())
    }

    IdeaTestUtil.withLevel(module, LanguageLevel.JDK_17) {
      highlight("Main.java", """
        import <error descr="Package 'org.example.first' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.first</error>.First;
        import org.example.second.Second;
        import <error descr="Package 'org.example.third' is declared in module 'org.example.multi.release.jar', which does not export it to module 'my.module.name'">org.example.third</error>.Third;
        
        public class Main {
        }""".trimIndent())
    }
  }

  //<editor-fold desc="Helpers.">
  private fun highlight(text: String) = highlight("module-info.java", text)

  private fun highlight(file: VirtualFile) {
    myFixture.configureFromExistingVirtualFile(file)
    myFixture.checkHighlighting()
  }

  private fun highlight(path: String, text: String, module: ModuleDescriptor = MAIN, isTest: Boolean = false) {
    highlight(if (isTest) java9.addTestFile(path, text, module) else java9.addFile(path, text, module))
  }

  private fun fixes(text: String, fixes: Array<String>) = fixes("module-info.java", text, fixes)

  private fun fixes(path: String, @Language("JAVA") text: String, fixes: Array<String>) {
    myFixture.configureFromExistingVirtualFile(java9.addFile(path, text))
    val availableIntentions = myFixture.availableIntentions
    val available = availableIntentions
      .map { ReportingClassSubstitutor.getClassToReport(it) }
      .filter {
        it.name.startsWith("com.intellij.codeInsight.") &&
        !(it.name.startsWith("com.intellij.codeInsight.intention.impl.") && it.name.endsWith("Action"))
        && !it.name.endsWith("DisableHighlightingIntentionAction")
        && !it.name.endsWith("DeclarativeHintsTogglingIntention")
      }
      .map { it.simpleName }
    assertThat(available).describedAs(availableIntentions.toString()).containsExactlyInAnyOrder(*fixes)
  }

  private fun withInternalJdk(moduleDescriptor: ModuleDescriptor, level: LanguageLevel, caseInsensitive: Boolean = false, block: () -> Unit) {
    val name = "INTERNAL_JDK_TEST"

    val module = ModuleManager.getInstance(myFixture.project).findModuleByName(moduleDescriptor.moduleName)!!
    try {

      WriteAction.runAndWait<RuntimeException?> {
        var path = JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk().getHomePath()!!
        if (caseInsensitive) path = breakPath(path)
        val jdk = ProjectJdkTable.getInstance(myFixture.project).findJdk(name)
                  ?: createJdk(name, path)

        ProjectJdkTable.getInstance(myFixture.project).addJdk(jdk, myFixture.project)
        ModuleRootModificationUtil.setModuleSdk(module, jdk)
      }

      IdeaTestUtil.withLevel(module, level) {
        block()
      }

    }
    finally {
      WriteAction.runAndWait<RuntimeException?> {
        ModuleRootModificationUtil.setModuleSdk(module, MultiModuleJava9ProjectDescriptor.sdk)
        val jdkTable = ProjectJdkTable.getInstance(myFixture.project)
        jdkTable.findJdk(name)?.also { jdk ->
          jdkTable.removeJdk(jdk)
        }
      }
    }
  }

  fun createJdk(jdkName: String, home: String): Sdk {
    val jdk = ProjectJdkTable.getInstance(myFixture.project).createSdk(jdkName, JavaSdk.getInstance())
    val sdkModificator = jdk.getSdkModificator()

    sdkModificator.setHomePath(FileUtil.toSystemIndependentName(home))
    sdkModificator.setVersionString(JavaSdk.getInstance().getVersionString(home))
    JavaSdkImpl.addClasses(Path.of(home), sdkModificator, false)

    sdkModificator.applyChangesWithoutWriteAction()
    return jdk
  }

  private fun breakPath(path: String): String {
    val lastLetterIndex = path.indexOfLast { char -> char.isLetter() }
    if (lastLetterIndex == -1) return path

    val targetChar = path[lastLetterIndex]
    val modifiedChar = if (targetChar.isUpperCase()) targetChar.lowercaseChar() else targetChar.uppercaseChar()
    return path.replaceRange(lastLetterIndex, lastLetterIndex + 1, modifiedChar.toString())
  }

  private fun withCaseInsensitiveFs(action: () -> Unit) {
    val mockFs = object : MockLocalFileSystem() {
      override fun isCaseSensitive() = false
    }
    ApplicationManager.getApplication().replaceService(LocalFileSystem::class.java, mockFs, myFixture.testRootDisposable)

    try {
      action()
    }
    finally {
      Disposer.dispose(myFixture.testRootDisposable)
    }
  }

  /**
   * Adds a dependency of [M2] on [to] until the end of the test. The other modules stay for all tests of the class.
   */
  private fun addM2DependencyForTest(to: ModuleDescriptor) {
    val moduleManager = ModuleManager.getInstance(myFixture.project)
    val fromModule = moduleManager.findModuleByName(M2.moduleName)!!
    val toModule = moduleManager.findModuleByName(to.moduleName)!!
    ModuleRootModificationUtil.addDependency(fromModule, toModule)
    Disposer.register(myFixture.testRootDisposable) {
      ModuleRootModificationUtil.updateModel(fromModule) { model ->
        model.findModuleOrderEntry(toModule)?.let { model.removeOrderEntry(it) }
      }
    }
  }

  private fun ModuleDescriptor.createSourceRoot(srcPathPrefix: String): VirtualFile? {
    val module = ModuleManager.getInstance(myFixture.project).findModuleByName(moduleName) ?: return null
    val dummyRoot = java9.sourceRoot(this).parent
    val srcRoot = dummyRoot.createChildDirectory(this, "${srcPathPrefix}-${this.sourceRootName}")
    ModuleRootModificationUtil.updateModel(module) { model ->
      model.addContentEntry(srcRoot).addSourceFolder(srcRoot, JavaSourceRootType.SOURCE)
    }
    return srcRoot
  }
  //</editor-fold>
}
