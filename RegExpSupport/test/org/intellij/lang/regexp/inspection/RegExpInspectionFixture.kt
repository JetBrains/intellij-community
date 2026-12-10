// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection

import com.intellij.codeHighlighting.HighlightDisplayLevel
import com.intellij.codeInsight.daemon.HighlightDisplayKey
import com.intellij.codeInspection.InspectionWrapperUtil
import com.intellij.codeInspection.InspectionsBundle
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.profile.codeInspection.ProjectInspectionProfileManager
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.intellij.lang.annotations.Language
import org.intellij.lang.regexp.RegExpFileType
import org.jetbrains.annotations.TestOnly
import java.util.function.Function
import java.util.function.Supplier

/**
 * Creates a [RegExpInspectionFixture] on the module of [projectFixture].
 * [projectFixture] must come from `sharedCodeInsightProjectFixture()`. Declare it as a static field.
 * Declare the result as an instance field, so that each test gets its own fixture.
 *
 * The fixture calls [inspection] for each check, and each call must return a new inspection.
 */
@TestOnly
fun regExpInspectionFixture(
  projectFixture: TestFixture<Project>,
  inspection: Supplier<out LocalInspectionTool>,
): TestFixture<RegExpInspectionFixture> =
  regExpInspectionFixture(projectFixture, Function { inspection.get() })

/**
 * Creates a [RegExpInspectionFixture] on the module of [projectFixture].
 * [projectFixture] must come from `sharedCodeInsightProjectFixture()`. Declare it as a static field.
 * Declare the result as an instance field, so that each test gets its own fixture.
 *
 * The fixture calls [inspection] with the name of the test method without the `test` prefix for each check.
 * Each call must return a new inspection.
 */
@TestOnly
fun regExpInspectionFixture(
  projectFixture: TestFixture<Project>,
  inspection: Function<String, out LocalInspectionTool>,
): TestFixture<RegExpInspectionFixture> = testFixture("regExpInspectionFixture") { context ->
  val fixture = sharedCodeInsightFixture(projectFixture).init()
  val testName = context.testName
  initialized(RegExpInspectionFixture(fixture) { inspection.apply(testName) }) {}
}

/**
 * Checks the highlighting and the quick fixes of a RegExp inspection.
 * Call a member from a background thread. The [CodeInsightTestFixture] takes the EDT calls that it needs.
 */
@TestOnly
class RegExpInspectionFixture internal constructor(
  val fixture: CodeInsightTestFixture,
  private val inspectionFactory: () -> LocalInspectionTool,
) {
  fun highlightTest(@Language("RegExp") code: String) {
    highlightTest(code, RegExpFileType.INSTANCE)
  }

  fun highlightTest(@Language("RegExp") code: String, fileType: FileType) {
    val inspection = inspectionFactory()
    fixture.enableInspections(inspection)
    val displayKey = HighlightDisplayKey.find(inspection.shortName)
    if (displayKey != null) {
      val project = fixture.project
      val currentProfile = ProjectInspectionProfileManager.getInstance(project).currentProfile
      val errorLevel = currentProfile.getErrorLevel(displayKey, null)
      if (errorLevel == HighlightDisplayLevel.DO_NOT_SHOW) {
        currentProfile.setErrorLevel(displayKey, HighlightDisplayLevel.WARNING, project)
      }
    }
    fixture.configureByText(fileType, code)
    fixture.testHighlighting()
  }

  fun quickfixTest(@Language("RegExp") before: String, @Language("RegExp") after: String, hint: String) {
    quickfixTest(before, after, hint, RegExpFileType.INSTANCE)
  }

  fun quickfixTest(@Language("RegExp") before: String, @Language("RegExp") after: String, hint: String, fileType: FileType) {
    highlightTest(before, fileType)
    fixture.launchAction(fixture.findSingleIntention(hint))
    fixture.checkResult(after)
  }

  fun quickfixAllTest(@Language("RegExp") before: String, @Language("RegExp") after: String) {
    val inspection = inspectionFactory()
    quickfixTest(before, after, InspectionsBundle.message("fix.all.inspection.problems.in.file",
                                                          InspectionWrapperUtil.wrapTool(inspection).displayName))
  }
}
