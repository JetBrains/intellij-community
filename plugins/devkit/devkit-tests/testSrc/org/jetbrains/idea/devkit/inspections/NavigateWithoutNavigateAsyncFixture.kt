// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.idea.devkit.inspections.quickfix.LightDevKitInspectionFixture
import org.jetbrains.idea.devkit.inspections.quickfix.lightDevKitInspectionFixture

/**
 * Creates a [LightDevKitInspectionFixture] for one test. Declare it as an instance field.
 *
 * [fileExtension] is the extension of the test data files. [basePath] is the test data path under the community directory.
 * The fixture enables [NavigateWithoutNavigateAsyncInspection]. The project has the stubs of the navigation classes.
 */
fun navigateWithoutNavigateAsyncFixture(
  projectFixture: TestFixture<LightJavaProject>,
  fileExtension: String,
  basePath: String,
): TestFixture<LightDevKitInspectionFixture> = testFixture("navigateWithoutNavigateAsyncFixture") {
  val devKit = lightDevKitInspectionFixture(projectFixture, fileExtension, basePath).init()
  val fixture = devKit.fixture
  fixture.enableInspections(NavigateWithoutNavigateAsyncInspection())
  fixture.addClass("""
    package com.intellij.openapi.fileEditor;
    public class OpenFileDescriptor {
      public void navigate(boolean requestFocus) {}
    }
  """.trimIndent())
  fixture.addClass("""
    package com.intellij.pom;
    public interface StatePreservingNavigatable {
      void navigate(boolean requestFocus, boolean preserveState);
    }
  """.trimIndent())
  if (fileExtension == "kt") {
    fixture.addFileToProject("com/intellij/platform/ide/navigation/AsyncNavigatable.kt", """
      package com.intellij.platform.ide.navigation

      interface AsyncNavigatable {
        suspend fun navigateAsync(options: Any)
      }
    """.trimIndent())
  }
  else {
    // the JVM signature of the suspending function
    fixture.addClass("""
      package com.intellij.platform.ide.navigation;
      public interface AsyncNavigatable {
        Object navigateAsync(Object options, Object continuation);
      }
    """.trimIndent())
  }
  initialized(devKit) {}
}
