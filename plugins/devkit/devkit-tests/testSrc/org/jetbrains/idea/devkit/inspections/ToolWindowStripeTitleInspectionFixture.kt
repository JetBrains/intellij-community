// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.intellij.lang.annotations.Language

/**
 * The fixture of the [ToolWindowStripeTitleInspection] tests. Create it with [toolWindowStripeTitleInspectionFixture].
 *
 * The project has the stubs of `JBList`, `Attribute`, `ToolWindowEP` and `ToolWindow`, and a descriptor that declares
 * the `toolWindow` extension point. The fixture enables the inspection.
 */
class ToolWindowStripeTitleInspectionFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
) {
  /** The fixture creates the JPS module that holds the descriptor, so its name is not a literal. */
  val moduleName: String get() = fixture.module.name

  /**
   * Adds the file [path] with [text] to the project.
   */
  fun addFile(path: String, @Language("") text: String): VirtualFile = fixture.addFileToProject(path, text).virtualFile

  /**
   * Adds the factory class file [path] with [text].
   * The inspection reads the body of the factory class. The fixture forbids the tree of any file except the checked one,
   * and it cannot allow a single file, so this allows all files.
   */
  fun addFactory(path: String, @Language("") text: String) {
    fixture.allowTreeAccessForAllFiles()
    addFile(path, text)
  }
}

/**
 * Creates a [ToolWindowStripeTitleInspectionFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path.
 */
fun toolWindowStripeTitleInspectionFixture(testDataPath: String): TestFixture<ToolWindowStripeTitleInspectionFixture> =
  testFixture("toolWindowStripeTitleInspectionFixture") {
    val fixture = javaModuleCodeInsightFixture(testDataPath).init()
    // DevKit recognizes a plugin project by this class, see PsiUtil.IDE_PROJECT_MARKER_CLASS.
    fixture.addClass("package com.intellij.ui.components; public class JBList {}")
    // DOM takes the allowed attributes from the bean. Without the annotations, it reports its own problems.
    fixture.addClass("package com.intellij.util.xmlb.annotations; public @interface Attribute { String value() default \"\"; }")
    fixture.addClass(
      """
      package com.intellij.openapi.wm;
      import com.intellij.util.xmlb.annotations.Attribute;
      public class ToolWindowEP {
        @Attribute public String id;
        @Attribute public String factoryClass;
      }
      """.trimIndent()
    )
    // The inspection counts only the calls that resolve to these methods.
    fixture.addClass(
      """
      package com.intellij.openapi.wm;
      public interface ToolWindow {
        String getStripeTitle();
        void setStripeTitle(String title);
        void setStripeTitleProvider(java.util.function.Supplier<String> title);
        void setStripeShortTitleProvider(java.util.function.Supplier<String> title);
      }
      """.trimIndent()
    )
    val stripeTitle = ToolWindowStripeTitleInspectionFixture(fixture)
    // An id-less descriptor declares the extension point under the 'com.intellij' prefix.
    stripeTitle.addFile(
      "META-INF/extensionPoints.xml", """
      <idea-plugin>
        <extensionPoints>
          <extensionPoint name="toolWindow" beanClass="com.intellij.openapi.wm.ToolWindowEP"/>
        </extensionPoints>
      </idea-plugin>
      """.trimIndent()
    )
    fixture.enableInspections(ToolWindowStripeTitleInspection())
    initialized(stripeTitle) {}
  }
