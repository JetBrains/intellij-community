// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.projectStructure

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.components.service
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.impl.scopes.LibraryScope
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.libraries.Library
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.CommonProcessors
import com.intellij.util.io.DirectoryContentSpec
import com.intellij.util.io.directoryContent
import com.intellij.util.io.generateInVirtualTempDir
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinGlobalModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinGlobalScriptModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinGlobalSourceModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinGlobalSourceOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleOutOfBlockModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.modification.KotlinModuleStateModificationKind
import org.jetbrains.kotlin.analysis.api.platform.modification.publishModificationEvent
import org.jetbrains.kotlin.analysis.api.platform.projectStructure.KotlinProjectStructureProvider
import org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibraryModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaLibrarySourceModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaNotUnderContentRootModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaScriptModule
import org.jetbrains.kotlin.analysis.api.projectStructure.KaSourceModule
import org.jetbrains.kotlin.analysis.api.projectStructure.contextModule
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.canBeAnalysed
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.fir.projectStructure.modules.library.KaLibraryModuleImpl
import org.jetbrains.kotlin.idea.base.projectStructure.KaSourceModuleKind
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModuleOfType
import org.jetbrains.kotlin.idea.base.projectStructure.getKaModuleOfTypeSafe
import org.jetbrains.kotlin.idea.base.projectStructure.openapiSdk
import org.jetbrains.kotlin.idea.base.projectStructure.toKaLibraryModules
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModule
import org.jetbrains.kotlin.idea.base.projectStructure.toKaSourceModuleForProduction
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.addDependency
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.util.compileScriptsIntoDirectory
import org.jetbrains.kotlin.platform.CommonPlatforms
import org.jetbrains.kotlin.platform.jvm.JvmPlatform
import org.jetbrains.kotlin.psi.KotlinDeclarationNavigationPolicy
import org.jetbrains.kotlin.psi.KtElement
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.jetbrains.kotlin.psi.KtScript
import org.jetbrains.kotlin.test.util.jarRoot
import org.jetbrains.kotlin.test.util.moduleLibrary
import org.jetbrains.kotlin.test.util.multiRootProjectLibrary
import org.jetbrains.kotlin.test.util.projectLibrary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import java.nio.file.Files
import kotlin.io.path.readBytes
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinProjectStructureTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "", testProjectJdk = { IdeaTestUtil.getMockJdk11() })

    private val project get() = fixture.project

    @Test
    fun `test unrelated library`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleWithLibrary = createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
              dir("one") {
                file("A.kt", "class A")
              }
            }
        )

        val libraryName = "lib"
        withContext(Dispatchers.EDT) {
            moduleLibrary(
              moduleWithLibrary,
              libraryName = libraryName,
              classesRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot,
              sourcesRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot,
            )
        }

        createModule(
            moduleName = "b",
            srcContentSpec = directoryContent {
              dir("one") {
                file("Main.kt", "class Main")
              }
            }
        )

        val sourceFile = getFile("Main.kt")
        val sourceModule = kaModuleWithAssertion<KaSourceModule>(sourceFile)

        val libraryClassFile = getFile("KotlinCompileDaemon.class")
        val libraryModuleWithoutContext = kaModuleWithAssertion<KaLibraryModule>(libraryClassFile)
        assertEquals(libraryName, libraryModuleWithoutContext.libraryName)

        val libraryModuleWithUnrelatedContext = kaModuleWithAssertion<KaLibraryModule>(libraryClassFile, sourceModule)
        assertEquals(libraryModuleWithoutContext, libraryModuleWithUnrelatedContext)

        val librarySourceFile = getFile("_Collections.kt")
        val librarySourceModuleWithoutContext = kaModuleWithAssertion<KaLibrarySourceModule>(librarySourceFile)
        assertEquals(libraryModuleWithoutContext.librarySources, librarySourceModuleWithoutContext)

        val librarySourceModuleWithUnrelatedContext = kaModuleWithAssertion<KaLibrarySourceModule>(librarySourceFile, sourceModule)
        assertEquals(librarySourceModuleWithoutContext, librarySourceModuleWithUnrelatedContext)
    }

    @Test
    fun `test module library`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
              dir("one") {
                dir("two") {
                  file("Main.kt", "class Main")
                }
              }
            }
        )

        val libraryName = "module_library"
        val library = withContext(Dispatchers.EDT) {
            moduleLibrary(
              moduleA,
              libraryName = libraryName,
              classesRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot,
              sourcesRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot,
            )
        }

        val kotlinReflectLibraryName = "kotlin reflect"
        val kotlinReflectLibrary = withContext(Dispatchers.EDT) {
            moduleLibrary(
              moduleA,
              libraryName = kotlinReflectLibraryName,
              classesRoot = TestKotlinArtifacts.kotlinReflect.jarRoot,
              sourcesRoot = TestKotlinArtifacts.kotlinReflectSources.jarRoot,
            )
        }

        val sourceFile = getFile("Main.kt")

        val libraryScope = LibraryScope(project, library)
        val libraryFile = getFile("KotlinCompileDaemon.class", libraryScope)

        val libraryModuleWithoutContext = kaModuleWithAssertion<KaLibraryModule>(libraryFile)
        assertEquals(libraryName, libraryModuleWithoutContext.libraryName)

        val sourceModule = kaModuleWithAssertion<KaSourceModule>(sourceFile)
        val libraryModuleWithContext = kaModuleWithAssertion<KaLibraryModule>(libraryFile, contextualModule = sourceModule)

        assertEquals(libraryModuleWithoutContext, libraryModuleWithContext)
        assertTrue(
            readAction { libraryModuleWithContext in sourceModule.directRegularDependencies },
            "The library module must be in dependencies",
        )

        val libSourceFile = getFile("Comparator.kt")
        val libSourceModule = kaModuleWithAssertion<KaLibrarySourceModule>(libSourceFile)
        assertEquals(libraryModuleWithoutContext.librarySources, libSourceModule)

        val reflectionLibSourceFile = getFile("FunctionWithAllInvokes.kt")
        val reflectionLibSourceModule = kaModuleWithAssertion<KaLibrarySourceModule>(reflectionLibSourceFile)
        assertEquals(kotlinReflectLibraryName, reflectionLibSourceModule.libraryName)

        val libModuleForBinaryFile = kaModuleWithAssertion<KaLibraryModule>(libraryFile, contextualModule = libSourceModule)
        assertEquals(libraryModuleWithoutContext, libModuleForBinaryFile)

        val libraryModule = kaModuleWithAssertion<KaLibraryModule>(libraryFile, contextualModule = reflectionLibSourceModule)
        assertEquals(libraryName, libraryModule.libraryName)
    }

    @Test
    fun `test module library with jar directory`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val jarDirectory = directoryContent {
            file("kotlin-reflect.jar", TestKotlinArtifacts.kotlinReflect.readBytes())
        }.generateInVirtualTempDir()

        doTestModuleLibraryWithJarDirectory(jarDirectory, recursive = false)
    }

    @Test
    fun `test module library with recursive jar directory`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val jarDirectory = directoryContent {
            dir("nested") {
                dir("deeper") {
                    file("kotlin-reflect.jar", TestKotlinArtifacts.kotlinReflect.readBytes())
                }
            }
        }.generateInVirtualTempDir()

        doTestModuleLibraryWithJarDirectory(jarDirectory, recursive = true)
    }

    private suspend fun doTestModuleLibraryWithJarDirectory(jarDirectory: VirtualFile, recursive: Boolean) {
        val module = createModule("a")
        val libraryName = "jar_directory_library"
        val library = withContext(Dispatchers.EDT) {
            val library = moduleLibrary(module, libraryName = libraryName)
            runWriteAction {
                with(library.modifiableModel) {
                    addJarDirectory(jarDirectory, recursive, OrderRootType.CLASSES)
                    commit()
                }
            }
            library
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        // The platform file index expands the jar directory, so the class file is in the library scope.
        val libraryScope = LibraryScope(project, library)
        val classFile = getFile("KProperties.class", libraryScope)

        val libraryModule = library.toKaModule()
        assertTrue(
            readAction { classFile.virtualFile in libraryModule.contentScope },
            "The content scope of the library module must contain the class files of the jars in the jar directory",
        )

        val libraryModuleForFile = kaModuleWithAssertion<KaLibraryModule>(classFile)
        assertEquals(libraryName, libraryModuleForFile.libraryName)

        assertKotlinClassFoundFromJava(module)
    }

    @Test
    fun `test module library with jar added to jar directory later`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val jarDirectory = directoryContent {}.generateInVirtualTempDir()

        val module = createModule("a")
        val libraryName = "jar_directory_library"
        val library = withContext(Dispatchers.EDT) {
            val library = moduleLibrary(module, libraryName = libraryName)
            runWriteAction {
                with(library.modifiableModel) {
                    addJarDirectory(jarDirectory, /* recursive = */ false, OrderRootType.CLASSES)
                    commit()
                }
            }
            library
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        // Create the library module and its content scope while the jar directory is still empty.
        val initialLibraryModule = library.toKaModule()
        assertTrue(readAction { initialLibraryModule.binaryVirtualFiles.isEmpty() })
        assertNotNull(readAction { initialLibraryModule.contentScope })

        addJarToJarDirectoryOnDisk(jarDirectory)

        val classFile = getFile("KProperties.class", LibraryScope(project, library))
        assertTrue(
            readAction { ProjectFileIndex.getInstance(project).isInLibraryClasses(classFile.virtualFile) },
            "The platform file index must contain the class files of a jar added to the jar directory later",
        )

        val libraryModule = library.toKaModule()
        assertTrue(
            readAction { classFile.virtualFile in libraryModule.contentScope },
            "The content scope of the library module must contain the class files of a jar added to the jar directory later",
        )

        val libraryModuleForFile = kaModuleWithAssertion<KaLibraryModule>(classFile)
        assertEquals(libraryName, libraryModuleForFile.libraryName)

        assertKotlinClassFoundFromJava(module)
    }

    @Test
    fun `test module library with jar removed from jar directory later`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val jarDirectory = directoryContent {
            file("kotlin-reflect.jar", TestKotlinArtifacts.kotlinReflect.readBytes())
        }.generateInVirtualTempDir()

        val module = createModule("a")
        val library = withContext(Dispatchers.EDT) {
            val library = moduleLibrary(module, libraryName = "jar_directory_library")
            runWriteAction {
                with(library.modifiableModel) {
                    addJarDirectory(jarDirectory, /* recursive = */ false, OrderRootType.CLASSES)
                    commit()
                }
            }
            library
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        // Create the library module and its content scope while the jar is still present.
        val classFile = getFile("KProperties.class", LibraryScope(project, library))
        val initialLibraryModule = library.toKaModule()
        assertTrue(readAction { classFile.virtualFile in initialLibraryModule.contentScope })

        Files.delete(jarDirectory.toNioPath().resolve("kotlin-reflect.jar"))
        refreshJarDirectory(jarDirectory)

        assertTrue(
            library.toKaModule().let { readAction { it.binaryVirtualFiles.isEmpty() } },
            "The binary roots of the library module must not contain a jar which has been removed from the jar directory",
        )
    }

    /**
     * Copies a jar into [jarDirectory] *on disk* and makes it visible via a VFS refresh, like a jar produced by an external build system.
     *
     * The jar must not be created through the VFS API: writing its content would additionally publish a content change event for a `.jar`
     * file, which makes `FirIdeModuleStateModificationService.LibraryUpdatesListener` invalidate all cached `KaLibraryModule`s on its own,
     * and the test would pass without covering jar directories at all. A jar which merely *appears* in the directory publishes no content
     * change event. The cached modules are invalidated by the `rootsChanged` event which `RootsChangeWatcher` fires after the VFS change,
     * because the platform recomputes the file sets of a jar directory out of band (see `NonExistingWorkspaceRootsRegistry`).
     */
    private fun addJarToJarDirectoryOnDisk(jarDirectory: VirtualFile) {
        Files.copy(TestKotlinArtifacts.kotlinReflect, jarDirectory.toNioPath().resolve("kotlin-reflect.jar"))
        refreshJarDirectory(jarDirectory)
    }

    private fun refreshJarDirectory(jarDirectory: VirtualFile) {
        VfsUtil.markDirtyAndRefresh(/* async = */ false, /* recursive = */ true, /* reloadChildren = */ true, jarDirectory)
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    /**
     * Checks that [JavaPsiFacade] finds a Kotlin-compiled library class. See KTIJ-39129.
     */
    private suspend fun assertKotlinClassFoundFromJava(module: Module) {
        val className = "kotlin.reflect.full.IllegalCallableAccessException"
        val psiClass = readAction {
            JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.moduleWithLibrariesScope(module))
        }
        assertNotNull(psiClass, "JavaPsiFacade must find the Kotlin-compiled class $className")
        assertInstanceOf<KtLightClass>(psiClass)
    }

    @Test
    fun `test module libraries with the same shared content`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val sharedLibraryContentRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot
        val moduleA = createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
              dir("one") {
                file("A.kt", "class A")
              }
            }
        )

        val libraryAName = "module_library_a"
        val libraryA = withContext(Dispatchers.EDT) {
            moduleLibrary(
                moduleA,
                libraryName = libraryAName,
                classesRoot = sharedLibraryContentRoot,
            )
        }

        val moduleB = createModule(
            moduleName = "b",
            srcContentSpec = directoryContent {
              dir("one") {
                file("B.kt", "class B")
              }
            }
        )

        val sharedLibrarySourceContentRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot
        val libraryBName = "module_library_b"
        val libraryB = withContext(Dispatchers.EDT) {
            moduleLibrary(
                moduleB,
                libraryName = libraryBName,
                classesRoot = sharedLibraryContentRoot,
                sourcesRoot = sharedLibrarySourceContentRoot,
            )
        }

        val libraryCName = "module_library_c"
        val libraryC = withContext(Dispatchers.EDT) {
            moduleLibrary(
              moduleA,
              libraryName = libraryCName,
              classesRoot = TestKotlinArtifacts.kotlinReflect.jarRoot,
              sourcesRoot = sharedLibrarySourceContentRoot,
            )
        }

        val sourceAFile = getFile("A.kt")
        val sourceBFile = getFile("B.kt")

        val libraryAScope = LibraryScope(project, libraryA)
        val libraryBScope = LibraryScope(project, libraryB)

        val libraryAFile = getFile("KotlinCompileDaemon.class", libraryAScope)
        val libraryBFile = getFile("KotlinCompileDaemon.class", libraryBScope)
        assertEquals(libraryAFile, libraryBFile, "Files from libraries A and B must be the same due to sharing")

        // -------> A module logic (the first one in the order)
        var libraryBModuleWithoutContext = kaModuleWithAssertion<KaLibraryModule>(libraryAFile)
        assertEquals(libraryBName, libraryBModuleWithoutContext.libraryName, "Should be first module with sources")

        val sourceAModule = kaModuleWithAssertion<KaSourceModule>(sourceAFile)
        val libraryAModuleWithContext = kaModuleWithAssertion<KaLibraryModule>(libraryAFile, contextualModule = sourceAModule)
        assertNotSame(
            libraryBModuleWithoutContext,
            libraryAModuleWithContext,
            "Modules with sources are preferred to module without sources",
        )
        assertTrue(
            readAction { libraryAModuleWithContext in sourceAModule.directRegularDependencies },
            "The library module must be in dependencies",
        )

        // -------> B module logic (the last one in the order)
        libraryBModuleWithoutContext = kaModuleWithAssertion<KaLibraryModule>(libraryBFile)
        assertEquals(
            libraryBName,
            libraryBModuleWithoutContext.libraryName,
            "The library name should be from the first module with sources due to a context absence",
        )

        val sourceBModule = kaModuleWithAssertion<KaSourceModule>(sourceBFile)
        val libraryBModuleWithContext = kaModuleWithAssertion<KaLibraryModule>(libraryBFile, contextualModule = sourceBModule)
        assertEquals(
            libraryBName,
            libraryBModuleWithContext.libraryName,
            "The library name must be from the corresponding module if a context passed",
        )

      assertEquals(
        libraryBModuleWithoutContext,
        libraryBModuleWithContext,
        "The library module must be from the corresponding module if a context passed",
      )

        assertTrue(
            readAction { libraryBModuleWithContext in sourceBModule.directRegularDependencies },
            "The library module must be in dependencies",
        )

        val libraryCFile = getFile("KProperties.class")
        val libraryCModule = kaModuleWithAssertion<KaLibraryModule>(libraryCFile)
        assertEquals(libraryCName, libraryCModule.libraryName)

        val sharedLibrarySourceFile = getFile("_Collections.kt")
        val sharedLibrarySourceModuleWithoutContext = kaModuleWithAssertion<KaLibrarySourceModule>(sharedLibrarySourceFile)
        val libraryBModule = libraryB.toKaModule()
        assertEquals(
            libraryBModule.librarySources!!,
            sharedLibrarySourceModuleWithoutContext,
            "The library source should be from the first module due to a context absence",
        )

        assertEquals(
            libraryBModule.librarySources!!,
            kaModuleWithAssertion<KaLibrarySourceModule>(
                sharedLibrarySourceFile,
                readAction { moduleA.toKaSourceModule(KaSourceModuleKind.PRODUCTION) },
            ),
            "The library source must be the same due to the same context as the first library",
        )

        val sharedLibrarySourceModuleWithBContext = kaModuleWithAssertion<KaLibrarySourceModule>(sharedLibrarySourceFile, sourceBModule)
        assertEquals(
            libraryBModule.librarySources!!,
            sharedLibrarySourceModuleWithBContext,
            "The library source module must be from the corresponding module if a context passed",
        )

        assertEquals(libraryBModuleWithContext.librarySources, sharedLibrarySourceModuleWithBContext)
    }

    @Test
    fun `test project libraries with shared classes root search in context of transitively dependent module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val sharedClassesRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot

        // Names are important – the unrelated library must be the first one to be met
        val libraryUnrelated = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_a",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot,
            )
        }
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("A.kt", "class A")
                }
            }
        ).apply { addDependency(libraryUnrelated) }

        val libraryForB = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_b",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinReflect.jarRoot,
            )
        }
        val moduleB = createModule(
            moduleName = "b",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("B.kt", "class B")
                }
            }
        )
        val moduleC = createModule(
            moduleName = "c",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("C.kt", "class C")
                }
            }
        )
        moduleB.addDependency(libraryForB, exported = true)
        moduleC.addModuleDependency(moduleB)

        val kaModuleC = kaModuleWithAssertion<KaSourceModule>(getFile("C.kt"))
        val foundLib = kaModuleWithAssertion<KaLibraryModule>(getFile("KotlinCompileDaemon.class"), contextualModule = kaModuleC)
        assertEquals(libraryForB.name, foundLib.libraryName)
    }

    @Test
    fun `test when searching transitive lib consider isExported flag on lib`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val sharedClassesRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot

        // Names are important – the unrelated library must be the first one to be met
        val libraryUnrelated = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_a",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot,
            )
        }
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("Unrelated.kt", "class Unrelated")
                }
            }
        ).apply { addDependency(libraryUnrelated, exported = false) }

        val libraryForB = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_b",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinReflect.jarRoot,
            )
        }
        val moduleB = createModule(
            moduleName = "b",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("B.kt", "class B")
                }
            }
        )
        val moduleC = createModule(
            moduleName = "c",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("C.kt", "class C")
                }
            }
        )
        moduleB.addDependency(libraryForB, exported = false)
        moduleC.addModuleDependency(moduleB)

        val kaModuleC = kaModuleWithAssertion<KaSourceModule>(getFile("C.kt"))
        val libraryModule = kaModuleWithAssertion<KaLibraryModule>(getFile("KotlinCompileDaemon.class"), contextualModule = kaModuleC)

        assertEquals(libraryUnrelated.name, libraryModule.libraryName)
    }

    @Test
    fun `test when searching transitive lib consider isExported flag on module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val sharedClassesRoot = TestKotlinArtifacts.kotlinDaemon.jarRoot

        // Names are important – the unrelated library must be the first one to be met
        val libraryUnrelated = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_a",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinStdlibSources.jarRoot,
            )
        }
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("Unrelated.kt", "class Unrelated")
                }
            }
        ).apply { addDependency(libraryUnrelated, exported = false) }

        val libraryForB = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                "lib_for_b",
                classesRoot = sharedClassesRoot,
                sourcesRoot = TestKotlinArtifacts.kotlinReflect.jarRoot,
            )
        }
        val moduleB = createModule(
            moduleName = "b",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("B.kt", "class B")
                }
            }
        )
        val moduleC = createModule(
            moduleName = "c",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("C.kt", "class C")
                }
            }
        )
        val moduleD = createModule(
            moduleName = "d",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("D.kt", "class D")
                }
            }
        )
        moduleB.addDependency(libraryForB, exported = true)
        moduleC.addModuleDependency(moduleB, exported = false)
        moduleD.addModuleDependency(moduleC)

        val kaModuleD = kaModuleWithAssertion<KaSourceModule>(getFile("D.kt"))
        val libraryModule = kaModuleWithAssertion<KaLibraryModule>(getFile("KotlinCompileDaemon.class"), contextualModule = kaModuleD)

        assertEquals(libraryUnrelated.name, libraryModule.libraryName)
    }

    @Test
    fun `test kotlin metadata files are ignored in a JVM library module containing common files`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // We need a library module which includes both JVM and common files. Then it is marked as a JVM library but also contains
        // `.kotlin_metadata` files that should be ignored. See KT-74907.
        //
        // Trying this with a 2.x stdlib fails because that version of `kotlin-stdlib-common` doesn't contain `.kotlin_metadata` files, only
        // `.knm` files.
        val hybridLibrary = withContext(Dispatchers.EDT) {
            project.multiRootProjectLibrary(
                classRoots = listOf(
                    TestKotlinArtifacts.kotlinStdlibLegacy1922.jarRoot,
                    TestKotlinArtifacts.kotlinStdlibCommonLegacy1922.jarRoot,
                ),
            )
        }

        val module = createModule("a").apply { addDependency(hybridLibrary) }
        val kaSourceModule = readAction { module.toKaSourceModule(KaSourceModuleKind.PRODUCTION) }

        val libraryScope = LibraryScope(project, hybridLibrary)

        val classFile = getFile("AbstractCollection.class", libraryScope)
        val libraryModule = kaModuleWithAssertion<KaLibraryModule>(classFile, contextualModule = kaSourceModule)
        assertInstanceOf<JvmPlatform>(libraryModule.targetPlatform.single())

        val metadataFile = getFile("AbstractCollection.kotlin_metadata", libraryScope)
        kaModuleWithAssertion<KaNotUnderContentRootModule>(metadataFile, contextualModule = kaSourceModule)

        assertTrue(readAction { classFile.virtualFile in libraryModule.contentScope })
        assertFalse(readAction { metadataFile.virtualFile in libraryModule.contentScope })
    }

    @Test
    fun `test knm files are ignored in a JVM library module containing common files`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See the `.kotlin_metadata` test above for the motivation. Here, we have a 2.x `kotlin-stdlib-common` which contains `.knm` files.
        val hybridLibrary = withContext(Dispatchers.EDT) {
            project.multiRootProjectLibrary(
                classRoots = listOf(
                    TestKotlinArtifacts.kotlinStdlib.jarRoot,
                    TestKotlinArtifacts.kotlinStdlibCommon.jarRoot,
                ),
            )
        }

        val module = createModule("a").apply { addDependency(hybridLibrary) }
        val kaSourceModule = readAction { module.toKaSourceModule(KaSourceModuleKind.PRODUCTION) }

        val libraryScope = LibraryScope(project, hybridLibrary)

        val classFile = getFile("AbstractCollection.class", libraryScope)
        val libraryModule = kaModuleWithAssertion<KaLibraryModule>(classFile, contextualModule = kaSourceModule)
        assertInstanceOf<JvmPlatform>(libraryModule.targetPlatform.single())

        val metadataFile = getFile("00_collections.knm", libraryScope)
        kaModuleWithAssertion<KaNotUnderContentRootModule>(metadataFile, contextualModule = kaSourceModule)

        assertTrue(readAction { classFile.virtualFile in libraryModule.contentScope })
        assertFalse(readAction { metadataFile.virtualFile in libraryModule.contentScope })
    }

    @Test
    fun `test common library is preferred over JVM and common library hybrid for knm file`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-74907. If a `.knm` file is contained in both a JVM and a common library, the common library should be returned as a module
        // of the `.knm` file.
        val hybridLibraryName = "hybrid-library"
        val hybridLibrary = withContext(Dispatchers.EDT) {
            project.multiRootProjectLibrary(
                libraryName = hybridLibraryName,
                classRoots = listOf(
                    TestKotlinArtifacts.kotlinStdlib.jarRoot,
                    TestKotlinArtifacts.kotlinStdlibCommon.jarRoot,
                ),
            )
        }

        val commonLibraryName = "common-library"
        val commonLibrary = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                libraryName = commonLibraryName,
                classesRoot = TestKotlinArtifacts.kotlinStdlibCommon.jarRoot,
            )
        }

        val module = createModule("a").apply {
            addDependency(hybridLibrary)
            addDependency(commonLibrary)
        }
        val kaSourceModule = readAction { module.toKaSourceModule(KaSourceModuleKind.PRODUCTION) }

        val libraryScope = LibraryScope(project, hybridLibrary)

        // When we get a module for the `.class` file, the JVM/common library is the only possible candidate.
        val classFile = getFile("AbstractCollection.class", libraryScope)
        val hybridLibraryModule = kaModuleWithAssertion<KaLibraryModule>(classFile, contextualModule = kaSourceModule)
        assertEquals(hybridLibraryName, hybridLibraryModule.libraryName)
        assertInstanceOf<JvmPlatform>(hybridLibraryModule.targetPlatform.single())

        // When we get a module for the `.knm` file, the common and hybrid libraries are both candidates, but the hybrid library should be
        // filtered out by the content scope check.
        val metadataFile = getFile("00_collections.knm", libraryScope)
        val commonLibraryModule = kaModuleWithAssertion<KaLibraryModule>(metadataFile, contextualModule = kaSourceModule)
        assertEquals(commonLibraryName, commonLibraryModule.libraryName)
        assertEquals(CommonPlatforms.defaultCommonPlatform, commonLibraryModule.targetPlatform)

        assertTrue(readAction { classFile.virtualFile in hybridLibraryModule.contentScope })
        assertFalse(readAction { metadataFile.virtualFile in hybridLibraryModule.contentScope })

        assertFalse(readAction { classFile.virtualFile in commonLibraryModule.contentScope })
        assertTrue(readAction { metadataFile.virtualFile in commonLibraryModule.contentScope })
    }

    @Test
    fun `test source module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        createModule(
          moduleName = "a",
          srcContentSpec = directoryContent {
            dir("one") {
              dir("two") {
                file("Main.kt", "class Main")
              }
            }
          },
          testContentSpec = directoryContent {
            dir("three") {
              file("Test.kt", "class Test")
            }
          },
        )

        assertKaModuleType<KaSourceModule>("Main.kt")
        assertKaModuleType<KaSourceModule>("Test.kt")
    }

    @Test
    fun `test KaSourceModule cache invalidation`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val main = createModule(
            moduleName = "main",
            srcContentSpec = directoryContent {
                dir("one") { file("Main.kt", "class Main") }
            }
        )

        val dependents = createSimpleSourceModules(count = 3)
        for (dependent in dependents) {
            dependent.module.addModuleDependency(main)
        }

        suspend fun doTest(
            shouldBeInvalidated: Boolean,
            shouldDependentsBeInvalidated: Boolean = shouldBeInvalidated,
            createEvent: (KaModule) -> KotlinModificationEvent,
        ) {
            doInvalidationModuleTest(
                shouldBeInvalidated,
                shouldDependentsBeInvalidated,
                getModuleByFileFromThatModule = {
                    val file = getFile("Main.kt")
                    readAction { file.getKaModuleOfType<KaSourceModule>(project, useSiteModule = null) }
                },
                getDependentModulesByCorrespondingPsiFiles = {
                    dependents.map { it.getter() }
                },
                createEvent = createEvent,
            )
        }


        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.REMOVAL) }
        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.UPDATE) }
        doTest(shouldBeInvalidated = true) { KotlinGlobalModuleStateModificationEvent }
        doTest(shouldBeInvalidated = true) { KotlinGlobalSourceModuleStateModificationEvent }

        doTest(shouldBeInvalidated = false) { KotlinModuleOutOfBlockModificationEvent(it) }
        doTest(shouldBeInvalidated = false) { KotlinGlobalScriptModuleStateModificationEvent }
        doTest(shouldBeInvalidated = false) { KotlinGlobalSourceOutOfBlockModificationEvent }
    }


    private data class ModuleWithGetterByFile(
        val module: Module,
        val getter: suspend () -> KaSourceModule,
    )

    @Test
    fun `test KaLibraryModule library cache invalidation`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val lib = withContext(Dispatchers.EDT) {
            project.projectLibrary(
                classesRoot = TestKotlinArtifacts.kotlinStdlib.jarRoot,
            )
        }

        val dependents = createSimpleSourceModules(count = 3)
        for (dependent in dependents) {
            dependent.module.addDependency(lib)
        }

        suspend fun doTest(
            shouldBeInvalidated: Boolean,
            shouldDependentsBeInvalidated: Boolean = shouldBeInvalidated,
            createEvent: (KaModule) -> KotlinModificationEvent,
        ) {
            doInvalidationModuleTest(
                shouldBeInvalidated,
                shouldDependentsBeInvalidated,
                getModuleByFileFromThatModule = {
                    readAction {
                        val file = JavaPsiFacade.getInstance(project)
                            .findClass("kotlin.Pair", GlobalSearchScope.everythingScope(project))
                            ?: error("Can't find class 'kotlin.Pair'")

                        file.getKaModuleOfType<KaLibraryModule>(project, useSiteModule = null)
                    }
                },
                getDependentModulesByCorrespondingPsiFiles = {
                    dependents.map { it.getter() }
                },
                createEvent = createEvent,
            )
        }

        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.REMOVAL) }
        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.UPDATE) }
        doTest(shouldBeInvalidated = true) { KotlinGlobalModuleStateModificationEvent }
        doTest(shouldBeInvalidated = false, shouldDependentsBeInvalidated = true) { KotlinGlobalSourceModuleStateModificationEvent }

        doTest(shouldBeInvalidated = false) { KotlinModuleOutOfBlockModificationEvent(it) }
        doTest(shouldBeInvalidated = false) { KotlinGlobalScriptModuleStateModificationEvent }
        doTest(shouldBeInvalidated = false) { KotlinGlobalSourceOutOfBlockModificationEvent }
    }

    @Test
    fun `test KaLibraryModule sdk cache invalidation`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val jdk = IdeaTestUtil.getMockJdk17("JDK")
        withContext(Dispatchers.EDT) {
            runWriteAction {
                ProjectJdkTable.getInstance().addJdk(jdk, fixture.testRootDisposable)
            }
        }
        val dependents = createSimpleSourceModules(count = 3)
        for (dependent in dependents) {
            ModuleRootModificationUtil.modifyModel(dependent.module) {
                it.sdk = jdk
                true
            }
        }

        suspend fun doTest(
            shouldBeInvalidated: Boolean,
            shouldDependentsBeInvalidated: Boolean = shouldBeInvalidated,
            createEvent: (KaModule) -> KotlinModificationEvent,
        ) {
            doInvalidationModuleTest(
                shouldBeInvalidated,
                shouldDependentsBeInvalidated,
                getModuleByFileFromThatModule = {
                    readAction {
                        val file = JavaPsiFacade.getInstance(project).findClass("java.lang.String", GlobalSearchScope.allScope(project))
                            ?: error("Can't find class 'java.lang.String'")

                        file.getKaModuleOfType<KaLibraryModule>(project, useSiteModule = null)
                    }
                },
                getDependentModulesByCorrespondingPsiFiles = {
                    dependents.map { it.getter() }
                },
                createEvent = createEvent,
            )
        }

        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.REMOVAL) }
        doTest(shouldBeInvalidated = true) { KotlinModuleStateModificationEvent(it, KotlinModuleStateModificationKind.UPDATE) }
        doTest(shouldBeInvalidated = true) { KotlinGlobalModuleStateModificationEvent }
        doTest(shouldBeInvalidated = false, shouldDependentsBeInvalidated = true) { KotlinGlobalSourceModuleStateModificationEvent }

        doTest(shouldBeInvalidated = false) { KotlinModuleOutOfBlockModificationEvent(it) }
        doTest(shouldBeInvalidated = false) { KotlinGlobalScriptModuleStateModificationEvent }
        doTest(shouldBeInvalidated = false) { KotlinGlobalSourceOutOfBlockModificationEvent }
    }

    private suspend fun createSimpleSourceModules(count: Int): List<ModuleWithGetterByFile> {
        require(count > 0) { "The count must be greater than zero" }
        return (0 until count).map { i ->
            val className = "Class$i"
            val fileName = "$className.kt"
            val module = createModule(
                moduleName = "sourceModule$i",
                srcContentSpec = directoryContent {
                    dir("one") { file(fileName, "class $className") }
                }
            )
            val getter: suspend () -> KaSourceModule = ({
                val file = getFile(fileName)
                readAction { file.getKaModuleOfType<KaSourceModule>(project, useSiteModule = null) }
            })
            ModuleWithGetterByFile(module, getter)
        }
    }


    private suspend fun doInvalidationModuleTest(
        shouldBeInvalidated: Boolean,
        shouldDependentsBeInvalidated: Boolean,
        getModuleByFileFromThatModule: suspend () -> KaModule,
        getDependentModulesByCorrespondingPsiFiles: suspend () -> List<KaModule>,
        createEvent: (KaModule) -> KotlinModificationEvent
    ) {
        val initialKaModule = getModuleByFileFromThatModule()
        assertSame(initialKaModule, getModuleByFileFromThatModule())

        val initialDependentModules = getDependentModulesByCorrespondingPsiFiles()

        val event = createEvent(initialKaModule)
        runWriteActionAndWait {
            project.publishModificationEvent(event)
        }
        val moduleAfter = getModuleByFileFromThatModule()

        fun check(initial: KaModule, after: KaModule, shouldBeInvalidated: Boolean, moduleDescription: String) {
            if (shouldBeInvalidated) {
                assertNotSame(initial, after) {
                    "Expected that ${moduleDescription} IS invalidated but they ARE the same. Event: $event. Initial module: $initial. Module after: $after"
                }
            } else {
                assertSame(initial, after) {
                    "Expected that ${moduleDescription} IS NOT invalidated but they ARE NOT the same. Event: $event. Initial module: $initial. Module after: $after"
                }
            }
        }

        check(initialKaModule, moduleAfter, shouldBeInvalidated, "main module")

        val dependentModulesAfter = getDependentModulesByCorrespondingPsiFiles()
        check(initialDependentModules.size == dependentModulesAfter.size) {
            "Expected that number of dependent modules is the same. Initial dependent modules: $initialDependentModules. Dependent modules after: $dependentModulesAfter"
        }
        for (i in initialDependentModules.indices) {
            val initial = initialDependentModules[i]
            val after = dependentModulesAfter[i]
            check(initial, after, shouldDependentsBeInvalidated, "dependent module")
        }
    }

    @Test
    fun `test different jdks attached to project modules`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val mockJdkA = IdeaTestUtil.getMockJdk17("module A JDK")
        val mockJdkB = IdeaTestUtil.getMockJdk17("module B JDK")

      withContext(Dispatchers.EDT) {
        runWriteAction {
          ProjectJdkTable.getInstance().addJdk(mockJdkA, fixture.testRootDisposable)
          ProjectJdkTable.getInstance().addJdk(mockJdkB, fixture.testRootDisposable)
        }
      }

        val moduleA = createModule(moduleName = "a", srcContentSpec = directoryContent {})
        ModuleRootModificationUtil.modifyModel(moduleA) {
            it.sdk = mockJdkA
            true
        }

        val moduleB = createModule(moduleName = "b", srcContentSpec = directoryContent {})
        ModuleRootModificationUtil.modifyModel(moduleB) {
            it.sdk = mockJdkB
            true
        }

        //a class from "jdk" which belongs to 2 order entries
        val stringClass = readAction {
            JavaPsiFacade.getInstance(project).findClasses("java.lang.String", GlobalSearchScope.allScope(project))
                // default module is created with jdk 11 and as it's un
                .find { it.containingFile.virtualFile.path.contains("1.7") }!!
        }

        val contextualModuleB = readAction { moduleB.toKaSourceModuleForProduction()!! }
        val module1 = readAction { stringClass.getKaModuleOfTypeSafe<KaLibraryModule>(project, contextualModuleB) }

        assertNotNull(module1, "KaLibraryModule not found for module B")

        val contextualModuleA = readAction { moduleA.toKaSourceModuleForProduction()!! }
        val module2 = readAction { stringClass.getKaModuleOfTypeSafe<KaLibraryModule>(project, contextualModuleA) }

        assertNotNull(module2, "KaLibraryModule not found for module A")

        assertNotSame(module1!!.openapiSdk, module2!!.openapiSdk, "Different jdks are attached to modules, but one jdk is found by search")
    }

    @Test
    fun `test that buildSrc sources belong to KaSourceModule`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        createModule(
            moduleName = "buildSrc",
            srcContentSpec = directoryContent {
              dir("main") {
                dir("kotlin") {
                  file("utils.kt", "fun callMeFromKtsFile() {}")
                }
              }
            }
        )

        createModule(
            moduleName = "utils",
            srcContentSpec = directoryContent {
              file("build.gradle.kts", "callMeFromKtsFile()")
            }
        )

        val dependency = getFile("utils.kt")
        val scriptFile = getFile("build.gradle.kts")

        assertKaModuleType<KaSourceModule>(dependency, kaModule(scriptFile))
    }

    @OptIn(KaExperimentalApi::class)
    @Test
    fun `test that script in buildSrc belong to KaScriptModule`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        createModule(
            moduleName = "buildSrc",
            srcContentSpec = directoryContent {
              file("build.gradle.kts", "")
            }
        )

        val scriptFile = getFile("build.gradle.kts")
        assertKaModuleType<KaScriptModule>(scriptFile, kaModule(scriptFile))
    }

    @Test
    fun `test module of source directory`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
              dir("one") {
                dir("two") {
                  file("Main.kt", "class Main")
                }
              }
            }
        )

        val file = getFile("Main.kt")
        val psiDirectory = readAction { file.parent as PsiDirectory }

        assertKaModuleType<KaSourceModule>(psiDirectory)
    }

    @Test
    fun `test out of content module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val dummyRoot = directoryContent { file("dummy.kt", "class A") }
            .generateInVirtualTempDir()

        val dummyVirtualFile = dummyRoot.findChild("dummy.kt")!!
        val dummyFile = readAction { PsiManager.getInstance(project).findFile(dummyVirtualFile)!! }

        assertKaModuleType<KaNotUnderContentRootModule>(dummyFile)

        createModule(
          moduleName = "m",
          resourceContentSpec = directoryContent {
            dir("wd") {
              file("resource.kt", "class B")
            }
          },
        )

        // KTIJ-26841
        assertKaModuleType<KaNotUnderContentRootModule>("resource.kt")
    }

    @Test
    fun `test dangling file module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = readAction { fixture.createDummyFile("dummy.kt", "class A") }
        assertKaModuleType<KaDanglingFileModule>(file)
    }

    @Test
    fun `test dangling script file module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val file = readAction { fixture.createDummyFile("dummy.kts", "class A") }
        assertKaModuleType<KaDanglingFileModule>(file)
    }

    @Test
    fun `test dangling file cannot be analyzed in context module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-71135.
        testDanglingFileElementCannotBeAnalyzedInContextModuleScope(
            setContextModuleExplicitly = false,
            selectElement = { it },
        )
    }

    @Test
    fun `test dangling file element cannot be analyzed in context module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-71135.
        testDanglingFileElementCannotBeAnalyzedInContextModuleScope(
            setContextModuleExplicitly = false,
            selectElement = { it.declarations.first() },
        )
    }

    @Test
    fun `test dangling file cannot be analyzed in explicit context module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        testDanglingFileElementCannotBeAnalyzedInContextModuleScope(
            setContextModuleExplicitly = true,
            selectElement = { it },
        )
    }

    @Test
    fun `test dangling file element cannot be analyzed in explicit context module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        testDanglingFileElementCannotBeAnalyzedInContextModuleScope(
            setContextModuleExplicitly = true,
            selectElement = { it.declarations.first() },
        )
    }

    private suspend fun testDanglingFileElementCannotBeAnalyzedInContextModuleScope(
        setContextModuleExplicitly: Boolean,
        selectElement: (KtFile) -> KtElement,
    ) {
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("A.kt", "class A")
                }
            }
        )
        val sourceKtFile = getFile("A.kt")
        val sourceKaModule = kaModuleWithAssertion<KaSourceModule>(sourceKtFile)

        val temporaryFile = readAction {
            val temporaryFile = KtPsiFactory.contextual(sourceKtFile).createFile("dummy.kt", "class A")
            temporaryFile.originalFile = sourceKtFile
            if (setContextModuleExplicitly) {
                temporaryFile.contextModule = sourceKaModule
            }
            temporaryFile
        }
        assertKaModuleType<KaDanglingFileModule>(temporaryFile)

        val targetElement = readAction { selectElement(temporaryFile) }

        readAction {
            analyze(sourceKaModule) {
                assertFalse(
                    targetElement.canBeAnalysed(),
                    "The dangling file element should not be analyzable in the scope of its context module.",
                )
            }
        }
    }

    @Test
    fun `test physical dangling file can be analyzed in own module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        testDanglingFileElementCanBeAnalysedInOwnModule(
            isPhysical = true,
            selectElement = { it },
        )
    }

    @Test
    fun `test physical dangling file element can be analyzed in own module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        testDanglingFileElementCanBeAnalysedInOwnModule(
            isPhysical = true,
            selectElement = { it.declarations.first() },
        )
    }

    @Test
    fun `test non-physical dangling file can be analyzed in own module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        // This test ensures that the content scope of the dangling file module also supports non-physical files.
        testDanglingFileElementCanBeAnalysedInOwnModule(
            isPhysical = false,
            selectElement = { it },
        )
    }

    @Test
    fun `test non-physical dangling file element can be analyzed in own module scope`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // See KT-83777.
        // This test ensures that the content scope of the dangling file module also supports non-physical files.
        testDanglingFileElementCanBeAnalysedInOwnModule(
            isPhysical = false,
            selectElement = { it.declarations.first() },
        )
    }

    private suspend fun testDanglingFileElementCanBeAnalysedInOwnModule(
        isPhysical: Boolean,
        selectElement: (KtFile) -> KtElement,
    ) {
        createModule(
            moduleName = "a",
            srcContentSpec = directoryContent {
                dir("one") {
                    file("A.kt", "class A")
                }
            }
        )
        val sourceKtFile = getFile("A.kt")
        assertKaModuleType<KaSourceModule>(sourceKtFile)

        val temporaryFile = readAction {
            val temporaryFile = KtPsiFactory.contextual(sourceKtFile, eventSystemEnabled = isPhysical).createFile("dummy.kt", "class A")
            temporaryFile.originalFile = sourceKtFile
            temporaryFile
        }

        val danglingFileKaModule = kaModuleWithAssertion<KaDanglingFileModule>(temporaryFile)

        val targetElement = readAction { selectElement(temporaryFile) }

        readAction {
            analyze(danglingFileKaModule) {
                val physicalText = if (isPhysical) "physical" else "non-physical"
                assertTrue(
                    targetElement.canBeAnalysed(),
                    "The $physicalText dangling file element should be analyzable in the scope of its own module.",
                )
            }
        }
    }

    @OptIn(KaExperimentalApi::class)
    @Test
    fun `test script module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val dummyRoot = directoryContent { file("dummy.kts", "class A") }
            .generateInVirtualTempDir()

        val dummyVirtualFile = dummyRoot.findChild("dummy.kts")!!
        val dummyFile = readAction { PsiManager.getInstance(project).findFile(dummyVirtualFile)!! }

        assertKaModuleType<KaScriptModule>(dummyFile)

        createModule(
          moduleName = "m",
          resourceContentSpec = directoryContent {
            dir("wd") {
              file("myScript.kts", "class B")
            }
          },
        )

        assertKaModuleType<KaScriptModule>("myScript.kts")
    }

    @Test
    fun `test compiled script class always belongs to KaLibraryModule`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val fileStructure = directoryContent {
            dir("test") {
                file("A.kts",
                     """
                     fun foo() = 42
                     foo()
                 """.trimIndent()
                )
            }

            dir("toCompile") {
                file("Simple.kts", "class Simple {}")
            }

            dir("compiled") {
            }
        }

        val rootFile = fileStructure.generateInVirtualTempDir()
        val scriptModule = createModule(moduleName ="scriptA", resourceContentSpec = fileStructure)
        val compiledScriptsDirectory = rootFile.findChild("compiled")!!

        val scriptFile = VfsUtil.virtualToIoFile(rootFile.findFile("toCompile/Simple.kts")!!)
        /*
        To store compiled script artifacts,
        one should use 'KotlinCompilerStandalone' directly.
         */
        compiledScriptsDirectory.compileScriptsIntoDirectory(listOf(scriptFile))
        compiledScriptsDirectory.refresh(false, true)

        withContext(Dispatchers.EDT) {
            moduleLibrary(
                scriptModule,
                libraryName = "libWithCompiledScripts",
                classesRoot = compiledScriptsDirectory,
            )
        }

        val scriptKtFile = getFile("A.kts") as KtFile
        val scriptPsiFile = readAction { scriptKtFile.script as KtScript }
        val compiledScriptPsiFile = getFile("Simple.class")

        assertKaModuleType<KaLibraryModuleImpl>(
            compiledScriptPsiFile,
            kaModule(scriptPsiFile)
        )
        assertKaModuleType<KaLibraryModuleImpl>(
            compiledScriptPsiFile
        )
    }

    @Test
    fun `test element to library mapping consistency with contextual library module`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val firstStdlibLibrary = withContext(Dispatchers.EDT) {
            project.projectLibrary(
              "kotlin-stdlib-first",
              TestKotlinArtifacts.kotlinStdlib.jarRoot,
              TestKotlinArtifacts.kotlinStdlibSources.jarRoot
            )
        }

        val secondStdlibLibrary = withContext(Dispatchers.EDT) {
            project.projectLibrary(
              "kotlin-stdlib-second",
              TestKotlinArtifacts.kotlinStdlib.jarRoot,
              TestKotlinArtifacts.kotlinStdlibSources.jarRoot
            )
        }

        val kotlinReflectLibrary = withContext(Dispatchers.EDT) {
            project.projectLibrary(
              "kotlin-reflect",
              TestKotlinArtifacts.kotlinReflect.jarRoot,
              TestKotlinArtifacts.kotlinReflectSources.jarRoot
            )
        }

        val firstModule = createModule("first").apply { addDependency(firstStdlibLibrary) }
        val secondModule = createModule("second").apply { addDependency(secondStdlibLibrary) }
        val thirdModule = createModule("third").apply { addDependency(kotlinReflectLibrary) }

        suspend fun testClassModule(
            className: String,
            module: Module,
            expectedLibrary: Library,
            contextLibrary: Library = expectedLibrary,
        ) {
            val expectedLibraryKtModule = expectedLibrary.toKaModule()
            val expectedLibrarySourceKtModule = expectedLibraryKtModule.librarySources!!

            val contextLibraryKtModule = contextLibrary.toKaModule()
            val contextLibrarySourceKtModule = contextLibraryKtModule.librarySources!!

            readAction {
                val javaLightClass = JavaPsiFacade.getInstance(project)
                    .findClass(className, GlobalSearchScope.moduleWithLibrariesScope(module)) as KtLightClass

                val kotlinDecompiledClass = javaLightClass.kotlinOrigin!!
                assert(kotlinDecompiledClass.containingKtFile.isCompiled)

                val actualLibraryKtModule = KotlinProjectStructureProvider.Companion.getModule(
                    project,
                    kotlinDecompiledClass,
                    useSiteModule = contextLibraryKtModule,
                )

                assertEquals(expectedLibraryKtModule, actualLibraryKtModule)

                val kotlinSourceClass = service<KotlinDeclarationNavigationPolicy>().getNavigationElement(kotlinDecompiledClass)
                assertFalse(kotlinSourceClass.containingKtFile.isCompiled)

                val actualLibrarySourceKtModule = KotlinProjectStructureProvider.Companion.getModule(
                    project,
                    kotlinSourceClass,
                    useSiteModule = contextLibrarySourceKtModule,
                )

                assertEquals(expectedLibrarySourceKtModule, actualLibrarySourceKtModule)
            }
        }

        testClassModule("kotlin.KotlinVersion", firstModule, firstStdlibLibrary)
        testClassModule("kotlin.KotlinVersion", secondModule, secondStdlibLibrary)
        testClassModule("kotlin.reflect.full.IllegalCallableAccessException", thirdModule, kotlinReflectLibrary)

        // Passing a wrong contextual module
        testClassModule("kotlin.reflect.full.IllegalCallableAccessException", thirdModule, kotlinReflectLibrary, firstStdlibLibrary)
    }

    private suspend fun Library.toKaModule(): KaLibraryModule {
        return readAction { toKaLibraryModules(project).single() }
    }

    private suspend inline fun <reified T : Any> assertKaModuleType(element: PsiElement, contextualModule: KaModule? = null) {
      assertInstanceOf<T>(kaModule(element, contextualModule))
    }

    private suspend fun kaModule(
      element: PsiElement,
      contextualModule: KaModule? = null,
    ): KaModule = readAction { KotlinProjectStructureProvider.Companion.getModule(project, element, useSiteModule = contextualModule) }

    private suspend inline fun <reified T : KaModule> kaModuleWithAssertion(
      element: PsiElement,
      contextualModule: KaModule? = null
    ): T = assertInstanceOf<T>(readAction {
        KotlinProjectStructureProvider.getModule(
            project,
            element,
            useSiteModule = contextualModule,
        )
    })

    private suspend inline fun <reified T : Any> assertKaModuleType(fileName: String) {
        val file = getFile(fileName)
        assertKaModuleType<T>(file)
    }

    private suspend fun getFile(
      name: String,
      scope: GlobalSearchScope = GlobalSearchScope.everythingScope(project),
    ): PsiFile = readAction { findFile(name, scope) } ?: error("File $name is not found")

    private fun findFile(name: String, scope: GlobalSearchScope): PsiFile? {
        val fileType = FileTypeRegistry.getInstance().getFileTypeByFileName(name)
        val processor = object : CommonProcessors.FindProcessor<VirtualFile?>() {
            override fun accept(t: VirtualFile?): Boolean = t?.nameSequence == name
        }

        FileTypeIndex.processFiles(fileType, processor, scope)
        return processor.foundValue?.toPsiFile(project)
    }

    private fun createModule(
      moduleName: String,
      srcContentSpec: DirectoryContentSpec? = null,
      testContentSpec: DirectoryContentSpec? = null,
      resourceContentSpec: DirectoryContentSpec? = null,
    ): Module {
        val module = fixture.createModule(fixture.createTempVirtualDir().toNioPath().resolve("$moduleName.iml"))
        if (srcContentSpec != null) {
            val srcRoot = srcContentSpec.generateInVirtualTempDir()
            PsiTestUtil.addSourceContentToRoots(/* module = */ module, /* vDir = */ srcRoot, /* testSource = */ false)
        }

        if (testContentSpec != null) {
            val testRoot = testContentSpec.generateInVirtualTempDir()
            PsiTestUtil.addSourceContentToRoots(/* module = */ module, /* vDir = */ testRoot, /* testSource = */ true)
        }

        if (resourceContentSpec != null) {
            val resourceRoot = resourceContentSpec.generateInVirtualTempDir()
            PsiTestUtil.addResourceContentToRoots(/* module = */ module, /* vDir = */ resourceRoot, /* testResource = */ false)
        }

        return module
    }
}
