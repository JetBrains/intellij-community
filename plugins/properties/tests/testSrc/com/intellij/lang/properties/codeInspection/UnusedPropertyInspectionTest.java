package com.intellij.lang.properties.codeInspection;

import com.intellij.codeInspection.GlobalInspectionContext;
import com.intellij.codeInspection.InspectionEngine;
import com.intellij.codeInspection.InspectionManager;
import com.intellij.codeInspection.ProblemDescriptor;
import com.intellij.codeInspection.QuickFix;
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper;
import com.intellij.lang.properties.PropertiesImplUtil;
import com.intellij.lang.properties.RemovePropertyFromBundleFix;
import com.intellij.lang.properties.codeInspection.unused.UnusedPropertyInspection;
import com.intellij.lang.properties.psi.Property;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModCommandQuickFix;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.SourceFolder;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.project.ProjectKt;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

@TestApplication
public class UnusedPropertyInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private Module myAdditionalModule;

  @BeforeEach
  void setUp() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/propertiesFile/unused");
    configureAdditionalModule();
    myFixture.enableInspections(UnusedPropertyInspection.class);
  }

  @AfterEach
  void tearDown() {
    if (myAdditionalModule != null) {
      ModuleManager moduleManager = ModuleManager.getInstance(codeInsightFixture.get().getProject());
      WriteAction.runAndWait(() -> moduleManager.disposeModule(myAdditionalModule));
    }
  }

  private void configureAdditionalModule() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final String path = ProjectKt.getStateStore(myFixture.getProject()).getProjectBasePath() + "/module";
    final ModuleManager moduleManager = ModuleManager.getInstance(myFixture.getProject());

    final Module module = WriteAction.computeAndWait(() -> moduleManager.newModule(path, JavaModuleType.getModuleType().getId()));
    myAdditionalModule = module;

    ModuleRootModificationUtil.addDependency(module, myFixture.getModule());
    configureSources(module);
  }

  private void configureSources(Module module) throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final SourceFolder src = PsiTestUtil.addSourceRoot(module, myFixture.getTempDirFixture().findOrCreateDir("src"));
    @Language("JAVA") final String javaClass = """
      public class Main {
        static {
          System.getProperty("used");
        }
      }""";
    VfsTestUtil.createFile(src.getFile(), "org/main/Main.java", javaClass);
  }

  @Test
  public void testUnused() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("root_project.properties");
    myFixture.checkHighlighting();
  }

  @Test
  public void testRemovePropertyFromAllLocales() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile defaultFile = myFixture.addFileToProject("p.properties", "key=value\nother=kept");
    PsiFile enFile = myFixture.addFileToProject("p_en.properties", "key=en\nother=kept_en");
    PsiFile frFile = myFixture.addFileToProject("p_fr.properties", "key=fr\nother=kept_fr");
    myFixture.configureFromExistingVirtualFile(defaultFile.getVirtualFile());

    Property property = ReadAction.computeBlocking(() -> (Property)PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("key"));
    assertNotNull(property);

    RemovePropertyFromBundleFix fix = ReadAction.computeBlocking(() -> new RemovePropertyFromBundleFix(property));
    ActionContext context = ReadAction.computeBlocking(() -> ActionContext.from(myFixture.getEditor(), defaultFile));
    ModCommand command = ReadAction.computeBlocking(() -> fix.asModCommandAction().perform(context));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () ->
      ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.getEditor()), null, null));

    ReadAction.run(() -> {
      assertNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("key"));
      assertNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("key"));
      assertNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("key"));

      assertNotNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("other"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("other"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("other"));
    });
  }

  @Test
  public void testDuplicateUnusedPropertyHasSingleRemoveFix() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("standalone.properties", "<caret>key=value1\nkey=value2\n");

    var removeFixes = myFixture.filterAvailableIntentions("Remove property");
    assertEquals(1, removeFixes.size(), "Expected exactly one 'Remove property' fix for duplicate+unused property");
  }

  @Test
  public void testRemoveDuplicatePropertyFromSingleFile() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("q.properties", "key=value1\nkey=value2\nother=kept\n");
    myFixture.addFileToProject("q_en.properties", "key=en\nother=kept_en\n");
    myFixture.configureFromExistingVirtualFile(myFixture.findFileInTempDir("q.properties"));

    var fix = myFixture.findSingleIntention("Remove property");
    myFixture.launchAction(fix);

    myFixture.checkResult("key=value2\nother=kept\n");
    // The other locale file should not be affected
    assertEquals("key=en\nother=kept_en\n",
                 VfsUtilCore.loadText(myFixture.findFileInTempDir("q_en.properties")));
  }

  @Test
  public void testRemovePropertyFromAllLocalesWithEscapedKey() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile defaultFile = myFixture.addFileToProject("p.properties", "foo\\ bar=value\nother=kept");
    PsiFile enFile = myFixture.addFileToProject("p_en.properties", "foo\\ bar=en\nother=kept_en");
    PsiFile frFile = myFixture.addFileToProject("p_fr.properties", "foo\\ bar=fr\nother=kept_fr");
    myFixture.configureFromExistingVirtualFile(defaultFile.getVirtualFile());

    Property property = ReadAction.computeBlocking(() -> (Property)PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("foo bar"));
    assertNotNull(property);

    RemovePropertyFromBundleFix fix = ReadAction.computeBlocking(() -> new RemovePropertyFromBundleFix(property));
    ActionContext context = ReadAction.computeBlocking(() -> ActionContext.from(myFixture.getEditor(), defaultFile));
    ModCommand command = ReadAction.computeBlocking(() -> fix.asModCommandAction().perform(context));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () ->
      ModCommandExecutor.getInstance().executeInteractively(context, command, myFixture.getEditor()), null, null));

    ReadAction.run(() -> {
      assertNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("foo bar"));
      assertNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("foo bar"));
      assertNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("foo bar"));

      assertNotNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("other"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("other"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("other"));
    });
  }

  @Test
  public void testBatchFixRemovesUnusedFromAllBundleFiles() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile defaultFile = myFixture.addFileToProject("q.properties", "unused=value\nused=value_used\n");
    PsiFile enFile = myFixture.addFileToProject("q_en.properties", "unused=en\nused=used_en\n");
    PsiFile frFile = myFixture.addFileToProject("q_fr.properties", "unused=fr\nused=used_fr\n");
    myFixture.configureFromExistingVirtualFile(defaultFile.getVirtualFile());

    // Run inspection in batch mode (isOnTheFly=false).
    LocalInspectionToolWrapper wrapper = new LocalInspectionToolWrapper(new UnusedPropertyInspection());
    GlobalInspectionContext inspectionContext = InspectionManager.getInstance(myFixture.getProject()).createNewGlobalContext();
    List<ProblemDescriptor> descriptors = ReadAction.computeBlocking(() -> InspectionEngine.runInspectionOnFile(defaultFile, wrapper, inspectionContext));
    ProblemDescriptor unusedDescriptor = ReadAction.computeBlocking(() -> ContainerUtil.find(descriptors,
                                                            d -> ((Property)d.getPsiElement().getParent()).getUnescapedKey()
                                                              .equals("unused")));
    assertNotNull(unusedDescriptor);

    QuickFix<?>[] fixes = unusedDescriptor.getFixes();
    assertEquals(1, fixes.length);

    ModCommandQuickFix fix = (ModCommandQuickFix)fixes[0];
    ActionContext actionContext = ReadAction.computeBlocking(() -> ActionContext.from(unusedDescriptor));
    ModCommand command = ReadAction.computeBlocking(() -> fix.perform(myFixture.getProject(), unusedDescriptor));

    EdtTestUtil.runInEdtAndWait(() -> CommandProcessor.getInstance().executeCommand(myFixture.getProject(), () ->
      ModCommandExecutor.getInstance().executeInteractively(actionContext, command, myFixture.getEditor()), null, null));

    ReadAction.run(() -> {
      assertNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("unused"));
      assertNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("unused"));
      assertNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("unused"));

      assertNotNull(PropertiesImplUtil.getPropertiesFile(defaultFile).findPropertyByKey("used"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(enFile).findPropertyByKey("used"));
      assertNotNull(PropertiesImplUtil.getPropertiesFile(frFile).findPropertyByKey("used"));
    });
  }

  @Test
  public void testEditingValueKeepsPropertyUnused() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("p.properties", "unused=value1\n");
    assertEquals(1, myFixture.doHighlighting().stream().filter(info -> "Unused property".equals(info.getDescription())).count());

    Document document = myFixture.getEditor().getDocument();
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.insertString(document.getText().indexOf('=') + 1, "x"));
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments());

    assertEquals(1, myFixture.doHighlighting().stream().filter(info -> "Unused property".equals(info.getDescription())).count());
  }

  @Test
  public void testAddingReferenceMarksPropertyUsed() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("p.properties", "unused=value\n");
    assertEquals(1, myFixture.doHighlighting().stream().filter(info -> "Unused property".equals(info.getDescription())).count());

    myFixture.addFileToProject("Ref.java", "class Ref { Object key = \"unused\"; }");

    assertEquals(0, myFixture.doHighlighting().stream().filter(info -> "Unused property".equals(info.getDescription())).count());
  }
}