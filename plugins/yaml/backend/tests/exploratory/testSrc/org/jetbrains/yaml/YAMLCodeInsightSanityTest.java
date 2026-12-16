// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.CheckHighlighterConsistency;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.Test;

import java.util.function.Function;
import java.util.function.Supplier;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;

@SkipSlowTestLocally
@TestApplication
public class YAMLCodeInsightSanityTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testIncrementalHighlighterUpdate() {
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(actionsOnYamlFiles(CheckHighlighterConsistency.randomEditsWithHighlighterChecks)));
  }

  @Test
  public void testReparse() {
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(actionsOnYamlFiles(MadTestingUtil::randomEditsWithReparseChecks)));
  }

  @NotNull
  private Supplier<MadTestingAction> actionsOnYamlFiles(Function<? super PsiFile, ? extends Generator<? extends MadTestingAction>> fileActions) {
    return MadTestingUtil.actionsOnFileContents(codeInsightFixture.get(),
                                                PathManager.getHomePath(),
                                                f -> FileTypeManager.getInstance().getFileTypeByFileName(f.getName()) == YAMLFileType.YML,
                                                fileActions);
  }
}
