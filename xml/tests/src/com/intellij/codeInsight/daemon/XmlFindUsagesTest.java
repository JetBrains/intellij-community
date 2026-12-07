package com.intellij.codeInsight.daemon;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.javaee.ExternalResourceManagerEx;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.lang.findUsages.LanguageFindUsages;
import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.Navigatable;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xml.util.XmlUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class XmlFindUsagesTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(XmlTestUtil.getXmlTestDataPath());

  private static final String BASE_PATH = "/codeInsight/xmlFindUsages/";
  private String myOldDoctype;

  @BeforeEach
  public void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.setClearModelBeforeConfiguring("FindTagUsage".equals(fixture.getTestName(false)));

    // todo: support find usages of html5 tags (need to support find usages of RelaxNG elements)
    final ExternalResourceManagerEx manager = ExternalResourceManagerEx.getInstanceEx();
    myOldDoctype = manager.getDefaultHtmlDoctype(fixture.getProject());
    manager.setDefaultHtmlDoctype(XmlUtil.XHTML_URI, fixture.getProject());
  }

  @AfterEach
  public void tearDown() {
    if (myOldDoctype != null) {
      ExternalResourceManagerEx.getInstanceEx().setDefaultHtmlDoctype(myOldDoctype, heavyFixture.get().getProject());
    }
  }

  @Test
  public void testFindTagUsage() throws Exception {
    PsiReference[] references;
    references = findElementAtCaret(new String[]{BASE_PATH + "1.html"});
    //"Simple tag find"
    assertEquals(4, references.length);

    references = findElementAtCaret(new String[]{BASE_PATH+"3.html", BASE_PATH+"3_2.html"});
    //"Tag find in two files"
    assertEquals(10, references.length);

    final String location = "4.xsd";
    final String url = "http://aaa.bbb";
    ExternalResourceManagerExBase.registerResourceTemporarily(url, location, heavyFixture.get().getTestRootDisposable());

    references = findElementAtCaret(new String[]{BASE_PATH+location, BASE_PATH+"4.xml"});
    assertEquals(5, references.length);

    references = findElementAtCaret(new String[]{BASE_PATH+"5.xml"});
    assertEquals(6, references.length);
  }

  @Test
  public void testFindTagUsageInDtdIncludedViaEntity() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "6.xml", BASE_PATH + "6.dtd"});
    // "Find tag declared in entity"
    assertEquals(6, references.length);

    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    PsiFile myFile = fixture.getFile();
    Editor myEditor = fixture.getEditor();
    ReadAction.runBlocking(() -> {
      final PsiReference referenceAt = myFile.findReferenceAt(myEditor.getCaretModel().getOffset());
      assertNotNull(referenceAt);
      final PsiElement object = referenceAt.resolve();
      assertNotNull(object);
      assertTrue(((Navigatable)object).canNavigate());
      assertEquals("6.dtd", object.getOriginalElement().getContainingFile().getVirtualFile().getName());
    });
  }

  @Test
  public void testFindTagUsageInEntity() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "7.xml"});
    // "Find tag used in entity"
    assertEquals(4, references.length);
  }

  @Test
  public void testFindEntityUsages() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "8.xml"});
    // "Find usages in entity"
    assertEquals(3, references.length);
  }

  @Test
  public void testFindNamedObjectsInSchema() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "9.xsd"});
    // "Find complex type in schema"
    assertEquals(3, references.length);

    references = findElementAtCaret(new String[]{BASE_PATH + "9_2.xsd"});
    // "Find simple type in schema"
    assertEquals(4, references.length);

    references = findElementAtCaret(new String[]{BASE_PATH + "9_3.xsd"});
    // "Find group in schema"
    assertEquals(2, references.length);

    references = findElementAtCaret(new String[]{BASE_PATH + "9_4.xsd"});
    // "Find attribute grup in schema"
    assertEquals(3, references.length);
  }

  @Test
  public void testFindAttributeUsage() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "2.html"});
    // "Simple attribute find"
    assertEquals(3, references.length);
  }

  @Test
  public void testFindAttributeUsageInSchema() throws Exception {
    PsiReference[] references = findElementAtCaret(new String[]{BASE_PATH + "10.xsd"});
    // "Find attribute from ref in schema"
    assertEquals(2, references.length);
  }

  private PsiReference[] findElementAtCaret(String[] files) throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    final VirtualFile[] vfiles = new VirtualFile[files.length];

    for (int i = 0; i < files.length; i++) {
      vfiles[i] = fixture.findVirtualFile(files[i]);

    }
    fixture.configureByFiles(null, vfiles);

    Editor myEditor = fixture.getEditor();
    Project myProject = fixture.getProject();
    return ReadAction.computeBlocking(() -> {
      PsiElement referenceTo = TargetElementUtil
        .findTargetElement(myEditor, TargetElementUtil.ELEMENT_NAME_ACCEPTED | TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);

      if (referenceTo == null) return PsiReference.EMPTY_ARRAY;
      assertTrue(LanguageFindUsages.canFindUsagesFor(referenceTo), "Cannot find element in caret");

      return ReferencesSearch.search(referenceTo, GlobalSearchScope.projectScope(myProject), false).toArray(PsiReference.EMPTY_ARRAY);
    });
  }
}