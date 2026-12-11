// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.navigation;

import com.intellij.ide.actions.searcheverywhere.FoundItemDescriptor;
import com.intellij.ide.util.gotoByName.ChooseByNameModel;
import com.intellij.ide.util.gotoByName.ChooseByNameViewModel;
import com.intellij.ide.util.gotoByName.ContributorsBasedGotoByModel;
import com.intellij.ide.util.gotoByName.DefaultChooseByNameItemProvider;
import com.intellij.ide.util.gotoByName.GotoSymbolModel2;
import com.intellij.navigation.ChooseByNameContributor;
import com.intellij.navigation.ChooseByNameContributorEx2;
import com.intellij.navigation.GotoClassContributor;
import com.intellij.navigation.ItemPresentation;
import com.intellij.navigation.NavigationItem;
import com.intellij.navigation.StreamingChooseByNameContributor;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.ExtensionTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Processor;
import com.intellij.util.indexing.FindSymbolParameters;
import com.intellij.util.indexing.IdFilter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Covers {@link StreamingChooseByNameContributor}: the name-based phase skips a streamed contributor,
 * and its elements reach the consumer while the name-based phase still runs.
 */
@TestApplication
public class StreamingChooseByNameTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void streamed_elements_arrive_while_the_name_phase_runs_and_the_name_phase_skips_the_contributor() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    Project project = fixture.getProject();

    CountDownLatch streamedDelivered = new CountDownLatch(1);
    FakeStreamingContributor streaming = new FakeStreamingContributor();
    FakeIndexedContributor indexed = new FakeIndexedContributor(streamedDelivered);
    ExtensionTestUtil.maskExtensions(ChooseByNameContributor.SYMBOL_EP_NAME, List.of(streaming, indexed), fixture.getTestRootDisposable());

    List<String> results = new CopyOnWriteArrayList<>();
    Processor<FoundItemDescriptor<?>> consumer = descriptor -> {
      Object item = descriptor.getItem();
      results.add(((FakeItem)item).name);
      if (((FakeItem)item).name.equals("FooStreamed")) {
        streamedDelivered.countDown();
      }
      return true;
    };

    boolean completed = search(project, fixture.getTestRootDisposable(), consumer);

    assertTrue(completed, "the search must run to its end");
    assertTrue(results.contains("FooStreamed"), "the streamed element must reach the consumer: " + results);
    assertTrue(results.contains("FooIndexed"), "the name-based element must reach the consumer: " + results);
    assertFalse(streaming.namePhaseRan.get(), "the name phase must skip the streamed contributor");
    assertFalse(streaming.elementPhaseRan.get(), "the element phase must skip the streamed contributor");
    assertTrue(streaming.streamRan.get(), "the streamed side must run");
  }

  @Test
  public void the_registry_key_off_keeps_the_name_based_path_for_the_contributor() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    Project project = fixture.getProject();
    Registry.get("search.everywhere.streamed.contributors").setValue(false, fixture.getTestRootDisposable());

    FakeStreamingContributor streaming = new FakeStreamingContributor();
    ExtensionTestUtil.maskExtensions(ChooseByNameContributor.SYMBOL_EP_NAME, List.of(streaming), fixture.getTestRootDisposable());

    List<String> results = new CopyOnWriteArrayList<>();
    boolean completed = search(project, fixture.getTestRootDisposable(), descriptor -> {
      results.add(((FakeItem)descriptor.getItem()).name);
      return true;
    });

    assertTrue(completed, "the search must run to its end");
    assertTrue(results.contains("FooStreamed"), "the name-based path must give the element: " + results);
    assertTrue(streaming.namePhaseRan.get(), "the name phase must ask the contributor when the key is off");
    assertFalse(streaming.streamRan.get(), "the streamed side must stay off with the key");
  }

  private static boolean search(Project project, com.intellij.openapi.Disposable disposable, Processor<FoundItemDescriptor<?>> consumer) {
    GotoSymbolModel2 model = new GotoSymbolModel2(project, disposable);
    ChooseByNameViewModel viewModel = new ChooseByNameViewModel() {
      @Override
      public Project getProject() { return project; }

      @Override
      public @NotNull ChooseByNameModel getModel() { return model; }

      @Override
      public boolean isSearchInAnyPlace() { return true; }

      @Override
      public @NotNull String transformPattern(@NotNull String pattern) {
        return model instanceof ContributorsBasedGotoByModel m ? m.removeModelSpecificMarkup(pattern) : pattern;
      }

      @Override
      public boolean canShowListForEmptyPattern() { return false; }

      @Override
      public int getMaximumListSizeLimit() { return 30; }
    };
    FindSymbolParameters parameters = FindSymbolParameters.wrap("Foo", GlobalSearchScope.allScope(project));
    DefaultChooseByNameItemProvider provider = new DefaultChooseByNameItemProvider(null);
    boolean[] completed = new boolean[1];
    ProgressManager.getInstance().runProcess(
      () -> completed[0] = provider.filterElementsWithWeights(viewModel, parameters, new EmptyProgressIndicator(), consumer),
      new EmptyProgressIndicator());
    return completed[0];
  }

  private record FakeItem(String name) implements NavigationItem {
    @Override
    public @NotNull String getName() { return name; }

    @Override
    public @Nullable ItemPresentation getPresentation() { return null; }

    @Override
    public void navigate(boolean requestFocus) { }

    @Override
    public boolean canNavigate() { return false; }

    @Override
    public boolean canNavigateToSource() { return false; }
  }

  private static final class FakeStreamingContributor implements ChooseByNameContributorEx2, StreamingChooseByNameContributor, GotoClassContributor {
    final AtomicBoolean namePhaseRan = new AtomicBoolean();
    final AtomicBoolean elementPhaseRan = new AtomicBoolean();
    final AtomicBoolean streamRan = new AtomicBoolean();

    @Override
    public void processStreamedElements(@NotNull FindSymbolParameters parameters, @NotNull Processor<? super NavigationItem> processor) {
      streamRan.set(true);
      processor.process(new FakeItem("FooStreamed"));
    }

    @Override
    public void processNames(@NotNull Processor<? super String> processor, @NotNull FindSymbolParameters parameters) {
      namePhaseRan.set(true);
      processor.process("FooStreamed");
    }

    @Override
    public void processNames(@NotNull Processor<? super String> processor, @NotNull GlobalSearchScope scope, @Nullable IdFilter filter) {
      namePhaseRan.set(true);
      processor.process("FooStreamed");
    }

    @Override
    public void processElementsWithName(@NotNull String name, @NotNull Processor<? super NavigationItem> processor, @NotNull FindSymbolParameters parameters) {
      elementPhaseRan.set(true);
      if (name.equals("FooStreamed")) {
        processor.process(new FakeItem("FooStreamed"));
      }
    }

    @Override
    public @Nullable String getQualifiedName(@NotNull NavigationItem item) {
      return item instanceof FakeItem fakeItem ? "stream." + fakeItem.name : null;
    }

    @Override
    public @Nullable String getQualifiedNameSeparator() { return "."; }
  }

  /** Its name phase waits for the streamed element, so the end of the name phase proves the stream came first. */
  private static final class FakeIndexedContributor implements ChooseByNameContributorEx2 {
    private final CountDownLatch streamedDelivered;

    FakeIndexedContributor(CountDownLatch streamedDelivered) { this.streamedDelivered = streamedDelivered; }

    @Override
    public void processNames(@NotNull Processor<? super String> processor, @NotNull FindSymbolParameters parameters) {
      awaitStreamed();
      processor.process("FooIndexed");
    }

    @Override
    public void processNames(@NotNull Processor<? super String> processor, @NotNull GlobalSearchScope scope, @Nullable IdFilter filter) {
      awaitStreamed();
      processor.process("FooIndexed");
    }

    private void awaitStreamed() {
      try {
        if (!streamedDelivered.await(30, TimeUnit.SECONDS)) {
          throw new AssertionError("the streamed element did not arrive while the name phase ran");
        }
      }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError(e);
      }
    }

    @Override
    public void processElementsWithName(@NotNull String name, @NotNull Processor<? super NavigationItem> processor, @NotNull FindSymbolParameters parameters) {
      if (name.equals("FooIndexed")) {
        processor.process(new FakeItem("FooIndexed"));
      }
    }
  }
}
