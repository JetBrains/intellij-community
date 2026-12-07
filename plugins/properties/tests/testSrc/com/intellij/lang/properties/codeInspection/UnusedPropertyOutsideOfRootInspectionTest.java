package com.intellij.lang.properties.codeInspection;

import com.intellij.lang.properties.codeInspection.unused.UnusedPropertyInspection;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class UnusedPropertyOutsideOfRootInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testUnusedOutsideOfSourceRoots() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("module/gradle.properties");
    myFixture.checkHighlighting();
  }

  @Test
  public void testUnusedInsideOfSourceRoots() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("src/gradle.properties");
    myFixture.checkHighlighting();
  }

  @BeforeEach
  void setUp() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/propertiesFile/unused");
    Module myModule = myFixture.getModule();

    WriteAction.runAndWait(() -> {
      // "/" is not source root
      ModifiableRootModel model = ModuleRootManager.getInstance(myModule).getModifiableModel();
      ContentEntry contentEntry = model.getContentEntries()[0];
      for (SourceFolder folder : new ArrayList<>(Arrays.asList(contentEntry.getSourceFolders()))) {
        contentEntry.removeSourceFolder(folder);
      }
      model.commit();
    });

    PsiTestUtil.addSourceRoot(myModule, myFixture.getTempDirFixture().findOrCreateDir("src"));

    myFixture.enableInspections(UnusedPropertyInspection.class);
  }
}
