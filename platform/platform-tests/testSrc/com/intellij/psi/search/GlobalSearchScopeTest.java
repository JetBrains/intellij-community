// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi.search;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiManager;
import com.intellij.psi.ResolveScopeEnlarger;
import com.intellij.psi.impl.ResolveScopeManager;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Function;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.moduleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GlobalSearchScopeTest {
  @SuppressWarnings("deprecation")
  private final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);
  private final TestFixture<Module> moduleFixture = moduleFixture(projectFixture);
  private final TestFixture<Path> tempDirFixture = tempPathFixture();

  @BeforeEach
  void setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get());
  }

  private @NotNull File createTempDir(@NotNull String prefix) throws IOException {
    return Files.createTempDirectory(tempDirFixture.get(), prefix).toFile();
  }

  private static @NotNull VirtualFile getVirtualFile(@NotNull File file) {
    return Objects.requireNonNull(StandardFileSystems.local().refreshAndFindFileByPath(file.getAbsolutePath()));
  }

  private @NotNull VirtualFile createVirtualDir(@NotNull String prefix) throws IOException {
    return getVirtualFile(createTempDir(prefix));
  }

  private @NotNull VirtualFile createVirtualFile(@NotNull String name) throws IOException {
    return VfsTestUtil.createFile(createVirtualDir("dir"), name);
  }

  @Test
  public void testUniteDirectorySearchScopeDoesNotSOE() throws Exception {
    VirtualFile genRoot = getVirtualFile(createTempDir("genSrcRoot"));
    VirtualFile srcRoot = getVirtualFile(createTempDir("srcRoot"));
    VirtualFile child = VfsTestUtil.createDir(srcRoot, "child");
    GlobalSearchScope childScope = GlobalSearchScopesCore.directoryScope(projectFixture.get(), child, true);

    GlobalSearchScope directoryScope = GlobalSearchScopesCore.directoryScope(projectFixture.get(), srcRoot, true);
    GlobalSearchScope scope = GlobalSearchScope.EMPTY_SCOPE.uniteWith(directoryScope);
    assertSame(scope, directoryScope);
    scope = scope.uniteWith(directoryScope);
    assertSame(scope, directoryScope);

    scope = scope.uniteWith(childScope);
    assertSame(scope, directoryScope);

    GlobalSearchScope s = childScope;
    int N = 1000;
    VirtualFile[] d = new VirtualFile[N];
    for (int i=0; i< N;i++) {
      d[i] = VfsTestUtil.createDir(srcRoot, "d"+i);
      GlobalSearchScope united = s.uniteWith(GlobalSearchScopesCore.directoryScope(projectFixture.get(), d[i], true));
      assertNotSame(s, united);
      s = united;
      assertTrue(s instanceof GlobalSearchScopesCore.DirectoriesScope);
    }
    for (VirtualFile file : d) {
      VirtualFile f = VfsTestUtil.createFile(file, "f");
      assertTrue(s.contains(f));
    }
    assertFalse(s.contains(genRoot));

    assertSame(s.uniteWith(childScope), s);
    assertSame(s.uniteWith(s), s);
  }

  @Test
  public void testNotScope() throws IOException {
    VirtualFile moduleRoot = createVirtualDir("dir");
    ModuleRootModificationUtil.addContentRoot(moduleFixture.get(), moduleRoot.getPath());

    GlobalSearchScope projectScope = GlobalSearchScope.projectScope(projectFixture.get());
    assertFalse(projectScope.isSearchInLibraries());
    assertTrue(projectScope.isSearchInModuleContent(moduleFixture.get()));
    assertTrue(projectScope.contains(moduleRoot));

    GlobalSearchScope notProjectScope = GlobalSearchScope.notScope(projectScope);
    assertTrue(notProjectScope.isSearchInLibraries());
    assertFalse(notProjectScope.contains(moduleRoot));

    GlobalSearchScope allScope = GlobalSearchScope.allScope(projectFixture.get());
    assertTrue(allScope.isSearchInLibraries());
    assertTrue(allScope.contains(moduleRoot));

    GlobalSearchScope notAllScope = GlobalSearchScope.notScope(allScope);
    assertFalse(notAllScope.contains(moduleRoot));
  }

  @Test
  public void testIntersectionPreservesOrderInCaseClientsWantToPutCheaperChecksFirst() throws IOException {
    AtomicInteger targetCalled = new AtomicInteger();
    GlobalSearchScope alwaysTrue = new DelegatingGlobalSearchScope(new EverythingGlobalScope()) {
      @Override
      public boolean contains(@NotNull VirtualFile file) {
        return true;
      }
    };
    GlobalSearchScope target = new DelegatingGlobalSearchScope(new EverythingGlobalScope()) {
      @Override
      public boolean contains(@NotNull VirtualFile file) {
        targetCalled.incrementAndGet();
        return true;
      }
    };
    GlobalSearchScope trueIntersection = target.intersectWith(alwaysTrue);

    VirtualFile file1 = createVirtualFile("file1");
    VirtualFile file2 = createVirtualFile("file2");

    assertTrue(trueIntersection.contains(file2));
    assertEquals(1, targetCalled.get());

    assertFalse(GlobalSearchScope.fileScope(projectFixture.get(), file1).intersectWith(trueIntersection).contains(file2));
    assertEquals(1, targetCalled.get());
  }

  @Test
  public void testDirScopeSearchInLibraries() throws IOException {
    VirtualFile libRoot = getVirtualFile(createTempDir("libRoot"));
    VirtualFile contentRoot = getVirtualFile(createTempDir("contentRoot"));

    PsiTestUtil.removeAllRoots(moduleFixture.get(), null);
    PsiTestUtil.addContentRoot(moduleFixture.get(), contentRoot);
    PsiTestUtil.addLibrary(moduleFixture.get(), libRoot.getPath());

    assertTrue(GlobalSearchScopesCore.directoryScope(projectFixture.get(), libRoot, true).isSearchInLibraries());
    assertTrue(GlobalSearchScopesCore.directoriesScope(projectFixture.get(), true, libRoot, contentRoot).isSearchInLibraries());
  }

  @Test
  public void testDirScopeAlsoContainsItsRoot() throws IOException {
    VirtualFile dir1 = getVirtualFile(createTempDir("dir1"));
    VirtualFile dir2 = getVirtualFile(createTempDir("dir2"));

    assertTrue(GlobalSearchScopesCore.directoryScope(projectFixture.get(), dir1, true).contains(VfsTestUtil.createFile(dir1, "child1")));

    assertTrue(GlobalSearchScopesCore.directoryScope(projectFixture.get(), dir1, true).contains(dir1));
    assertTrue(GlobalSearchScopesCore.directoryScope(projectFixture.get(), dir1, false).contains(dir1));
    assertFalse(GlobalSearchScopesCore.directoryScope(projectFixture.get(), dir1, true).contains(dir2));

    assertTrue(GlobalSearchScopesCore.directoriesScope(projectFixture.get(), true, dir1, dir2).contains(dir1));
    assertTrue(GlobalSearchScopesCore.directoriesScope(projectFixture.get(), true, dir1, dir2).contains(dir2));
    assertTrue(GlobalSearchScopesCore.directoriesScope(projectFixture.get(), false, dir1, dir2).contains(dir2));
  }

  @Test
  public void testUnionWithEmptyScopeMustNotAffectCompare() throws IOException {
    VirtualFile moduleRoot = createVirtualDir("dir");
    assertNotNull(moduleRoot);
    PsiTestUtil.addSourceRoot(moduleFixture.get(), moduleRoot);
    VirtualFile moduleRoot2 = createVirtualDir("dir");
    assertNotNull(moduleRoot2);
    PsiTestUtil.addSourceRoot(moduleFixture.get(), moduleRoot2);

    GlobalSearchScope modScope = moduleFixture.get().getModuleScope();
    int compare = modScope.compare(moduleRoot, moduleRoot2);
    assertTrue(compare != 0);
    GlobalSearchScope union = modScope.uniteWith(GlobalSearchScope.EMPTY_SCOPE);
    int compare2 = union.compare(moduleRoot, moduleRoot2);
    assertEquals(compare, compare2);

    assertEquals(modScope.compare(moduleRoot2, moduleRoot), union.compare(moduleRoot2, moduleRoot));
  }

  @Test
  public void testIsInScopeDoesNotAcceptRandomNonPhysicalFilesByDefault() {
    ReadAction.run(() -> {
      PsiFile file = PsiFileFactory.getInstance(projectFixture.get()).createFileFromText(PlainTextLanguage.INSTANCE, "");
      VirtualFile vFile = file.getViewProvider().getVirtualFile();

      assertFalse(GlobalSearchScope.allScope(projectFixture.get()).contains(vFile));
      assertFalse(PsiSearchScopeUtil.isInScope(GlobalSearchScope.allScope(projectFixture.get()), file));

      assertTrue(file.getResolveScope().contains(vFile));
      assertTrue(PsiSearchScopeUtil.isInScope(file.getResolveScope(), file));
    });
  }

  @Test
  public void testPsiCopyResolveScopeMirrorsOriginalButIncludesTheCopy() throws IOException {
    Module anotherModule = WriteAction.computeAndWait(
      () -> ModuleManager.getInstance(projectFixture.get()).newNonPersistentModule("another", ""));
    VirtualFile anotherRoot = createVirtualDir("anotherRoot");
    PsiTestUtil.addSourceContentToRoots(anotherModule, anotherRoot);

    VirtualFile file = createVirtualFile("a.txt");
    PsiTestUtil.addSourceContentToRoots(moduleFixture.get(), file.getParent());
    ReadAction.run(() -> {
      PsiFile psi = PsiManager.getInstance(projectFixture.get()).findFile(file);

      PsiFile copyPsi = (PsiFile)psi.copy();
      VirtualFile copyFile = copyPsi.getViewProvider().getVirtualFile();

      Function<GlobalSearchScope, List<Boolean>> checkContains = scope ->
        List.of(scope.contains(file), scope.contains(anotherRoot), scope.contains(copyFile));

      assertEquals(List.of(true, false, false), checkContains.fun(psi.getResolveScope()));
      assertEquals(List.of(true, false, false), checkContains.fun(ResolveScopeManager.getInstance(projectFixture.get()).getDefaultResolveScope(file)));

      assertEquals(List.of(true, false, true), checkContains.fun(copyPsi.getResolveScope()));
      assertEquals(List.of(true, false, true), checkContains.fun(ResolveScopeManager.getInstance(projectFixture.get()).getDefaultResolveScope(copyFile)));
    });
  }

  @Test
  public void testDefaultResolveScopeIsCachedWhileVirtualFileIsAlive(@TestDisposable Disposable testRootDisposable) throws IOException {
    VirtualFile file = createVirtualFile("cached.txt");
    PsiTestUtil.addSourceContentToRoots(moduleFixture.get(), file.getParent());

    AtomicInteger computations = new AtomicInteger();
    ResolveScopeEnlarger.EP_NAME.getPoint().registerExtension(new ResolveScopeEnlarger() {
      @Override
      public @Nullable SearchScope getAdditionalResolveScope(@NotNull VirtualFile f, @NotNull Project project) {
        if (f.equals(file)) {
          computations.incrementAndGet();
        }
        return null;
      }
    }, testRootDisposable);

    ResolveScopeManager manager = ResolveScopeManager.getInstance(projectFixture.get());
    GlobalSearchScope first = ReadAction.compute(() -> manager.getDefaultResolveScope(file));
    assertEquals(1, computations.get());

    for (int i = 0; i < 3; i++) {
      //noinspection CallToSystemGC
      System.gc();
    }

    GlobalSearchScope second = ReadAction.compute(() -> manager.getDefaultResolveScope(file));
    assertSame(first, second);
    assertEquals(1, computations.get());
  }

  @Test
  public void testUnionWithEmptyAndUnion() {
    GlobalSearchScope scope = GlobalSearchScope.EMPTY_SCOPE.uniteWith(GlobalSearchScope.EMPTY_SCOPE);
    assertEquals(GlobalSearchScope.EMPTY_SCOPE, scope);
    GlobalSearchScope scope2 = GlobalSearchScope.union(new GlobalSearchScope[]{GlobalSearchScope.EMPTY_SCOPE, GlobalSearchScope.EMPTY_SCOPE});
    assertEquals(GlobalSearchScope.EMPTY_SCOPE, scope2);
    GlobalSearchScope p = GlobalSearchScope.projectScope(projectFixture.get());
    GlobalSearchScope scope3 = GlobalSearchScope.union(new GlobalSearchScope[]{GlobalSearchScope.EMPTY_SCOPE, p, GlobalSearchScope.EMPTY_SCOPE});
    assertEquals(p, scope3);

    GlobalSearchScope m = GlobalSearchScope.moduleScope(moduleFixture.get());
    GlobalSearchScope pm = m.uniteWith(p);
    assertNotEquals(m, pm);

    GlobalSearchScope scope4 = GlobalSearchScope.union(new GlobalSearchScope[]{GlobalSearchScope.EMPTY_SCOPE, p, GlobalSearchScope.EMPTY_SCOPE, pm, m});
    assertEquals(pm, scope4);
  }

  @Test
  public void testProjectEverythingScopeDoesNotContainNonIndexableFiles() throws Exception {
    GlobalSearchScope scope = GlobalSearchScope.everythingScope(projectFixture.get());

    VirtualFile contentRoot = getVirtualFile(createTempDir("contentRoot"));
    PsiTestUtil.removeAllRoots(moduleFixture.get(), null);
    PsiTestUtil.addContentRoot(moduleFixture.get(), contentRoot);

    assertTrue(scope.contains(contentRoot));

    VirtualFile fileOutsideIndexingScope = getVirtualFile(createTempDir("outsideIndexingScope"));
    assertFalse(scope.contains(fileOutsideIndexingScope));
  }
}