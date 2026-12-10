// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection.custom;

import com.intellij.analysis.AnalysisScope;
import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.find.FindModel.SearchContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.InspectionTestUtil;
import com.intellij.testFramework.InspectionsKt;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.impl.GlobalInspectionContextForTests;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community")
public class CustomRegExpInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private CodeInsightTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
    myFixture.enableInspections(CustomRegExpInspection.class);
  }

  @Test
  public void testFixAllIntention() {
    configureCustomRegExpInspection("override->overwrite", "override", "overwrite");
    
    myFixture.configureByText("dummy.txt","""
                                <warning descr="override->overwrite">override</warning>
                                <warning descr="override->overwrite">override</warning>
                                <warning descr="override->overwrite"><caret>override</warning>
                                overbite
                                """);
    myFixture.testHighlighting(true, true, true);

    myFixture.checkPreviewAndLaunchAction(myFixture.findSingleIntention("Fix all 'override->overwrite' problems in file"));
    myFixture.checkResult("""
                            overwrite
                            overwrite
                            overwrite
                            overbite
                            """);
  }

  @Test
  public void testMultipleCustomInspections() {
    CustomRegExpInspection inspection = configureCustomRegExpInspection("one", "one", null);

    RegExpInspectionConfiguration two = new RegExpInspectionConfiguration("two");
    two.addPattern(new RegExpInspectionConfiguration.InspectionPattern("two", null, 0, SearchContext.ANY, null));
    inspection.addConfiguration(two);
    // configuration "two" is not yet added to the inspection profile
    myFixture.configureByText("dummy.txt", """
      <warning descr="one">one</warning>
      two
      three
      """);
    myFixture.testHighlighting(true, true, true);

    Project project = myFixture.getProject();
    InspectionProfileImpl profile = InspectionProfileManager.getInstance(project).getCurrentProfile();
    CustomRegExpInspection.addInspectionToProfile(project, profile, two);
    myFixture.configureByText("dummy.txt", """
      <warning descr="one">one</warning>
      <warning descr="two">two</warning>
      three
      """);
    myFixture.testHighlighting(true, true, true);
  }

  @Test
  public void testBatchInspectionTree() {
    configureCustomRegExpInspection("one", "one", null);
    CustomRegExpInspection inspection = configureCustomRegExpInspection("two", "two", null);

    @NotNull InspectionToolWrapper<?, ?> toolWrapper = new LocalInspectionToolWrapper(inspection);
    List<LocalInspectionToolWrapper> children = inspection.getChildren();
    String path = "RegExpSupport/testData/inspections/custom";
    VirtualFile sourceDir = myFixture.copyDirectoryToProject(new File(path, "src").getPath(), "");
    AnalysisScope scope = new AnalysisScope(ReadAction.compute(() -> myFixture.getPsiManager().findDirectory(sourceDir)));
    GlobalInspectionContextForTests context = InspectionsKt.createGlobalContextForTool(scope, myFixture.getProject(), List.of(toolWrapper));
    EdtTestUtil.runInEdtAndWait(() -> InspectionTestUtil.runTool(toolWrapper, scope, context));
    InspectionTestUtil.compareToolResults(context, false, new File(myFixture.getTestDataPath(), path).getPath(), 
                                          List.of(children.get(0), children.get(1))); // check results come from children
  }

  private CustomRegExpInspection configureCustomRegExpInspection(String name, String pattern, String replacement) {
    Project project = myFixture.getProject();
    InspectionProfileImpl profile = InspectionProfileManager.getInstance(project).getCurrentProfile();
    CustomRegExpInspection inspection = CustomRegExpInspection.getCustomRegExpInspection(profile);

    RegExpInspectionConfiguration one = new RegExpInspectionConfiguration(name);
    one.addPattern(new RegExpInspectionConfiguration.InspectionPattern(pattern, null, 0, SearchContext.ANY, replacement));
    inspection.addConfiguration(one);
    CustomRegExpInspection.addInspectionToProfile(project, profile, one);
    return inspection;
  }
}