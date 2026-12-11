// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject.model

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.writeText
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.model.internal.workspaceBridge.PY_PROJECT_MODEL_OWNS_MODULES_KEY
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.utils.vfs.createDirectory
import com.intellij.workspaceModel.ide.toPath
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Tests for pyproject.toml module naming: duplicate name resolution with `@N` suffixes,
 * rename propagation, and interaction with non-Python modules.
 */
internal abstract class PyProjectTomlNamingTest {

  private val f by pyProjectTomlSyncFixture()

  @Test
  fun `duplicate project names get sequential suffixes`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("a").writePyprojectTomlWithProject("dup")
      f.root.createDirectory("b").writePyprojectTomlWithProject("dup")
      f.root.createDirectory("c").writePyprojectTomlWithProject("dup")
    }

    f.reloadProject()

    f.assertProjectStructure(
      ExpectedModule("dup", contentRoot = "a"),
      ExpectedModule("dup@1", contentRoot = "b"),
      ExpectedModule("dup@2", contentRoot = "c"),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  @Test
  fun `adding duplicate modules on re-sync does not crash`(): Unit = timeoutRunBlocking(30.seconds) {
    // Initial sync: two modules with unique names
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("first").writePyprojectTomlWithProject("lib")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("lib", contentRoot = "first"), ExpectedModule("root", contentRoot = "."))

    // Add two more modules with the same name as the existing one
    edtWriteAction {
      f.root.createDirectory("second").writePyprojectTomlWithProject("lib")
      f.root.createDirectory("third").writePyprojectTomlWithProject("lib")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("lib", contentRoot = "first"),
      ExpectedModule("lib@1", contentRoot = "second"),
      ExpectedModule("lib@2", contentRoot = "third"),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  @Test
  fun `renaming a module via pyproject name change works`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("sub").writePyprojectTomlWithProject("old-name")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("old-name", contentRoot = "sub"), ExpectedModule("root", contentRoot = "."))

    // Rename the sub-module via pyproject.toml
    edtWriteAction {
      f.root.findChild("sub")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"new-name\"")
    }

    f.reloadProject()
    // Outside PyCharm the model renames no module.
    val renamed = if (f.mode == ModuleSyncMode.KEEPING) "old-name" else "new-name"
    f.assertProjectStructure(ExpectedModule(renamed, contentRoot = "sub"), ExpectedModule("root", contentRoot = "."))
  }

  @Test
  fun `renaming a module to an existing duplicate name gets suffix`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("a").writePyprojectTomlWithProject("alpha")
      f.root.createDirectory("b").writePyprojectTomlWithProject("beta")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("alpha", contentRoot = "a"),
      ExpectedModule("beta", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Change beta's name to "alpha" — "alpha" is taken, so dir b gets "alpha@1"
    edtWriteAction {
      f.root.findChild("b")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"alpha\"")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("alpha", contentRoot = "a"),
      ExpectedModule(if (f.mode == ModuleSyncMode.KEEPING) "beta" else "alpha@1", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  @Test
  fun `renaming sub-module to match root module name gets suffix`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("pythonproject13")
      f.root.createDirectory("second").writePyprojectTomlWithProject("pythonproject13x")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("pythonproject13", contentRoot = "."),
                             ExpectedModule("pythonproject13x", contentRoot = "second"))

    // Change sub-module to same name as root — "pythonproject13" is taken, gets suffix
    edtWriteAction {
      f.root.findChild("second")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"pythonproject13\"")
    }

    f.reloadProject()
    f.assertProjectStructure(ExpectedModule("pythonproject13", contentRoot = "."),
                             ExpectedModule(if (f.mode == ModuleSyncMode.KEEPING) "pythonproject13x" else "pythonproject13@1", contentRoot = "second"))
  }

  /**
   * Swapping [project].name values (A->B, B->A) gives both modules @1 suffixes in the first build, because each target
   * name is taken by another module. The same sync builds once more and drops them (PY-94839).
   */
  @Test
  fun `swapping module names produces suffixes`(): Unit = timeoutRunBlocking(30.seconds) {
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("a").writePyprojectTomlWithProject("alpha")
      f.root.createDirectory("b").writePyprojectTomlWithProject("beta")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("alpha", contentRoot = "a"),
      ExpectedModule("beta", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Swap names: each target is taken, so the first build gives both an @1 suffix, and the second build drops it
    edtWriteAction {
      f.root.findChild("a")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"beta\"")
      f.root.findChild("b")!!.findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"alpha\"")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule(if (f.mode == ModuleSyncMode.KEEPING) "beta" else "alpha", contentRoot = "b"),
      ExpectedModule(if (f.mode == ModuleSyncMode.KEEPING) "alpha" else "beta", contentRoot = "a"),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  /**
   * Covers assignNames branch #8: an existing `name@N` suffix is dropped when the clean name
   * is no longer contested (no duplicates and not in usedNames).
   *
   * The first build after the rename keeps the suffix, because the old "dup" name is still in allModuleNames. The same
   * sync builds once more and drops it (PY-94839). A later sync changes nothing.
   */
  @Test
  fun `suffix dropped when duplicates resolved`(): Unit = timeoutRunBlocking(30.seconds) {
    // Initial sync: root + two entries named "dup"
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("a").writePyprojectTomlWithProject("dup")
      f.root.createDirectory("b").writePyprojectTomlWithProject("dup")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("dup", contentRoot = "a"),
      ExpectedModule("dup@1", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Rename whichever entry got the clean "dup" name to "other"
    val snapshot = f.project.workspaceModel.currentSnapshot
    val dupModule = snapshot.resolve(ModuleId("dup"))!!
    val dupContentRoot = dupModule.contentRoots.single().url.toPath()
    edtWriteAction {
      VirtualFileManager.getInstance().findFileByNioPath(dupContentRoot)!!
        .findChild(PY_PROJECT_TOML)!!.writeText("[project]\nname = \"other\"")
    }

    // The second build of the sync drops the suffix, because "dup" is free after the first one.
    f.reloadProject()
    // Outside PyCharm the model renames no module, so both keep their first names.
    val keeping = f.mode == ModuleSyncMode.KEEPING
    f.assertProjectStructure(
      ExpectedModule(if (keeping) "dup@1" else "dup", contentRoot = "b"),
      ExpectedModule(if (keeping) "dup" else "other", contentRoot = "a"),
      ExpectedModule("root", contentRoot = "."),
    )

    // A later sync keeps the names
    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule(if (keeping) "dup@1" else "dup", contentRoot = "b"),
      ExpectedModule(if (keeping) "dup" else "other", contentRoot = "a"),
      ExpectedModule("root", contentRoot = "."),
    )
  }

  /**
   * Covers assignNames branch #3: a new Python entry whose natural name clashes with a
   * pre-existing non-Python module gets an `@N` suffix.
   */
  @Test
  fun `new entry name clashes with non-Python module`(): Unit = timeoutRunBlocking(30.seconds) {
    f.addNonPyprojectModule("lib", "javalib", JAVA)

    // Sync with one pyproject.toml also named "lib"
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("lib")
    }

    f.reloadProject()

    // Java module keeps "lib", Python module gets "lib@1"
    f.assertProjectStructure(ExpectedModule("lib", type = JAVA, contentRoot = "javalib"), ExpectedModule("lib@1", contentRoot = "."))
  }

  /**
   * Covers assignNames branch #7: an existing `name@N` suffix is preserved when the clean name
   * is contested by a non-Python module (name in usedNames from the Java module).
   */
  @Test
  fun `suffix preserved when name contested by non-Python module`(): Unit = timeoutRunBlocking(30.seconds) {
    f.addNonPyprojectModule("lib", "javalib", JAVA)

    // Initial sync: root + two pyproject entries named "lib"
    edtWriteAction {
      f.root.writePyprojectTomlWithProject("root")
      f.root.createDirectory("a").writePyprojectTomlWithProject("lib")
      f.root.createDirectory("b").writePyprojectTomlWithProject("lib")
    }

    f.reloadProject()
    f.assertProjectStructure(
      ExpectedModule("lib", type = JAVA, contentRoot = "javalib"),
      ExpectedModule("lib@1", contentRoot = "a"),
      ExpectedModule("lib@2", contentRoot = "b"),
      ExpectedModule("root", contentRoot = "."),
    )

    // Remove one pyproject.toml
    edtWriteAction {
      f.root.findChild("b")!!.findChild(PY_PROJECT_TOML)!!.delete(this)
    }

    // Re-sync: suffix preserved on remaining Python module because "lib" is still
    // taken by the Java module (in usedNames from allModuleNames)
    f.reloadProject()
    // Outside PyCharm the module of the removed pyproject.toml stays, without what the model added.
    val kept = listOfNotNull(ExpectedModule("lib@2", type = PYTHON, contentRoot = "b").takeIf { f.mode == ModuleSyncMode.KEEPING })
    f.assertProjectStructure(
      ExpectedModule("lib", type = JAVA, contentRoot = "javalib"),
      ExpectedModule("lib@1", contentRoot = "a"),
      ExpectedModule("root", contentRoot = "."),
      *kept.toTypedArray(),
    )
  }
}

@TestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "true")
internal class PyProjectTomlNamingOwningTest : PyProjectTomlNamingTest()

@TestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "false")
internal class PyProjectTomlNamingKeepingTest : PyProjectTomlNamingTest()
