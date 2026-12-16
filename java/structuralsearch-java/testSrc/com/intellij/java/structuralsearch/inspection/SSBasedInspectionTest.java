// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.structuralsearch.inspection;

import com.intellij.analysis.AnalysisScope;
import com.intellij.codeHighlighting.HighlightDisplayLevel;
import com.intellij.codeInsight.daemon.HighlightDisplayKey;
import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.InspectionEngine;
import com.intellij.codeInspection.InspectionProfile;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.RedundantSuppressInspection;
import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper;
import com.intellij.codeInspection.ex.InspectionProfileImpl;
import com.intellij.codeInspection.ex.InspectionProfileKt;
import com.intellij.codeInspection.ex.InspectionProfileWrapper;
import com.intellij.codeInspection.ex.InspectionToolWrapper;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.codeInspection.ex.ToolsImpl;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.bazel.runfiles.BazelLabel;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.psi.PsiFile;
import com.intellij.structuralsearch.MatchOptions;
import com.intellij.structuralsearch.inspection.SSBasedInspection;
import com.intellij.structuralsearch.inspection.StructuralSearchProfileActionProvider;
import com.intellij.structuralsearch.plugin.replace.ui.ReplaceConfiguration;
import com.intellij.structuralsearch.plugin.ui.Configuration;
import com.intellij.structuralsearch.plugin.ui.SearchConfiguration;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.InspectionTestUtil;
import com.intellij.testFramework.InspectionsKt;
import com.intellij.testFramework.PerformanceUnitTest;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.fixtures.impl.GlobalInspectionContextForTests;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.tools.ide.metrics.benchmark.Benchmark;
import com.intellij.util.PairProcessor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.intellij.java.structuralsearch.inspection.SsBasedInspectionFixtureKt.ssBasedInspectionFixture;
import static com.intellij.java.structuralsearch.inspection.SsBasedInspectionFixtureKt.ssBasedInspectionProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class SSBasedInspectionTest {
  private static final TestFixture<LightJavaProject> projectFixture = ssBasedInspectionProjectFixture();
  private final TestFixture<SSBasedInspectionFixture> inspectionFixture = ssBasedInspectionFixture(projectFixture, getTestDataPath(), ".java");

  @Test
  public void testExpressionStatement() {
    doTest("File.createTempFile($p1$, $p2$)", "Forbid File.createTempFile");
  }

  @Test
  public void testTwoStatementPattern() {
    SearchConfiguration configuration = new SearchConfiguration();
    configuration.setName("silly null check");
    configuration.setSuppressId("SillyNullCheck");
    final MatchOptions matchOptions = configuration.getMatchOptions();
    matchOptions.setFileType(JavaFileType.INSTANCE);
    matchOptions.fillSearchCriteria("""
             $field$ = $something$;
             if ($field$ == null) {
                  throw new $Exception$($msg$);
             }""");
    inspectionFixture.get().inspectionTest(configuration, HighlightDisplayLevel.ERROR);
    inspectionFixture.get().quickFixTest("Suppress for statement");
  }
  
  @Test
  public void testRedundantSuppress() {
    final Configuration configuration = new ReplaceConfiguration();
    configuration.setName("println");
    configuration.setSuppressId("println");

    final MatchOptions matchOptions = configuration.getMatchOptions();
    matchOptions.setFileType(JavaFileType.INSTANCE);
    matchOptions.fillSearchCriteria("System.out.println();");
    configuration.getReplaceOptions().setReplacement("System.out.print('\\n');");

    LightJavaCodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    Project project = myFixture.getProject();
    InspectionProfileImpl profile = InspectionProfileManager.getInstance(project).getCurrentProfile();
    StructuralSearchProfileActionProvider.createNewInspection(configuration, project, profile);
    @NotNull InspectionToolWrapper<?, ?> redundantSuppressInspection = new GlobalInspectionToolWrapper(new RedundantSuppressInspection());

    VirtualFile sourceDir = myFixture.copyDirectoryToProject(new File("RedundantSuppress/", "src").getPath(), "");
    AnalysisScope scope = new AnalysisScope(ReadAction.computeBlocking(() -> myFixture.getPsiManager().findDirectory(sourceDir)));

    SSBasedInspection inspection = SSBasedInspection.getStructuralSearchInspection(profile);
    List<InspectionToolWrapper<?, ?>> wrappers = new ArrayList<>();
    wrappers.add(redundantSuppressInspection);
    wrappers.add(new LocalInspectionToolWrapper(inspection));
    wrappers.addAll(inspection.getChildren());

    GlobalInspectionContextForTests globalContext = InspectionsKt.createGlobalContextForTool(scope, project, wrappers);
    EdtTestUtil.runInEdtAndWait(() -> {
      InspectionTestUtil.runTool(redundantSuppressInspection, scope, globalContext);
      InspectionTestUtil.compareToolResults(globalContext, redundantSuppressInspection, false, getTestDataPath() + "/RedundantSuppress/");
    });

    myFixture.testHighlighting(true, false, false, "FixAll.java");
    final IntentionAction intention = myFixture.getAvailableIntention("Fix all 'println' problems in file");
    assertNotNull(intention, "Intention not found. Did you forget a <caret>?");
    EdtTestUtil.runInEdtAndWait(() -> myFixture.checkPreviewAndLaunchAction(intention));
    myFixture.checkResultByFile("FixAll.after.java");
  }

  @Test
  public void testBrokenPattern() {
    // check broken pattern does not throw exceptions
    doTest("int i(", "semicolon expected");
  }

  @Test
  public void testAnnotation() {
    doTest("@'Anno:[regex( Nullable|NotNull )] '_Type:[regex( .*(\\[\\])+ )] '_x;", "report annotation only once");
  }

  @Test
  public void testElementOutsideOfFile() {
    doTest("class '_ { \n  '_ReturnType 'Method+:* ('_ParameterType '_Parameter*);\n}", "all methods of the class within hierarchy");
  }

  @Test
  public void testDeclaration() {
    doTest("int i;", "int declaration");
  }

  @Test
  public void testCustomProfileOfFile() {
    LightJavaCodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    Project project = myFixture.getProject();
    SearchConfiguration configuration = createIntDeclarationConfiguration();
    InspectionProfileImpl customProfile = InspectionsKt.runInInitMode(
      () -> InspectionProfileKt.createSimple("custom", project, List.of(new LocalInspectionToolWrapper(new SSBasedInspection()))));
    try {
      StructuralSearchProfileActionProvider.createNewInspection(configuration, project, customProfile);
      SSBasedInspection inspection = SSBasedInspection.getStructuralSearchInspection(customProfile);
      PsiFile file = myFixture.configureByText("CustomProfileOfFile.java", "class CustomProfileOfFile { int i; }");

      assertEquals(List.of(), findProblems(inspection, file));
      InspectionProfileWrapper.runWithCustomInspectionWrapper(
        file, profile -> new InspectionProfileWrapper(customProfile),
        () -> assertEquals(List.of("int declaration"), findProblems(inspection, file)));
    }
    finally {
      customProfile.cleanup(project);
      HighlightDisplayKey.unregister(configuration.getUuid());
    }
  }

  @Test
  public void testCustomProfileOfFileOfOtherKind() {
    LightJavaCodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    Project project = myFixture.getProject();
    SearchConfiguration configuration = createIntDeclarationConfiguration();
    InspectionProfileImpl projectProfile = InspectionProfileManager.getInstance(project).getCurrentProfile();
    StructuralSearchProfileActionProvider.createNewInspection(configuration, project, projectProfile);
    SSBasedInspection inspection = SSBasedInspection.getStructuralSearchInspection(projectProfile);
    PsiFile file = myFixture.configureByText("CustomProfileOfFileOfOtherKind.java", "class CustomProfileOfFileOfOtherKind { int i; }");
    InspectionProfile otherProfile = (InspectionProfile)Proxy.newProxyInstance(
      InspectionProfile.class.getClassLoader(), new Class<?>[]{InspectionProfile.class}, (proxy, method, args) -> {
        throw new UnsupportedOperationException(method.getName());
      });

    InspectionProfileWrapper.runWithCustomInspectionWrapper(
      file, profile -> new InspectionProfileWrapper(otherProfile, InspectionProfileManager.getInstance(project)),
      () -> assertEquals(List.of("int declaration"), findProblems(inspection, file)));
  }

  private static SearchConfiguration createIntDeclarationConfiguration() {
    SearchConfiguration configuration = new SearchConfiguration();
    configuration.setName("int declaration");
    MatchOptions matchOptions = configuration.getMatchOptions();
    matchOptions.setFileType(JavaFileType.INSTANCE);
    matchOptions.fillSearchCriteria("int i;");
    return configuration;
  }

  private static List<String> findProblems(SSBasedInspection inspection, PsiFile file) {
    List<LocalInspectionToolWrapper> wrappers = new ArrayList<>();
    wrappers.add(new LocalInspectionToolWrapper(inspection));
    wrappers.addAll(inspection.getChildren());
    Map<LocalInspectionToolWrapper, List<ProblemDescriptor>> problems = ProgressManager.getInstance().runProcess(
      () -> ReadAction.computeBlocking(() -> InspectionEngine.inspectEx(
        wrappers, file, file.getTextRange(), file.getTextRange(), true, false, true, PairProcessor.alwaysTrue())),
      new DaemonProgressIndicator());
    List<String> descriptions = new ArrayList<>();
    for (List<ProblemDescriptor> descriptors : problems.values()) {
      for (ProblemDescriptor descriptor : descriptors) {
        descriptions.add(descriptor.getDescriptionTemplate());
      }
    }
    return descriptions;
  }

  @Test
  public void testMethodCall() {
    doTest("f();", "method call");
  }

  @Test
  public void testQuickFix() {
    inspectionFixture.get().doTest(JavaFileType.INSTANCE, "System.out.println();", "stdout", "System.out.println(\"Hello World!\");");
  }

  @Test
  @PerformanceUnitTest
  public void testChainedMethodCallsPerformance() {
    final StringBuilder source = new StringBuilder("""
                                                     public class ChainedMethodCallsPerformance {

                                                       void x() {
                                                         new StringBuilder()
                                                     """);
    for (int i = 0; i < 400; i++) {
      source.append("      .append(").append(i).append(")\n");
    }
    source.append("  }\n" +
                  "}");
    LightJavaCodeInsightTestFixture myFixture = inspectionFixture.get().getFixture();
    myFixture.configureByText("ChainedMethodCallsPerformance.java", source.toString());

    final SearchConfiguration configuration = new SearchConfiguration("Chained method call", "test");
    final MatchOptions options = configuration.getMatchOptions();
    options.setFileType(JavaFileType.INSTANCE);
    options.fillSearchCriteria("'_x.'y('_z)");
    options.setRecursiveSearch(true);

    StructuralSearchProfileActionProvider.createNewInspection(configuration, myFixture.getProject());
    final InspectionProfileImpl profile = InspectionProfileManager.getInstance(myFixture.getProject()).getCurrentProfile();
    final ToolsImpl tools = profile.getToolsOrNull("SSBasedInspection", myFixture.getProject());
    final SSBasedInspection inspection = (SSBasedInspection)tools.getTool().getTool();
    final PsiFile file = myFixture.getFile();
    Benchmark.newBenchmark("Chained method call inspection performance",
                           () -> ProgressManager.getInstance().runProcess(
                             () -> ReadAction.computeBlocking(() -> InspectionEngine.inspectEx(
                               Collections.singletonList(new LocalInspectionToolWrapper(inspection)), file,
                               file.getTextRange(),
                               file.getTextRange(), true, false, true, PairProcessor.alwaysTrue())),
                             new DaemonProgressIndicator()))
      .runAsStressTest()
      .start();
  }

  private void doTest(String pattern, String name) {
    inspectionFixture.get().doTest(JavaFileType.INSTANCE, pattern, name);
  }

  private static String getTestDataPath() {
    if (BazelTestUtil.isUnderBazelTest()) {
      var label = BazelLabel.Companion.fromString("@community//platform/structuralsearch:testData");
      return BazelTestUtil.getFileFromBazelRuntime(label).toAbsolutePath() + "/ssBased";
    }
    return PlatformTestUtil.getCommunityPath() + "/platform/structuralsearch/testData/ssBased";
  }
}
