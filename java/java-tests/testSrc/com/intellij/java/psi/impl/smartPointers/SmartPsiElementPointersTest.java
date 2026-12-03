// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.impl.smartPointers;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorModificationUtilEx;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.editor.event.EditorEventMulticaster;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.impl.FrozenDocument;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Segment;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiBinaryFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiComment;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiImportList;
import com.intellij.psi.PsiImportStatement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiLocalVariable;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiParserFacade;
import com.intellij.psi.PsiPlainTextFile;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiTreeChangeAdapter;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypeParameterList;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.SmartPsiFileRange;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.impl.JavaPsiFacadeEx;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.smartPointers.SmartPointerEx;
import com.intellij.psi.impl.smartPointers.SmartPointerManagerImpl;
import com.intellij.psi.impl.smartPointers.SmartPointerTracker;
import com.intellij.psi.impl.smartPointers.SmartPsiElementPointerImpl;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.PsiJavaFileImpl;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.stubs.StubTree;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.psi.util.PsiUtilBase;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.FileContentUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.GCWatcher;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.createChildData;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.setFileText;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
@SkipSlowTestLocally
public class SmartPsiElementPointersTest {
  private static final Logger LOG = Logger.getInstance(SmartPsiElementPointersTest.class);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(JavaTestUtil.getJavaTestDataPath());

  private Project myProject;
  private PsiManagerEx myPsiManager;
  private JavaPsiFacadeEx myJavaFacade;
  private VirtualFile myRoot;

  @BeforeEach
  void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    myProject = fixture.getProject();
    myPsiManager = fixture.getPsiManager();
    myJavaFacade = fixture.getJavaFacade();
    // the tests check the pointers between a document change and its commit
    ((PsiDocumentManagerEx)PsiDocumentManager.getInstance(myProject)).disableBackgroundCommit(fixture.getTestRootDisposable());
    // the tests check that the pointers let the PSI go, and the quick fixes of the daemon highlights hold the PSI of the open editor
    EdtTestUtil.runInEdtAndWait(() -> DaemonCodeAnalyzer.getInstance(myProject).disableUpdateByTimer(fixture.getTestRootDisposable()));

    String root = JavaTestUtil.getJavaTestDataPath() + "/codeEditor/smartPsiElementPointers";
    PsiTestUtil.removeAllRoots(fixture.getModule(), IdeaTestUtil.getMockJdk17());
    myRoot = fixture.createTestProjectStructure( root);
  }

  private PsiFile getFile() {
    return heavyFixture.get().getFile();
  }

  private Editor getEditor() {
    return heavyFixture.get().getEditor();
  }

  private void commitAllDocuments() {
    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitAllDocuments());
  }

  @Test
  public void testChangeInDocument() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass", GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    insertString(document, offset, "/**/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  private void insertString(Document document, int offset, String s) {
    WriteCommandAction.runWriteCommandAction(myProject, () -> document.insertString(offset, s));
  }

  // This test is unfair. If pointer is asked for getElement() between commits it'll never restore again anyway.
  //
  @Test
  public void testChangeInDocumentTwice() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    insertString(document, offset, "/*");
    commitAllDocuments();
    insertString(document, offset + 2, "*/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testGetElementWhenDocumentModified() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    insertString(document, offset, "/**/");
    commitAllDocuments();

    insertString(document, offset, "xxxxxxxxxxxxxxxxxxxxxxxxxxxxxx");

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testKeepBeltWhenDocumentModified() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    insertString(document, offset, "/******/");

    ReadAction.runBlocking(() -> pointer.getElement());

    insertString(document, offset, "/**/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testRetrieveOnUncommittedDocument() {
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      PsiClass aClass = myJavaFacade.findClass("AClass", GlobalSearchScope.allScope(myProject));
      assertNotNull(aClass);

      PsiDocumentManager documentManager = PsiDocumentManager.getInstance(myProject);
      Document document = documentManager.getDocument(aClass.getContainingFile());
      document.insertString(0, "/******/");

      SmartPointerEx<PsiIdentifier> pointer = createPointer(aClass.getNameIdentifier());

      document.insertString(0, "/**/");
      documentManager.commitAllDocuments();

      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element.getParent() instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testNoAstLoadingWithoutDocumentChanges() {
    PsiClass[] aClass = {ReadAction.computeBlocking(() -> myJavaFacade.findClass("Test",GlobalSearchScope.allScope(myProject)))};
    assertNotNull(aClass[0]);
    PsiFileImpl file = ReadAction.computeBlocking(() -> (PsiFileImpl)aClass[0].getContainingFile());

    heavyFixture.get().openEditors(Collections.singletonMap(file.getVirtualFile(), null));
    assertFalse(file.isContentsLoaded());

    SmartPointerEx<PsiClass> pointer = createPointer(aClass[0]);
    assertFalse(file.isContentsLoaded());

    aClass[0] = null;
    gcPointerCache(pointer);

    ReadAction.runBlocking(() -> assertNotNull(pointer.getElement()));
    assertFalse(file.isContentsLoaded());
  }

  private static void gcPointerCache(SmartPsiElementPointer<?>... pointers) {
    GCWatcher.tracking(ContainerUtil.map(pointers, p -> ((SmartPointerEx<?>) p).getCachedElement())).ensureCollected();
    for (SmartPsiElementPointer<?> pointer : pointers) {
      assertNull(((SmartPointerEx<?>)pointer).getCachedElement());
    }
  }

  @Test
  public void testTextFileClearingDoesNotCrash() {
    heavyFixture.get().configureByText(PlainTextFileType.INSTANCE, "foo bar goo\n");
    PsiFile myFile = getFile();
    SmartPsiElementPointer<PsiElement> pointer = createPointer(ReadAction.computeBlocking(() -> myFile.getFirstChild()));

    GCWatcher.tracking(ReadAction.computeBlocking(() -> myFile.getNode())).ensureCollected();
    ReadAction.runBlocking(() -> assertEquals(myFile.getFirstChild(), pointer.getElement()));

    Document document = ReadAction.computeBlocking(() -> myFile.getViewProvider().getDocument());
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      document.deleteString(0, document.getTextLength());

      GCWatcher.tracking(myFile.getNode()).ensureCollected();
      assertEquals(myFile.getFirstChild(), pointer.getElement());

      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });

    // Wait for com.intellij.codeInsight.daemon.impl.PsiChangeHandler$Change to release the reference
    GCWatcher.tracking(ReadAction.computeBlocking(() -> myFile.getNode())).ensureCollectedWithinTimeout(5_000);

    ReadAction.runBlocking(() -> assertEquals(myFile.getFirstChild(), pointer.getElement()));
  }

  @Test
  public void testChangeInPsi() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    insertString(document, offset, "/**/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testPsiChangesWithLazyPointers() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass", GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    final SmartPsiElementPointer<PsiIdentifier> pointer =
      createPointer(ReadAction.computeBlocking(() -> aClass.getNameIdentifier()));
    final PsiComment javadoc = ReadAction.computeBlocking(
      () -> JavaPsiFacade.getElementFactory(aClass.getProject()).createCommentFromText("/** javadoc */", aClass));
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      aClass.getParent().addBefore(javadoc, aClass);
    });


    ReadAction.runBlocking(() -> {
      final PsiIdentifier elt = pointer.getElement();
      assertNotNull(elt);
      assertSame(elt, aClass.getNameIdentifier());
    });
  }

  @Test
  public void testTypePointer() {
    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    final PsiTypeElement typeElement = ReadAction.computeBlocking(
      () -> myJavaFacade.findClass("Test",GlobalSearchScope.allScope(myProject)).getFields()[0].getTypeElement());

    SmartPsiElementPointer<PsiTypeElement> typePointer = createPointer(typeElement);
    SmartPsiElementPointer<PsiClass> classPointer = createPointer(aClass);

    Document aClassDocument = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));
    Document testDocument = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(typeElement.getContainingFile()));
    assertNotSame(aClassDocument, testDocument);

    insertString(aClassDocument, ReadAction.computeBlocking(() -> aClass.getTextOffset()), "/**/");
    insertString(testDocument, ReadAction.computeBlocking(() -> typeElement.getTextOffset()), "/**/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiTypeElement element = typePointer.getElement();
      assertNotNull(element);
      assertTrue(element.isValid());
      assertEquals(classPointer.getElement(), PsiUtil.resolveClassInType(element.getType()));
    });
  }

  @Test
  public void testCreatePointerInBeforeDocumentChange() {
    final PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);

    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(myProject).getDocument(aClass.getContainingFile()));

    final SmartPsiElementPointer<?>[] pointer = new SmartPsiElementPointer[1];
    int offset = ReadAction.computeBlocking(() -> aClass.getTextOffset());
    DocumentListener listener = new DocumentListener() {
      @Override
      public void beforeDocumentChange(@NotNull DocumentEvent event) {
        pointer[0] = createPointer(aClass);
      }
    };
    EditorEventMulticaster multicaster = EditorFactory.getInstance().getEventMulticaster();
    multicaster.addDocumentListener(listener, heavyFixture.get().getTestRootDisposable());
    try {
      insertString(document, offset, "/******/");
    }
    finally {
      multicaster.removeDocumentListener(listener);
    }

    ReadAction.runBlocking(() -> pointer[0].getElement());

    insertString(document, 0, "/**/");
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      PsiElement element = pointer[0].getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
    });
  }

  @Test
  public void testCreatePointerWhenNoPsiFile() {
    // to use weak refs
    myPsiManager.runInBatchFilesMode(() -> {
      final PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("AClass",GlobalSearchScope.allScope(myProject)));
      assertNotNull(aClass);

      VirtualFile vFile = myRoot.findChild("AClass.java");
      assertNotNull(vFile);
      Document document = ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vFile));

      final SmartPsiElementPointer<PsiClass> pointer = createPointer(aClass);

      System.gc();

      insertString(document, 0, "class Foo{}\n");

      ReadAction.runBlocking(() -> {
        PsiElement element = pointer.getElement();
        assertEquals(aClass, element);
      });

      insertString(document, 0, "/**/");
      commitAllDocuments();

      ReadAction.runBlocking(() -> {
        if (aClass.isValid()) {
          assertNotNull(aClass.getChildren()); // trigger PSI loading
        }

        PsiElement element = pointer.getElement();
        assertNotNull(element);
        assertTrue(element instanceof PsiClass);
        assertTrue(element.isValid());
      });
      return null;
    });
  }

  @Test
  public void testReplaceFile() {
    VirtualFile vfile = createChildData(myRoot, "X.java");
    @Language("JAVA")
    String text = "public class X { public int X; }";
    setFileText(vfile, text);

    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("X", GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);
    ReadAction.runBlocking(() -> assertTrue(aClass.isValid()));

    SmartPsiElementPointer<PsiClass> classp = createPointer(aClass);
    SmartPsiElementPointer<PsiFile> filep = createPointer(ReadAction.computeBlocking(() -> aClass.getContainingFile()));

    EdtTestUtil.runInEdtAndWait(() -> FileContentUtil.reparseFiles(myProject, Collections.singleton(vfile), true));
    commitAllDocuments();
    ReadAction.runBlocking(() -> {
      assertFalse(aClass.isValid());

      PsiElement element = classp.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiClass);
      assertTrue(element.isValid());
      assertEquals(vfile, element.getContainingFile().getVirtualFile());
    });

    ReadAction.runBlocking(() -> {
      PsiElement element = filep.getElement();
      assertNotNull(element);
      assertTrue(element instanceof PsiFile);
      assertTrue(element.isValid());
      assertEquals(vfile, element.getContainingFile().getVirtualFile());
    });
  }

  @Test
  public void testCreatePointerDoesNotLoadPsiTree() {
    VirtualFile vfile = createChildData(myRoot, "X.java");
    @Language("JAVA")
    String text = "public class X { public int X; }";
    setFileText(vfile, text);

    PsiClass aClass = ReadAction.computeBlocking(() -> myJavaFacade.findClass("X", GlobalSearchScope.allScope(myProject)));
    assertNotNull(aClass);
    ReadAction.runBlocking(() -> assertTrue(aClass.isValid()));

    PsiFileImpl file = ReadAction.computeBlocking(() -> (PsiFileImpl)aClass.getContainingFile());

    assertTreeLoaded(file, false);

    SmartPsiElementPointer<PsiClass> p = createPointer(aClass);
    assertNotNull(p);

    assertTreeLoaded(file, false);

    assertInstanceOf(PsiClass.class, ReadAction.computeBlocking(() -> p.getElement()));

    assertTreeLoaded(file, false);

    PsiDocumentManager documentManager = PsiDocumentManager.getInstance(myProject);
    Document document = ReadAction.computeBlocking(() -> documentManager.getDocument(file));
    insertString(document, 0, "/** asdasd */");
    commitAllDocuments();

    // loaded tree
    assertTreeLoaded(file, true);

    assertInstanceOf(PsiClass.class, ReadAction.computeBlocking(() -> p.getElement()));

    assertTreeLoaded(file, true);
  }

  private static void assertTreeLoaded(PsiFileImpl file, boolean loaded) {
    ReadAction.runBlocking(() -> {
      FileElement treeElement = file.getTreeElement();
      assertEquals(loaded, treeElement != null);
      StubTree stubTree = file.getStubTree();
      assertEquals(loaded, stubTree == null);
    });
  }

  @Test
  public void testPointerDisambiguationAfterDupLine() {
    String text = """
      class XXX{ void foo() {\s
       <caret>foo();
      }}""";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiClass aClass = ReadAction.computeBlocking(() -> file.getClasses()[0]);
    assertNotNull(aClass);

    PsiReferenceExpression ref1 = ReadAction.computeBlocking(
      () -> PsiTreeUtil.getParentOfType(PsiUtilBase.getElementAtCaret(getEditor()), PsiReferenceExpression.class));
    SmartPsiElementPointer<PsiReferenceExpression> pointer1 = createPointer(ref1);

    heavyFixture.get().executeAction(IdeActions.ACTION_EDITOR_DUPLICATE);
    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      Set<PsiReferenceExpression> refs = new HashSet<>();
      int offset=0;
      while (true) {
        offset = getEditor().getDocument().getText().indexOf("foo();", offset+1);
        if (offset == -1) break;
        PsiReferenceExpression ref2 = PsiTreeUtil.getParentOfType(getFile().findElementAt(offset), PsiReferenceExpression.class);
        refs.add(ref2);
      }
      refs.remove(ref1);
      assertEquals(1, refs.size());
      PsiReferenceExpression ref2 = refs.iterator().next();
      assertNotSame(ref1, ref2);
      SmartPsiElementPointer<PsiReferenceExpression> pointer2 = createPointer(ref2);
      assertNotSame(pointer1, pointer2);

      PsiElement element1 = pointer1.getElement();
      PsiElement element2 = pointer2.getElement();

      assertNotNull(element1);
      assertNotNull(element2);
      assertNotSame(element1, element2);

      assertFalse(getPointerManager().pointToTheSameElement(pointer1, pointer2));
    });
  }

  @Test
  public void testPointersRefCount() {
    @Language("JAVA")
    String text = "class X{}";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    ReadAction.runBlocking(() -> {
      PsiClass aClass = ((PsiClassOwner)file).getClasses()[0];
      SmartPointerManagerImpl smartPointerManager = getPointerManager();
      SmartPsiElementPointer<PsiClass> pointer1 = createPointer(aClass);
      SmartPsiElementPointer<PsiClass> pointer2 = createPointer(aClass);
      assertSame(pointer1, pointer2);

      assertNotNull(pointer1.getRange());

      smartPointerManager.removePointer(pointer2);
      assertNotNull(pointer1.getRange());

      smartPointerManager.removePointer(pointer1);
      assertNull(pointer1.getRange());
    });
  }

  private SmartPointerManagerImpl getPointerManager() {
    return (SmartPointerManagerImpl)SmartPointerManager.getInstance(myProject);
  }

  @Test
  public void testPointersRefCountSaturated() {
    @Language("JAVA")
    String text = "class X{}";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    ReadAction.runBlocking(() -> {
      PsiClass aClass = ((PsiClassOwner)file).getClasses()[0];
      SmartPointerManagerImpl smartPointerManager = getPointerManager();
      SmartPsiElementPointerImpl<PsiClass> pointer1 = (SmartPsiElementPointerImpl<PsiClass>)createPointer(aClass);
      for (int i=0; i<1000; i++) {
        SmartPsiElementPointer<PsiClass> pointer2 = createPointer(aClass);
        assertSame(pointer1, pointer2);
      }

      assertNotNull(pointer1.getRange());
      assertEquals(Byte.MAX_VALUE, pointer1.incrementAndGetReferenceCount(0));

      for (int i=0; i<1100; i++) {
        smartPointerManager.removePointer(pointer1);
        assertNotNull(pointer1.getRange());
      }
    });
  }

  @Test
  public void testSmartPointerCreationDoesNotLoadDocument() {
    ReadAction.runBlocking(() -> {
      PsiPackage aPackage = myJavaFacade.findPackage("java.io");
      for (PsiClass aClass : aPackage.getClasses()) {
        PsiDocumentManager documentManager = PsiDocumentManager.getInstance(myProject);
        PsiFile file = aClass.getContainingFile();
        Document document = documentManager.getCachedDocument(file);
        if (document == null) { //ignore already loaded documents
          createPointer(aClass);
          assertNull(documentManager.getCachedDocument(file));
          //System.out.println("file = " + file);
        }
        else {
          LOG.debug("already loaded file = " + file);
        }
      }
    });
  }

  @Test
  public void testSmartPointersSurvivePsiFileUnload() {
    final VirtualFile vfile = createChildData(myRoot, "X.txt");
    String xxx = "xxx";
    String text = xxx + " " + xxx + " " + xxx;
    setFileText(vfile, text);
    PsiFile[] psiFile = {ReadAction.computeBlocking(() -> PsiManager.getInstance(myProject).findFile(vfile))};
    assertTrue(psiFile[0] instanceof PsiPlainTextFile, String.valueOf(psiFile[0]));
    SmartPointerManagerImpl manager = getPointerManager();
    TextRange range1 = TextRange.from(0, xxx.length());
    SmartPsiFileRange pointer1 = ReadAction.computeBlocking(() -> manager.createSmartPsiFileRangePointer(psiFile[0], range1));
    TextRange range2 = TextRange.from(text.lastIndexOf(xxx), xxx.length());
    SmartPsiFileRange pointer2 = ReadAction.computeBlocking(() -> manager.createSmartPsiFileRangePointer(psiFile[0], range2));
    assertNotNull(FileDocumentManager.getInstance().getCachedDocument(vfile));

    GCWatcher watcher = GCWatcher.tracking(psiFile[0], ReadAction.computeBlocking(() -> FileDocumentManager.getInstance().getDocument(vfile)));
    psiFile[0] = null;
    watcher.ensureCollected();

    assertNull(FileDocumentManager.getInstance().getCachedDocument(vfile));
    ReadAction.runBlocking(() -> assertEquals(pointer1.getRange(), range1));
    WriteCommandAction.runWriteCommandAction(myProject, () -> insertString(FileDocumentManager.getInstance().getDocument(vfile), 0, " "));
    ReadAction.runBlocking(() -> {
      assertEquals(range1.shiftRight(1), pointer1.getRange());
      assertEquals(range2.shiftRight(1), pointer2.getRange());
    });
  }

  @Test
  public void testInXml() {
    @Language("HTML")
    String text = """
      <!doctype html>
      <html>
          <fieldset></fieldset>
          <select></select>

          <caret>
      </html>""";
    final PsiFile file = heavyFixture.get().configureByText(HtmlFileType.INSTANCE,
                                                            text
    );

    final XmlTag fieldSet = ReadAction.computeBlocking(
      () -> PsiTreeUtil.getParentOfType(file.findElementAt(file.getText().indexOf("fieldset")), XmlTag.class));
    assertNotNull(fieldSet);
    ReadAction.runBlocking(() -> assertEquals("fieldset", fieldSet.getName()));

    final XmlTag select = ReadAction.computeBlocking(
      () -> PsiTreeUtil.getParentOfType(file.findElementAt(file.getText().indexOf("select")), XmlTag.class));
    assertNotNull(select);
    ReadAction.runBlocking(() -> assertEquals("select", select.getName()));

    final SmartPsiElementPointer<XmlTag> fieldSetPointer = createPointer(fieldSet);
    final SmartPsiElementPointer<XmlTag> selectPointer = createPointer(select);

    WriteCommandAction.runWriteCommandAction(myProject, () -> insertString(getEditor().getDocument(), getEditor().getCaretModel().getOffset(), "<a></a>"));

    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      final XmlTag newFieldSet = fieldSetPointer.getElement();
      assertNotNull(newFieldSet);
      assertEquals("fieldset", newFieldSet.getName());

      final XmlTag newSelect = selectPointer.getElement();
      assertNotNull(newSelect);
      assertEquals("select", newSelect.getName());
    });
  }

  @Test
  public void testInXml2() {
    String text = """
      <html>
          <ul class="dropdown-menu">
              <li><a href="#">One more separated link</a></li>
          </ul>
      <caret>
      </html>""";
    final PsiFile file = heavyFixture.get().configureByText(XmlFileType.INSTANCE,
                                                            text
    );

    final XmlTag ul = ReadAction.computeBlocking(() -> PsiTreeUtil.getParentOfType(file.findElementAt(file.getText().indexOf("ul")), XmlTag.class));
    assertNotNull(ul);
    ReadAction.runBlocking(() -> {
      assertEquals("ul", ul.getName());
      assertEquals("dropdown-menu", ul.getAttributeValue("class"));
    });

    SmartPsiElementPointer<XmlTag> ulPointer = createPointer(ul);

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      int offset = getEditor().getCaretModel().getOffset();
      insertString(getEditor().getDocument(), offset, """
            <ul class="nav navbar-nav navbar-right">
            </ul>
        """);
    });

    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      final XmlTag newUl = ulPointer.getElement();
      assertNotNull(newUl);
      assertEquals("ul", newUl.getName());
      assertEquals("dropdown-menu", newUl.getAttributeValue("class"));
    });
  }

  @Test
  public void testInsertImport() {
    @Language("JAVA")
    String text = "class S {\n" +
                  "}";
    final PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE,
                                                            text);

    PsiClass aClass = ReadAction.computeBlocking(() -> ((PsiJavaFile)file).getClasses()[0]);

    WriteCommandAction.runWriteCommandAction(myProject, () -> insertString(getEditor().getDocument(), 0, "import java.util.Map;\n"));

    commitAllDocuments();

    PsiClass aClass2 = ReadAction.computeBlocking(() -> ((PsiJavaFile)file).getClasses()[0]);
    assertSame(aClass, aClass2);
  }

  @Test
  public void testEqualPointerRangesWhenCreatedFromStubAndAST() {
    @Language("JAVA")
    String text = "class S {\n" +
                  "}";
    final PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE,
                                                            text);

    ReadAction.runBlocking(() -> {
      PsiClass aClass = ((PsiJavaFile)file).getClasses()[0];
      assertNotNull(((PsiFileImpl)file).getStubTree());

      final SmartPointerManager manager = getPointerManager();
      final SmartPsiElementPointer<PsiClass> pointer1 = createPointer(aClass);
      Segment range1 = pointer1.getRange();
      manager.removePointer(pointer1);

      final FileASTNode node = file.getNode();
      final SmartPsiElementPointer<PsiClass> pointer2 = createPointer(aClass);
      assertEquals(range1, pointer2.getRange());
      assertNotNull(node);
    });
  }

  @Test
  public void testEqualPointersWhenCreatedFromStubAndAST() {
    PsiJavaFile file = ReadAction.computeBlocking(
      () -> (PsiJavaFile)myJavaFacade.findClass("AClass", GlobalSearchScope.allScope(myProject)).getContainingFile());

    int hash1 = ReadAction.computeBlocking(() -> file.getClasses()[0].hashCode());
    final SmartPsiElementPointer<PsiClass> pointer1 = createPointer(ReadAction.computeBlocking(() -> file.getClasses()[0]));
    ReadAction.runBlocking(() -> assertNotNull(((PsiFileImpl)file).getStubTree()));

    GCWatcher.tracking(ReadAction.computeBlocking(() -> ((PsiFileImpl)file).getStubTree()),
                       ReadAction.computeBlocking(() -> file.getClasses()[0])).ensureCollected();

    ReadAction.runBlocking(() -> {
      final FileASTNode node = file.getNode();
      final SmartPsiElementPointer<PsiClass> pointer2 = createPointer(file.getClasses()[0]);
      assertFalse(hash1 == file.getClasses()[0].hashCode());
      assertEquals(pointer1, pointer2);
      assertEquals(pointer1.getRange(), pointer2.getRange());
      assertNotNull(node);
    });
  }

  @Test
  public void testConvergingRanges() {
    heavyFixture.get().configureByText(PlainTextFileType.INSTANCE, "aba");
    PsiFile myFile = getFile();
    final Document document = ReadAction.computeBlocking(() -> myFile.getViewProvider().getDocument());
    assertNotNull(document);

    SmartPsiFileRange range1 = ReadAction.computeBlocking(() -> getPointerManager().createSmartPsiFileRangePointer(myFile, TextRange.create(0, 2)));
    SmartPsiFileRange range2 = ReadAction.computeBlocking(() -> getPointerManager().createSmartPsiFileRangePointer(myFile, TextRange.create(1, 3)));

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      document.deleteString(0, 1);
      document.deleteString(1, 2);
    });

    ReadAction.runBlocking(() -> {
      assertEquals(TextRange.create(0, 1), range1.getRange());
      assertEquals(TextRange.create(0, 1), range2.getRange());
    });

    commitAllDocuments();
    ReadAction.runBlocking(() -> {
      assertEquals(TextRange.create(0, 1), range1.getRange());
      assertEquals(TextRange.create(0, 1), range2.getRange());
    });

    insertString(document, 0, "a");
    ReadAction.runBlocking(() -> {
      assertEquals(TextRange.create(1, 2), range1.getRange());
      assertEquals(TextRange.create(1, 2), range2.getRange());
    });

    commitAllDocuments();
    ReadAction.runBlocking(() -> {
      assertEquals(TextRange.create(1, 2), range1.getRange());
      assertEquals(TextRange.create(1, 2), range2.getRange());
    });
  }

  @Test
  public void testMoveText() {
    @Language("JAVA")
    String text = "class C1{}\nclass C2 {}";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    DocumentEx document = ReadAction.computeBlocking(() -> (DocumentEx)file.getViewProvider().getDocument());

    SmartPsiElementPointer<PsiClass> pointer1 =
      createPointer(ReadAction.computeBlocking(() -> file.getClasses()[0]));
    SmartPsiElementPointer<PsiClass> pointer2 =
      createPointer(ReadAction.computeBlocking(() -> file.getClasses()[1]));
    ReadAction.runBlocking(() -> {
      assertEquals("C1", pointer1.getElement().getName());
      assertEquals("C2", pointer2.getElement().getName());
    });

    gcPointerCache(pointer1, pointer2);

    TextRange range = ReadAction.computeBlocking(() -> file.getClasses()[1].getTextRange());
    WriteCommandAction.runWriteCommandAction(myProject, () -> document.moveText(range.getStartOffset(), range.getEndOffset(), 0));

    commitAllDocuments();

    ReadAction.runBlocking(() -> {
      assertEquals("C1", pointer1.getElement().getName());
      assertEquals("C2", pointer2.getElement().getName());
    });
  }

  @Test
  public void testNonPhysicalFile() {
    PsiJavaFile file = ReadAction.computeBlocking(
      () -> (PsiJavaFile)myJavaFacade.findClass("AClass", GlobalSearchScope.allScope(myProject)).getContainingFile().copy());
    SmartPsiFileRange pointer = ReadAction.computeBlocking(() -> getPointerManager().createSmartPsiFileRangePointer(file, TextRange.create(1, 2)));

    insertString(ReadAction.computeBlocking(() -> file.getViewProvider().getDocument()), 0, " ");

    ReadAction.runBlocking(() -> assertEquals(TextRange.create(2, 3), pointer.getRange()));
    commitAllDocuments();
    ReadAction.runBlocking(() -> assertEquals(TextRange.create(2, 3), pointer.getRange()));
  }

  @Test
  public void testUpdateAfterInsertingIdenticalText() {
    String text = """
      class Foo {
          void m() {
          }
      <caret>}
      """;
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiMethod method = ReadAction.computeBlocking(() -> file.getClasses()[0].getMethods()[0]);
    TextRange originalRange = ReadAction.computeBlocking(() -> method.getTextRange());
    SmartPsiElementPointer<PsiMethod> pointer = createPointer(method);

    WriteCommandAction.runWriteCommandAction(myProject, () -> EditorModificationUtilEx.insertStringAtCaret(getEditor(), """
          void m() {
          }
      """));

    EdtTestUtil.runInEdtAndWait(() -> PsiDocumentManager.getInstance(myProject).commitDocument(getEditor().getDocument()));
    ReadAction.runBlocking(() -> {
      PsiElement element = pointer.getElement();
      assertNotNull(element);
      TextRange newRange = element.getTextRange();
      assertEquals(originalRange, newRange);
    });
  }

  @Test
  public void testAnchorInfoSurvivesPsiChange() {
    @Language("JAVA")
    String text = "class C1{}\nclass C2 {}";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);

    SmartPsiElementPointer<PsiClass> pointer = createPointer(ReadAction.computeBlocking(() -> file.getClasses()[1]));
    gcPointerCache(pointer);

    WriteCommandAction.runWriteCommandAction(myProject, () -> file.getClasses()[0].delete());

    ReadAction.runBlocking(() -> assertNotNull(pointer.getElement()));
  }

  @Test
  public void testPointerToEmptyElement() {
    @Language("JAVA")
    String text = """
      class Foo {
        Test<String> test = new Test<>();
      }""";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiJavaCodeReferenceElement[] ref = {ReadAction.computeBlocking(
      () -> PsiTreeUtil.findElementOfClassAtOffset(file, file.getText().indexOf("<>"), PsiJavaCodeReferenceElement.class, false))};
    SmartPointerEx<PsiTypeElement> pointer = createPointer(ReadAction.computeBlocking(() -> ref[0].getParameterList().getTypeParameterElements()[0]));
    ref[0] = null;

    gcPointerCache(pointer);

    assertInstanceOf(PsiTypeElement.class, ReadAction.computeBlocking(() -> pointer.getElement()));
  }

  @Test
  public void testPointerToEmptyElement2() {
    @Language("JAVA")
    String text = """
      class Foo {
        void foo() {}
      }""";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiMethod[] method = {ReadAction.computeBlocking(
      () -> PsiTreeUtil.findElementOfClassAtOffset(file, file.getText().indexOf("void"), PsiMethod.class, false))};
    SmartPointerEx<PsiModifierList> pointer1 = createPointer(ReadAction.computeBlocking(() -> method[0].getModifierList()));
    SmartPointerEx<PsiTypeParameterList> pointer2 = createPointer(ReadAction.computeBlocking(() -> method[0].getTypeParameterList()));
    method[0] = null;

    gcPointerCache(pointer1, pointer2);

    assertInstanceOf(PsiModifierList.class, ReadAction.computeBlocking(() -> pointer1.getElement()));
    assertInstanceOf(PsiTypeParameterList.class, ReadAction.computeBlocking(() -> pointer2.getElement()));
  }

  @Test
  public void testPointerToReferenceSurvivesRename() {
    @Language("JAVA")
    String text = "class Foo extends Bar {}";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    PsiJavaCodeReferenceElement[] ref = {ReadAction.computeBlocking(
      () -> PsiTreeUtil.findElementOfClassAtOffset(file, file.getText().indexOf("Bar"), PsiJavaCodeReferenceElement.class, false))};
    SmartPointerEx<PsiJavaCodeReferenceElement> pointer = createPointer(ref[0]);
    ref[0] = null;

    gcPointerCache(pointer);

    ref[0] = ReadAction.computeBlocking(
      () -> PsiTreeUtil.findElementOfClassAtOffset(file, file.getText().indexOf("Bar"), PsiJavaCodeReferenceElement.class, false));
    final PsiJavaCodeReferenceElement finalRef = ref[0];
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      finalRef.handleElementRename("BarImpl");
    });

    ReadAction.runBlocking(() -> assertNotNull(pointer.getElement()));
  }

  @Test
  public void testNonAnchoredStubbedElement() {
    @Language("JAVA")
    String text = "class Foo { { @NotNull String foo; } }";
    PsiFile file = heavyFixture.get().configureByText(JavaFileType.INSTANCE, text);
    StubTree[] stubTree = {ReadAction.computeBlocking(() -> ((PsiFileImpl)file).getStubTree())};
    assertNotNull(stubTree[0]);
    PsiElement[] anno = {ReadAction.computeBlocking(
      () -> stubTree[0].getPlainList().stream().map(StubElement::getPsi).filter(psiElement -> psiElement instanceof PsiAnnotation).findFirst().get())};

    SmartPsiElementPointer<PsiElement> pointer = createPointer(anno[0]);
    ReadAction.runBlocking(() -> assertNotNull(((PsiFileImpl)file).getStubTree()));

    stubTree[0] = null;
    anno[0] = null;
    gcPointerCache(pointer);

    insertString(ReadAction.computeBlocking(() -> file.getViewProvider().getDocument()), 0, " ");
    commitAllDocuments();

    ReadAction.runBlocking(() -> assertNotNull(pointer.getElement()));
  }

  @NotNull
  private <T extends PsiElement> SmartPointerEx<T> createPointer(T element) {
    return ReadAction.computeBlocking(() -> (SmartPointerEx<T>)getPointerManager().createSmartPsiElementPointer(element));
  }

  @Test
  public void testCommentingField() throws Exception {
    @Language("JAVA")
    String text = """
      class A {
          int x;
          int y;
      }""";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().createFile("a.java", text);
    PsiField[] fields = ReadAction.computeBlocking(() -> file.getClasses()[0].getFields());
    SmartPointerEx<PsiField> pointer0 = createPointer(fields[0]);
    SmartPointerEx<PsiField> pointer1 = createPointer(fields[1]);

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      Document document = file.getViewProvider().getDocument();
      assert document != null;
      document.insertString(file.getText().indexOf("int"), "//");
      PsiDocumentManager.getInstance(myProject).commitDocument(document);
    });

    ReadAction.runBlocking(() -> {
      assertNull(pointer0.getElement());
      assertEquals("y", pointer1.getElement().getName());
    });
  }

  @Test
  public void testAnchorInfoHasRange() throws Exception {
    @Language("JAVA")
    String text = "class C1{}";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().createFile("a.java", text);
    ReadAction.runBlocking(() -> {
      assertNotNull(((PsiFileImpl) file).getStubTree());
      PsiClass psiClass = file.getClasses()[0];

      Segment range = createPointer(psiClass).getRange();
      assertNotNull(range);
      assertEquals(psiClass.getNameIdentifier().getTextRange(), TextRange.create(range));
    });

    PsiJavaFile file2 = (PsiJavaFile)heavyFixture.get().createFile("b.java", "class C2{}");
    ReadAction.runBlocking(() -> {
      assertNotNull(((PsiFileImpl) file2).getStubTree());
      PsiClass psiClass = file2.getClasses()[0];

      Segment range = createPointer(psiClass).getPsiRange();
      assertNotNull(range);
      assertEquals(psiClass.getNameIdentifier().getTextRange(), TextRange.create(range));
    });
  }

  @Test
  public void testDifferentHashCodesForDifferentElementsInOneFile() throws Exception {
    @Language("JAVA")
    String text = "class Foo { void foo(); }";
    PsiFile file = heavyFixture.get().createFile("a.java", text);
    ReadAction.runBlocking(() -> {
      PsiClass clazz = ((PsiJavaFile)file).getClasses()[0];
      assertFalse(createPointer(clazz).hashCode() == createPointer(clazz.getMethods()[0]).hashCode());
    });
  }

  @Test
  public void testImportListPointerSurvivesImportAddition() throws Exception {
    @Language("JAVA")
    String text = "import foo.Bar;\nclass Foo {}";
    PsiJavaFile file = (PsiJavaFile)heavyFixture.get().createFile("a.java", text);
    SmartPointerEx<PsiImportList> pointer = createPointer(ReadAction.computeBlocking(() -> file.getImportList()));
    Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      document.insertString(document.getText().indexOf("class"), "import foo.Goo;\n");
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });
    ReadAction.runBlocking(() -> {
      assertEquals(file.getImportList(), pointer.getElement());
      assertThat(file.getImportList().getImportStatements()).hasSize(2);
    });

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      document.insertString(0, " ");
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
      document.deleteString(0, document.getText().indexOf("\nimport"));
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });
    ReadAction.runBlocking(() -> {
      assertEquals(file.getImportList(), pointer.getElement());
      assertThat(file.getImportList().getImportStatements()).hasSize(1);
    });
  }

  @Test
  public void testNoAstLoadingOnFileRename() throws Exception {
    @Language("JAVA")
    String text = "class A {}";
    PsiFile psiFile = heavyFixture.get().createFile("a.java", text);
    SmartPointerEx<PsiClass> pointer = createPointer(ReadAction.computeBlocking(() -> ((PsiJavaFile)psiFile).getClasses()[0]));
    assertFalse(((PsiFileImpl)psiFile).isContentsLoaded());

    VirtualFile file = psiFile.getVirtualFile();
    WriteAction.runAndWait(() -> file.rename(this, "b.java"));

    ReadAction.runBlocking(() -> {
      assertTrue(psiFile.isValid());
      assertEquals(((PsiJavaFile)psiFile).getClasses()[0], pointer.getElement());
    });

    assertFalse(((PsiFileImpl)psiFile).isContentsLoaded());
  }

  @Test
  public void testDoubleRemoveIsAnError() throws Exception {
    DefaultLogger.disableStderrDumping(heavyFixture.get().getTestRootDisposable());
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      @Language("JAVA")
      String text = "class A {}";
      SmartPointerEx<PsiFile> pointer = createPointer(heavyFixture.get().createFile("a.java", text));
      ReadAction.runBlocking(() -> getPointerManager().removePointer(pointer));
      try {
        ReadAction.runBlocking(() -> getPointerManager().removePointer(pointer));
        fail("Should have failed");
      }
      catch (AssertionError e) {
        assertTrue(e.getMessage().contains("Double smart pointer removal"), e.getMessage());
      }
    });
  }

  @Test
  public void testStubSmartPointersAreCreatedEvenInAstPresence() throws Exception {
    @Language("JAVA")
    String text = "class A {}";
    PsiJavaFileImpl file = (PsiJavaFileImpl)heavyFixture.get().createFile("a.java", text);
    ReadAction.runBlocking(() -> assertNotNull(file.getNode()));
    SmartPointerEx<PsiClass> pointer = createPointer(ReadAction.computeBlocking(() -> file.getClasses()[0]));

    GCWatcher.tracking(ReadAction.computeBlocking(() -> file.getNode())).ensureCollected();
    ReadAction.runBlocking(() -> {
      assertNull(file.getTreeElement());

      assertNotNull(pointer.getElement());
      assertNull(file.getTreeElement());
    });
  }

  @Test
  public void testSurviveAfterWholeTextReplace() throws Exception {
    @Language("JAVA")
    String text = """
      class A {void foo() {
        //comment

      }
      void bar() {}
      void bar2() {}
      void bar3() {}
      void bar4() {}
      }""";
    PsiJavaFileImpl file = (PsiJavaFileImpl)heavyFixture.get().createFile("a.java", text);
    SmartPointerEx<PsiMethod> pointer = createPointer(ReadAction.computeBlocking(() -> file.getClasses()[0].getMethods()[1]));

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      file.getViewProvider().getDocument().setText(text.replace("//comment", "//a\n//multiline\n// comment"));
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });

    ReadAction.runBlocking(() -> assertEquals(file.getClasses()[0].getMethods()[1], pointer.getElement()));
  }

  @Test
  public void testRangePointerSurvivesLanguageChange() throws Exception {
    PsiFile file = heavyFixture.get().createFile("a.java", "abc");
    SmartPsiFileRange pointer = ReadAction.computeBlocking(() -> getPointerManager().createSmartPsiFileRangePointer(file, TextRange.from(0, 1)));
    assertInstanceOf(PsiJavaFile.class, ReadAction.computeBlocking(() -> pointer.getElement()));

    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      Document document = file.getViewProvider().getDocument();
      file.setName("a.txt");
      document.insertString(0, "ddd");
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });

    ReadAction.runBlocking(() -> {
      assertInstanceOf(PsiPlainTextFile.class, pointer.getElement());
      assertEquals(TextRange.from(3, 1), TextRange.create(pointer.getRange()));
    });
  }

  @Test
  public void testFileRangeWithUnicode() throws Exception {
    PsiFile file = heavyFixture.get().createFile("a.java", "Ы");
    ReadAction.runBlocking(() -> {
      assertEquals(1, file.getTextLength());
      SmartPsiFileRange pointer = getPointerManager().createSmartPsiFileRangePointer(file, TextRange.from(0, file.getTextLength()));
      assertEquals(TextRange.from(0, 1), TextRange.create(pointer.getPsiRange()));
      assertEquals(TextRange.from(0, 1), TextRange.create(pointer.getRange()));
    });

  }

  @Test
  public void testSurviveOnDocumentChangeAround() throws Exception {
    @Language("JAVA")
    String text = "class Foo {}";
    PsiFile file = heavyFixture.get().createFile("a.java", text);
    SmartPointerEx<PsiClass> pointer = createPointer(ReadAction.computeBlocking(() -> ((PsiJavaFile)file).getClasses()[0]));
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      @Language("JAVA")
      String text2 = " class Foo {} ";
      file.getViewProvider().getDocument().setText(text2);
      PsiDocumentManager.getInstance(myProject).commitAllDocuments();
    });
    ReadAction.runBlocking(() -> assertNotNull(pointer.getElement()));
  }

  // if the assertion is to be removed, please ensure that the test in IDEA-182567 passes
  @Test
  public void testCreatingPointerInsidePsiListenerProhibited() throws Exception {
    DefaultLogger.disableStderrDumping(heavyFixture.get().getTestRootDisposable());
    // the error is logged in the write command on the EDT, and the logged errors are collected for the current thread only
    EdtTestUtil.runInEdtAndWait(() -> TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      @Language("JAVA")
      String text = "class Foo { { int a; } }";
      PsiFile file = heavyFixture.get().createFile("a.java", text);

      try {
        WriteCommandAction.runWriteCommandAction(myProject, () -> {
          PsiLocalVariable var = PsiTreeUtil.findElementOfClassAtOffset(file, file.getText().indexOf("int"), PsiLocalVariable.class, false);
          PsiTreeChangeAdapter listener = new PsiTreeChangeAdapter() {
            @Override
            public void childAdded(@NotNull PsiTreeChangeEvent event) {
              createPointer(var);
            }
          };
          Disposable disposable = Disposer.newDisposable();
          PsiManager.getInstance(myProject).addPsiTreeChangeListener(listener, disposable);
          try {
            var.getModifierList().setModifierProperty(PsiModifier.FINAL, true);
          }
          finally {
            Disposer.dispose(disposable);
          }
        });
        fail();
      }
      catch (AssertionError e) {
        assertTrue(e.getMessage().contains("must not be created"), e.getMessage());
      }
    }));
  }

  @Test
  public void testCanRestoreErrorElementsAtSameOffset() throws Exception {
    String text = "class Foo { void foo() { if(IdeaLogger.ourErrorsOccurred != null) try(hrow IdeaLogger.ourErrorsOccurred; } }";
    PsiFile file = heavyFixture.get().createFile("a.java",
                                                 text);
    ReadAction.runBlocking(() -> {
      for (PsiElement element : SyntaxTraverser.psiTraverser(file)) {
        SmartPointerEx<PsiElement> pointer = createPointer(element);
        assertEquals(element, pointer.getElement());
      }
    });
  }

  @Test
  public void testDoNotLeakLightVirtualFileSmartPointersReachableViaDocument() {
    Key<SmartPointerEx<PsiClass>> key = Key.create("smart pointer test");

    Runnable createFileAndPointer = () -> {
      PsiFile file = PsiFileFactory.getInstance(myProject).createFileFromText("a.java", JavaLanguage.INSTANCE, "class Foo {}", true, false);
      SmartPointerEx<PsiClass> pointer = createPointer(((PsiJavaFile)file).getClasses()[0]);
      file.getViewProvider().getDocument().putUserData(key, pointer);
    };
    ReadAction.runBlocking(() -> createFileAndPointer.run());

    GCUtil.tryGcSoftlyReachableObjects();
    SmartPointerTracker.processQueue();
    LeakHunter.checkLeak(LeakHunter.allRoots(), Document.class, d -> !(d instanceof FrozenDocument) && d.getUserData(key) != null);
  }

  @Test
  public void testNonPhysicalPointersSurviveLikePhysical() {
    String text = "class Foo { }";
    PsiFile file = ReadAction.computeBlocking(
      () -> PsiFileFactory.getInstance(myProject).createFileFromText("a.java", JavaLanguage.INSTANCE, text, false, false));
    Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());

    PsiWhiteSpace whiteSpace = ReadAction.computeBlocking(() -> assertInstanceOf(PsiWhiteSpace.class, file.findElementAt(text.indexOf('{') + 1)));
    SmartPointerEx<PsiWhiteSpace> pointer = createPointer(whiteSpace);

    // the change of the non-physical PSI needs the write-intent lock, as on JUnit 3
    EdtTestUtil.runInEdtAndWait(() -> whiteSpace.replace(PsiParserFacade.getInstance(myProject).createWhiteSpaceFromText("   ")));
    ReadAction.runBlocking(() -> {
      assertFalse(whiteSpace.isValid());
      assertSame(file.findElementAt(text.indexOf('{') + 1), pointer.getElement());

      assertEquals("class Foo {   }", document.getText());
    });
  }

  @Test
  public void testPointedBinaryFilesCanBeGcEd() throws Exception {
    VirtualFile vFile = heavyFixture.get().createFile("a.jar", "").getVirtualFile();
    assertInstanceOf(PsiBinaryFile.class, ReadAction.computeBlocking(() -> myPsiManager.findFile(vFile)));
    SmartPointerEx<PsiFile> pointer = createPointer(ReadAction.computeBlocking(() -> myPsiManager.findFile(vFile)));

    GCWatcher.tracking(ReadAction.computeBlocking(() -> myPsiManager.findFile(vFile))).ensureCollected();
    assertInstanceOf(PsiBinaryFile.class, ReadAction.computeBlocking(() -> pointer.getElement()));
  }

  @Test
  public void testRangePointersSurviveNonPhysicalTextAddition() {
    checkRangePointersSurviveNonPhysicalTextAddition(true);
    checkRangePointersSurviveNonPhysicalTextAddition(false);
  }

  private void checkRangePointersSurviveNonPhysicalTextAddition(boolean eventSystemEnabled) {
    String text1 = "import a.Foo1Bar;";
    String text2 = "import a.Foo2Bar;";
    PsiFileFactory factory = PsiFileFactory.getInstance(myProject);

    PsiJavaFile file = ReadAction.computeBlocking(() -> (PsiJavaFile)factory
      .createFileFromText("a.java", JavaLanguage.INSTANCE, text2, eventSystemEnabled, false));
    Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());

    PsiImportStatement statement = ReadAction.computeBlocking(() -> file.getImportList().getImportStatements()[0]);
    SmartPsiFileRange pointer = ReadAction.computeBlocking(
      () -> getPointerManager().createSmartPsiFileRangePointer(file, statement.getImportReference().getTextRange()));
    WriteCommandAction.runWriteCommandAction(myProject, () -> {
      file.getImportList().add(createImportFromText(text1));
    });

    ReadAction.runBlocking(() -> {
      assertEquals(text2, statement.getText());
      assertEquals(statement.getImportReference().getTextRange(), pointer.getRange());
      assertTrue(document.getText().startsWith(text1), document.getText());
    });
  }

  private PsiImportStatement createImportFromText(String text) {
    return ((PsiJavaFile)PsiFileFactory.getInstance(myProject).createFileFromText("a.java", JavaLanguage.INSTANCE, text))
      .getImportList().getImportStatements()[0];
  }
}
