// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.refactoring;

import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.impl.JavaPsiFacadeEx;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import com.intellij.util.xmlb.annotations.Attribute;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$CONTENT_ROOT/testData/refactoring/renameInspection")
@TestApplication
public class InspectionRenameTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "refactoring/renameInspection", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-core", PathUtil.getJarPathForClass(LanguageExtensionPoint.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(LocalInspectionEP.class));
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(Attribute.class));
    });


  @Test
  public void testRenameInspectionWithoutGetShortName() {
    doTestRenameInspection("MyInspectionWithoutGetShortName", "withoutGetShortName/", "NewMyInspectionWithoutGetShortName.html");
  }

  @Test
  public void testRenameInspectionWithGetShortName() {
    doTestRenameInspection("MyInspectionWithGetShortName", "withGetShortName/", "someSpecificShortName.html");
  }

  @Test
  public void testRenameNonStandardNamedInspection() {
    doTestRenameInspection("MyInspectionWithSpecificName", "MyInspectionWithSpecificName", "nonStandardNamed/", "someShortName.html");
  }

  private void doTestRenameInspection(String name, String testDataSubPath, String expectedDescriptionFileName) {
    doTestRenameInspection(name, name + "Inspection", testDataSubPath, expectedDescriptionFileName);
  }

  private void doTestRenameInspection(String name, String inspectionName, String testDataSubPath, String expectedDescriptionFileName) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(testDataSubPath + name + ".xml");
    myFixture.copyFileToProject(testDataSubPath + inspectionName + ".java");
    myFixture.copyDirectoryToProject(testDataSubPath + "inspectionDescriptions", "inspectionDescriptions");

    JavaPsiFacadeEx javaFacade = myFixture.getJavaFacade();
    PsiClass inspectionClass = ReadAction.computeBlocking(() -> javaFacade.findClass(inspectionName));
    assertNotNull(inspectionClass, inspectionName);

    EdtTestUtil.runInEdtAndWait(() -> {
      RenameProcessor processor = new RenameProcessor(myFixture.getProject(), inspectionClass, "New" + inspectionName, true, true);
      for (AutomaticRenamerFactory factory : AutomaticRenamerFactory.EP_NAME.getExtensionList()) {
        processor.addRenamerFactory(factory);
      }
      processor.run();
      PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
      FileDocumentManager.getInstance().saveAllDocuments();
    });

    myFixture.checkResultByFile(testDataSubPath + name + ".xml", testDataSubPath + name + "_after.xml", false);
    VirtualFile descriptionFile = myFixture.findFileInTempDir("inspectionDescriptions/" + expectedDescriptionFileName);
    assertNotNull(descriptionFile, expectedDescriptionFileName);
  }
}