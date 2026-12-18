// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.dependenciesCache;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.extensions.impl.ExtensionPointImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.RootsChangeRescanningInfo;
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.SyntheticLibrary;
import com.intellij.openapi.roots.ex.ProjectRootManagerEx;
import com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy;
import com.intellij.openapi.roots.impl.indexing.DirectorySpec;
import com.intellij.openapi.roots.impl.indexing.ProjectStructureDslKt;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.TestModeFlags;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.ProjectModelTestUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ThreeState;
import com.intellij.util.indexing.IndexableSetContributor;
import com.intellij.util.indexing.dependenciesCache.DependenciesIndexedStatusService.StatusMark;
import com.intellij.util.indexing.roots.kind.IndexableSetContributorOrigin;
import com.intellij.util.indexing.roots.kind.ModuleRootOrigin;
import com.intellij.util.indexing.roots.kind.SyntheticLibraryOrigin;
import kotlin.Pair;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.jps.model.java.JavaSourceRootType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static com.intellij.testFramework.ProjectModelTestUtil.newVirtualDirectory;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.vfsDeletedTempPathFixture;
import static com.intellij.util.ThreeState.UNSURE;
import static com.intellij.util.ThreeState.YES;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestApplication
public abstract class DependenciesIndexedStatusServiceBaseTest {
  protected final TestFixture<Path> projectDirFixture = vfsDeletedTempPathFixture();
  protected final TestFixture<Project> projectFixture = projectFixture(projectDirFixture, OpenProjectTask.build(), true);
  protected final TestFixture<Disposable> disposableFixture = disposableFixture();
  protected final TestFixture<Path> tempDirectoryFixture = vfsDeletedTempPathFixture();

  @BeforeEach
  public void enableDependenciesIndexedStatusService(@TestDisposable Disposable disposable) {
    TestModeFlags.set(DependenciesIndexedStatusService.ENFORCEMENT_USAGE_TEST_MODE_FLAG, true, disposable);
  }

  protected void setUp(
    List<AdditionalLibraryRootsProvider> providers,
    List<IndexableSetContributor> contributors,
    List<DirectoryIndexExcludePolicy> policies,
    Disposable disposable
  ) {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      ((ExtensionPointImpl<@NotNull AdditionalLibraryRootsProvider>)AdditionalLibraryRootsProvider.EP_NAME.getPoint()).
        maskAll(providers, disposable, true);

      ((ExtensionPointImpl<@NotNull IndexableSetContributor>)IndexableSetContributor.EP_NAME.getPoint()).
        maskAll(contributors, disposable, true);

      ((ExtensionPointImpl<@NotNull DirectoryIndexExcludePolicy>)DirectoryIndexExcludePolicy.EP_NAME.getPoint(getProject())).
        maskAll(policies, disposable, true);

      fireRootsChangedTotalRescan(RootsChangeRescanningInfo.TOTAL_RESCAN);
    }));
  }

  public static class AdditionalLibraryProviderTest extends DependenciesIndexedStatusServiceBaseTest {
    private final List<VirtualFile> libraryRootsNoId = new ArrayList<>();
    private final List<VirtualFile> libraryRootsId1 = new ArrayList<>();
    private final List<VirtualFile> libraryRootsId2 = new ArrayList<>();

    @BeforeEach
    public void setUp(@TestDisposable Disposable disposable) {
      var provider = new AdditionalLibraryRootsProvider() {
        @Override
        public @NotNull Collection<SyntheticLibrary> getAdditionalProjectLibraries(@NotNull Project project) {
          var result = new ArrayList<SyntheticLibrary>();
          addLibrary(result, libraryRootsNoId, null);
          addLibrary(result, libraryRootsId1, "ID1");
          addLibrary(result, libraryRootsId2, "ID2");
          return result;
        }
      };
      setUp(List.of(provider), List.of(), List.of(), disposable);
    }

    private static void addLibrary(@NotNull List<SyntheticLibrary> list, @NotNull List<VirtualFile> contentRoots, @Nullable String id) {
      if (contentRoots.isEmpty()) return;
      if (id == null) {
        list.add(SyntheticLibrary.newImmutableLibrary(contentRoots));
      }
      else {
        list.add(SyntheticLibrary.newImmutableLibrary(id, contentRoots, List.of(), Collections.emptySet(), null));
      }
    }

    @AfterEach
    public void tearDown() {
      libraryRootsNoId.clear();
      libraryRootsId1.clear();
      libraryRootsId2.clear();
    }

    @Test
    public void checkAddingSyntheticLibraryRootInSingleLibraryWithoutId() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      libraryRootsNoId.add(first);
      assertRescanningLibraries(YES, first);

      assertNothingToRescan();

      libraryRootsNoId.add(second);
      assertRescanningLibraries(YES, second);

      assertNothingToRescan();

      libraryRootsNoId.remove(second);
      assertNothingToRescan();
    }

    @Test
    public void checkAddingSyntheticLibraryRootInLibraryWithId() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");
      {
        var constantAdditionalLib = newVirtualDirectory(tempDirectoryFixture.get(), "constantAdditionalLib/");
        libraryRootsId1.add(constantAdditionalLib);
        assertRescanningLibraries(YES, constantAdditionalLib);
      }

      assertNothingToRescan();
      libraryRootsId2.add(first);
      assertRescanningLibraries(YES, first);
      assertNothingToRescan();

      libraryRootsId2.add(second);
      assertRescanningLibraries(YES, second);
      assertNothingToRescan();
    }

    @Test
    public void checkAddingSyntheticLibraryRootInNonSingleLibraryWithoutId() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");
      {
        var constantAdditionalLib = newVirtualDirectory(tempDirectoryFixture.get(), "constantAdditionalLib/");
        libraryRootsId1.add(constantAdditionalLib);
        assertRescanningLibraries(YES, constantAdditionalLib);
      }

      assertNothingToRescan();
      libraryRootsNoId.add(first);
      assertRescanningLibraries(YES, first);

      assertRescanningLibraries(UNSURE, first);

      libraryRootsNoId.add(second);
      assertRescanningLibraries(YES, first, second);

      assertRescanningLibraries(UNSURE, first, second);

      libraryRootsNoId.remove(first);
      assertRescanningLibraries(YES, second);
      assertRescanningLibraries(UNSURE, second);
    }

    @Test
    public void checkAddingSyntheticLibraryRootWithCancelledIndexingInSingleLibraryWithoutId() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      libraryRootsNoId.add(first);
      assertRescanningLibraries(ThreeState.NO, first);

      assertRescanningLibraries(UNSURE, first);

      libraryRootsNoId.add(second);
      assertRescanningLibraries(UNSURE, first, second);
      assertRescanningLibraries(ThreeState.NO, second);
      assertRescanningLibraries(UNSURE, first, second);

      libraryRootsNoId.clear();
      assertNothingToRescan();
    }

    @Test
    public void checkSwitchingRootBetweenLibrariesWithIds() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      libraryRootsId1.add(first);
      libraryRootsId2.add(second);
      assertRescanningLibraries(YES, first, second);

      assertNothingToRescan();
      libraryRootsId1.add(second);
      assertRescanningLibraries(YES, second);

      assertNothingToRescan();
      libraryRootsId2.add(first);
      assertRescanningLibraries(YES, first);

      libraryRootsId1.clear();
      libraryRootsId2.clear();
      assertNothingToRescanAndFinishIndexing();

      libraryRootsId1.add(first);
      libraryRootsId2.add(second);
      assertRescanningLibraries(YES, first, second);

      assertNothingToRescan();
      libraryRootsId1.add(second);
      libraryRootsId2.add(first);
      assertRescanningLibraries(YES, first, second);
    }

    @Test
    public void checkReorderingOfRoots() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      libraryRootsId1.add(first);
      libraryRootsId1.add(second);
      assertRescanningLibraries(YES, first, second);
      assertNothingToRescan();

      libraryRootsId1.clear();
      libraryRootsId1.add(second);
      libraryRootsId1.add(first);
      assertNothingToRescan();
    }


    private void assertRescanningLibraries(ThreeState finishIndexingWithStatus, VirtualFile... roots) {
      var statusService = DependenciesIndexedStatusService.getInstance(getProject());
      var statusPair = statusService.getDeltaWithLastIndexedStatus();
      var iterators = statusPair.getFirst();
      var actualRoots = new ArrayList<VirtualFile>();
      for (var iterator : iterators) {
        var origin = assertInstanceOf(SyntheticLibraryOrigin.class, iterator.getOrigin());
        actualRoots.addAll(origin.getRootsToIndex());
      }
      assertThat(actualRoots).contains(roots);

      finishIndexing(finishIndexingWithStatus, statusPair.getSecond(), statusService);
    }
  }

  public static class IndexableSetContributorTest extends DependenciesIndexedStatusServiceBaseTest {
    private final List<VirtualFile> indexableProjectRoots = new ArrayList<>();
    private final List<VirtualFile> indexableRoots = new ArrayList<>();

    @BeforeEach
    public void setUp(@TestDisposable Disposable disposable) {
      var contributor = new IndexableSetContributor() {
        @Override
        public @NotNull Set<VirtualFile> getAdditionalProjectRootsToIndex(@NotNull Project project) {
          return Set.copyOf(indexableProjectRoots);
        }

        @Override
        public @NotNull Set<VirtualFile> getAdditionalRootsToIndex() {
          return Set.copyOf(indexableRoots);
        }
      };
      setUp(List.of(), List.of(contributor), List.of(), disposable);
    }

    @AfterEach
    public void tearDown() {
      indexableProjectRoots.clear();
      indexableRoots.clear();
    }

    @Test
    public void checkAddingAppRoots() {
      doCheckAddingRoots(indexableRoots);
    }

    @Test
    public void checkAddingProjectRoots() {
      doCheckAddingRoots(indexableProjectRoots);
    }

    private void doCheckAddingRoots(List<VirtualFile> roots) {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      roots.add(first);
      assertRescanningIndexableSets(YES, first);

      assertNothingToRescan();

      roots.add(second);
      assertRescanningIndexableSets(YES, second);

      assertNothingToRescan();
      roots.remove(second);
      assertNothingToRescan();
    }

    @Test
    public void checkSwitchingRootBetweenProjectAndApplicationRoots() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      indexableProjectRoots.add(first);
      indexableRoots.add(second);
      assertRescanningIndexableSets(YES, first, second);

      assertNothingToRescan();
      indexableProjectRoots.add(second);
      assertRescanningIndexableSets(YES, second);

      assertNothingToRescan();
      indexableRoots.add(first);
      assertRescanningIndexableSets(YES, first);

      indexableProjectRoots.clear();
      indexableRoots.clear();
      assertNothingToRescanAndFinishIndexing();

      indexableProjectRoots.add(first);
      indexableRoots.add(second);
      assertRescanningIndexableSets(YES, first, second);

      assertNothingToRescan();
      indexableProjectRoots.add(second);
      indexableRoots.add(first);
      assertRescanningIndexableSets(YES, first, second);
    }

    @Test
    public void checkAddingProjectRootsWithCancelledIndexing() {
      doCheckAddingRootsWithCancelledIndexing(indexableProjectRoots);
    }

    @Test
    public void checkAddingApplicationRootsWithCancelledIndexing() {
      doCheckAddingRootsWithCancelledIndexing(indexableRoots);
    }

    private void doCheckAddingRootsWithCancelledIndexing(List<VirtualFile> roots) {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      roots.add(first);
      assertRescanningIndexableSets(ThreeState.NO, first);

      assertRescanningIndexableSets(UNSURE, first);

      roots.add(second);
      assertRescanningIndexableSets(UNSURE, first, second);
      assertRescanningIndexableSets(ThreeState.NO, second);
      assertRescanningIndexableSets(UNSURE, first, second);

      roots.clear();
      assertNothingToRescan();
    }

    @Test
    public void checkReorderingOfRoots() {
      var first = newVirtualDirectory(tempDirectoryFixture.get(), "first/");
      var second = newVirtualDirectory(tempDirectoryFixture.get(), "second/");

      assertNothingToRescan();
      indexableRoots.add(first);
      indexableRoots.add(second);
      assertRescanningIndexableSets(YES, first, second);
      assertNothingToRescan();

      indexableRoots.clear();
      indexableRoots.add(second);
      indexableRoots.add(first);
      assertNothingToRescan();

      assertNothingToRescan();
      indexableProjectRoots.add(first);
      indexableProjectRoots.add(second);
      assertRescanningIndexableSets(YES, first, second);
      assertNothingToRescan();

      indexableProjectRoots.clear();
      indexableProjectRoots.add(second);
      indexableProjectRoots.add(first);
      assertNothingToRescan();
    }

    private void assertRescanningIndexableSets(ThreeState finishIndexingWithStatus, VirtualFile... roots) {
      var statusService = DependenciesIndexedStatusService.getInstance(getProject());
      var statusPair = statusService.getDeltaWithLastIndexedStatus();
      var iterators = statusPair.getFirst();
      var actualRoots = new ArrayList<VirtualFile>();
      for (var iterator : iterators) {
        var origin = assertInstanceOf(IndexableSetContributorOrigin.class, iterator.getOrigin());
        actualRoots.addAll(origin.getRootsToIndex());
      }
      assertThat(actualRoots).contains(roots);

      finishIndexing(finishIndexingWithStatus, statusPair.getSecond(), statusService);
    }
  }

  public static class DirectoryIndexExcludePolicyTest extends DependenciesIndexedStatusServiceBaseTest {
    private final List<String> excludedUrls = new ArrayList<>();

    @BeforeEach
    public void setUp(@TestDisposable Disposable disposable) {
      var policy = new DirectoryIndexExcludePolicy() {
        @Override
        public String @NotNull [] getExcludeUrlsForProject() {
          return ArrayUtil.toStringArray(excludedUrls);
        }
      };
      setUp(List.of(), List.of(), List.of(policy), disposable);
    }

    @AfterEach
    public void tearDown() {
      excludedUrls.clear();
    }

    @Test
    public void checkExcludingProjectPart() {
      var firstDirSpec = new Ref<DirectorySpec>();
      var secondDirSpec = new Ref<DirectorySpec>();
      EdtTestUtil.runInEdtAndWait(() -> ProjectStructureDslKt.createJavaModule(getProject(), newVirtualDirectory(projectDirFixture.get(), "module"), "module", moduleContentBuilder -> {
        moduleContentBuilder.source("sourceRoot", JavaSourceRootType.SOURCE, contentBuilder -> {
          firstDirSpec.set(contentBuilder.dir("first", _ -> Unit.INSTANCE));
          secondDirSpec.set(contentBuilder.dir("second", _ -> Unit.INSTANCE));
          return Unit.INSTANCE;
        });
        return Unit.INSTANCE;
      }));
      var firstDir = ProjectStructureDslKt.resolveVirtualFile(firstDirSpec.get());
      var secondDir = ProjectStructureDslKt.resolveVirtualFile(secondDirSpec.get());

      assertNothingToRescan();
      updateExcludedRoots(urls -> {
        urls.add(firstDir.getUrl());
        urls.add(secondDir.getUrl());
      });
      assertNothingToRescanAndFinishIndexing();

      updateExcludedRoots(urls -> urls.clear());
      assertRescanningProjectContent(UNSURE, firstDir, secondDir);

      updateExcludedRoots(urls -> {
        urls.add(secondDir.getUrl());
      });
      assertRescanningProjectContent(YES, firstDir);

      updateExcludedRoots(urls -> urls.clear());
      assertRescanningProjectContent(YES, secondDir);
    }

    @Test
    public void checkReorderingExcludingProjectPart() {
      var firstDirSpec = new Ref<DirectorySpec>();
      var secondDirSpec = new Ref<DirectorySpec>();
      EdtTestUtil.runInEdtAndWait(() -> ProjectStructureDslKt.createJavaModule(getProject(), newVirtualDirectory(projectDirFixture.get(), "module"), "module", moduleContentBuilder -> {
        moduleContentBuilder.source("sourceRoot", JavaSourceRootType.SOURCE, contentBuilder -> {
          firstDirSpec.set(contentBuilder.dir("first", _ -> Unit.INSTANCE));
          secondDirSpec.set(contentBuilder.dir("second", _ -> Unit.INSTANCE));
          return Unit.INSTANCE;
        });
        return Unit.INSTANCE;
      }));
      var firstDir = ProjectStructureDslKt.resolveVirtualFile(firstDirSpec.get());
      var secondDir = ProjectStructureDslKt.resolveVirtualFile(secondDirSpec.get());

      assertNothingToRescan();
      updateExcludedRoots(urls -> {
        urls.add(firstDir.getUrl());
        urls.add(secondDir.getUrl());
      });
      assertNothingToRescanAndFinishIndexing();

      updateExcludedRoots(urls -> {
        urls.clear();
        urls.add(secondDir.getUrl());
        urls.add(firstDir.getUrl());
      });
      assertNothingToRescan();
    }

    @Test
    public void checkExcludingSdkPart() {
      var classesDirSpec = new Ref<DirectorySpec>();
      var sourcesDirSpec = new Ref<DirectorySpec>();

      var sdkRoot = newVirtualDirectory(tempDirectoryFixture.get(), "sdkRoot");
      EdtTestUtil.runInEdtAndWait(() -> ProjectStructureDslKt.buildDirectoryContent(sdkRoot, contentBuilder -> {
        contentBuilder.dir("sdk", sdkBuilder -> {
          classesDirSpec.set(sdkBuilder.dir("classes", _ -> Unit.INSTANCE));
          sourcesDirSpec.set(sdkBuilder.dir("sources", _ -> Unit.INSTANCE));
          return Unit.INSTANCE;
        });
        return Unit.INSTANCE;
      }));

      var classesDir = ProjectStructureDslKt.resolveVirtualFile(classesDirSpec.get());
      var sourcesDir = ProjectStructureDslKt.resolveVirtualFile(sourcesDirSpec.get());

      var sdk = ProjectModelTestUtil.addSdk(getProject(), "sdkName", disposableFixture.get(), sdkModificator -> {
        sdkModificator.addRoot(classesDir, OrderRootType.CLASSES);
        sdkModificator.addRoot(sourcesDir, OrderRootType.SOURCES);
        return Unit.INSTANCE;
      });

      var module = ProjectModelTestUtil.createModule(getProject(), "module", projectDirFixture.get());
      ModuleRootModificationUtil.setModuleSdk(module, sdk);

      assertNothingToRescan();
      updateExcludedRoots(urls -> {
        urls.add(classesDir.getUrl());
        urls.add(sourcesDir.getUrl());
      });
      assertNothingToRescanAndFinishIndexing();
    }

    private void doTestLibraryExcluding(Consumer<Pair<VirtualFile, VirtualFile>> libraryCreator) {
      var classesDirSpec = new Ref<DirectorySpec>();
      var sourcesDirSpec = new Ref<DirectorySpec>();

      var sdkRoot = newVirtualDirectory(tempDirectoryFixture.get(), "sdkRoot");
      EdtTestUtil.runInEdtAndWait(() -> ProjectStructureDslKt.buildDirectoryContent(sdkRoot, contentBuilder -> {
        contentBuilder.dir("library", sdkBuilder -> {
          classesDirSpec.set(sdkBuilder.dir("classes", _ -> Unit.INSTANCE));
          sourcesDirSpec.set(sdkBuilder.dir("sources", _ -> Unit.INSTANCE));
          return Unit.INSTANCE;
        });
        return Unit.INSTANCE;
      }));

      var classesDir = ProjectStructureDslKt.resolveVirtualFile(classesDirSpec.get());
      var sourcesDir = ProjectStructureDslKt.resolveVirtualFile(sourcesDirSpec.get());

      libraryCreator.accept(new Pair<>(classesDir, sourcesDir));

      assertNothingToRescan();
      updateExcludedRoots(urls -> {
        urls.add(classesDir.getUrl());
        urls.add(sourcesDir.getUrl());
      });
      assertNothingToRescanAndFinishIndexing();
    }

    private void updateExcludedRoots(Consumer<List<String>> urlsConsumer) {
      urlsConsumer.accept(excludedUrls);
      fireRootsChangedTotalRescan(RootsChangeRescanningInfo.NO_RESCAN_NEEDED);//to update DirectoryIndex
    }

    private void assertRescanningProjectContent(ThreeState finishIndexingWithStatus, VirtualFile... roots) {
      var statusService = DependenciesIndexedStatusService.getInstance(getProject());
      var statusPair = statusService.getDeltaWithLastIndexedStatus();
      var iterators = statusPair.getFirst();
      List<VirtualFile> actualRoots = new ArrayList<>();
      for (var iterator : iterators) {
        var origin = assertInstanceOf(ModuleRootOrigin.class, iterator.getOrigin());
        var originRoots = origin.getRoots();
        if (originRoots != null) {
          actualRoots.addAll(originRoots);
        }
        var nonRecursiveRoots = origin.getNonRecursiveRoots();
        if (nonRecursiveRoots != null) {
          actualRoots.addAll(nonRecursiveRoots);
        }
      }
      assertThat(actualRoots).contains(roots);

      finishIndexing(finishIndexingWithStatus, statusPair.getSecond(), statusService);
    }
  }

  protected @NotNull Project getProject() {
    return projectFixture.get();
  }

  protected StatusMark assertNothingToRescan() {
    var statusService = DependenciesIndexedStatusService.getInstance(getProject());
    var statusPair = statusService.getDeltaWithLastIndexedStatus();
    assertThat(statusPair.getFirst()).isEmpty();
    return statusPair.getSecond();
  }

  protected void fireRootsChangedTotalRescan(RootsChangeRescanningInfo info) {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      ProjectRootManagerEx.getInstanceEx(getProject()).makeRootsChange(EmptyRunnable.getInstance(), info);
    }));
    IndexingTestUtil.waitUntilIndexesAreReady(getProject());
  }

  protected void assertNothingToRescanAndFinishIndexing() {
    var mark = assertNothingToRescan();
    DependenciesIndexedStatusService.getInstance(getProject()).indexingFinished(true, mark);
  }

  protected static void finishIndexing(
    @NotNull ThreeState finishIndexingWithStatus,
    @NotNull StatusMark second,
    @NotNull DependenciesIndexedStatusService statusService
  ) {
    switch (finishIndexingWithStatus) {
      case YES -> statusService.indexingFinished(true, second);
      case NO -> statusService.indexingFinished(false, second);
      case UNSURE -> {}
    }
  }
}
