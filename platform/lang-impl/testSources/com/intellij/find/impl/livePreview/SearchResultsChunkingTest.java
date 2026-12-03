// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find.impl.livePreview;

import com.intellij.find.FindModel;
import com.intellij.find.FindResult;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.ActionCallback;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightModuleFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A search runs in chunks so that its matches can be shown while it is still running. These tests pin down that the
 * chunked walk finds exactly what a single-chunk one finds, and that the chunks really do reach the listeners one by
 * one. The chunk boundaries are forced by {@link SearchResults#setChunkMatchLimit} rather than by the time budget a
 * production search uses, so nothing here depends on how long a search happens to take.
 */
@TestApplication
public class SearchResultsChunkingTest {
  private static final String TEXT = "ab cd ab cd ab cd ab cd ab";

  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightModuleFixture(projectFixture);

  @Test
  public void testChunkedSearchFindsWhatAnUnchunkedOneFinds() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      assertEquals(runSearch("ab", Integer.MAX_VALUE).occurrences, runSearch("ab", 1).occurrences);
      assertEquals(runSearch("ab", Integer.MAX_VALUE).occurrences, runSearch("ab", 2).occurrences);
    });
  }

  @Test
  public void testChunkedRegexpSearchFindsWhatAnUnchunkedOneFinds() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      FindModel model = findModel("a.");
      model.setRegularExpressions(true);
      assertEquals(runSearch(model, Integer.MAX_VALUE).occurrences, runSearch(model, 1).occurrences);
    });
  }

  @Test
  public void testChunkedSearchWalksTheSelectionRangesOfASearchInSelection() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      myFixture.getEditor().getSelectionModel().setSelection(0, 11);
      FindModel model = findModel("ab");
      model.setGlobal(false); // search in selection - the search area then has ranges of its own
      List<TextRange> whole = runSearch(model, Integer.MAX_VALUE).occurrences;
      assertEquals(2, whole.size());
      assertEquals(whole, runSearch(model, 1).occurrences);
    });
  }

  @Test
  public void testASearchThatFitsInOneChunkIsPublishedInOneGo() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      Search search = runSearch("ab", Integer.MAX_VALUE);
      assertEquals(5, search.occurrences.size());
      assertThat(search.appended).isEmpty();
    });
  }

  /**
   * A full update makes a listener walk every occurrence on screen - {@link LivePreview} turns each of them into a
   * range highlighter - so one extra costs the EDT a whole pass over the result set, and
   * {@code FindInEditorPerformanceTest#testEditingWithSearchResultsShown} pays it per keystroke. A settled search makes
   * two of them either way, one for the result set and one for the cursor it picked, and a search that fits in a single
   * chunk must not add a third by publishing that same result set again as its first chunk.
   */
  @Test
  public void testASearchThatFitsInOneChunkIsPublishedInFullNoMoreThanASettledSearchIs() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      assertEquals(2, runSearch("ab", Integer.MAX_VALUE).fullUpdates);
    });
  }

  /** A streamed search adds exactly one to those: its first chunk, which is what makes listeners drop the stale results. */
  @Test
  public void testAStreamedSearchIsPublishedInFullOnceMoreThanASettledSearchIs() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      assertEquals(3, runSearch("ab", 1).fullUpdates);
    });
  }

  @Test
  public void testEveryChunkAfterTheFirstReachesTheListenersAsAnAppend() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      Search search = runSearch("ab", 1);

      // The first chunk is reported as a full update so that listeners drop what the previous search left behind; every
      // chunk after it is reported as an append, in the order the chunks were found - bar the last one, which the full
      // update the search settles with carries anyway.
      assertEquals(5, search.occurrences.size());
      assertEquals(search.occurrences.subList(1, search.occurrences.size() - 1), flatten(search.appended));
    });
  }

  @Test
  public void testMatchesBecomeVisibleWhileTheSearchIsStillRunning() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      Search search = runSearch("ab", 1);

      // Every notification sees more matches than the previous one. The counts stop one short of the total because the
      // last chunk is not published while the search is still running: the full update it settles with carries it.
      assertEquals(List.of(1, 2, 3, 4), search.countsWhileRunning);
      assertEquals(5, search.occurrences.size());
    });
  }

  @Test
  public void testTheCursorIsOnlySettledOnceEveryChunkIsIn() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      Search search = runSearch("ab", 1);

      // A cursor picked from a partial result set could not be the right one, so it stays unset until the search is over.
      assertThat(search.cursorsWhileRunning).isEmpty();
      assertNotNull(search.cursorWhenFinished);
    });
  }

  /**
   * Anything that reacts to an occurrence reads the find model to interpret it, so publishing occurrences the model has
   * not caught up with hands out results nobody can act on: {@link SelectionManager} fails outright, and the find bar
   * drops the status update it was given. This is only observable on the first search of a {@link SearchResults}, which
   * is where the model starts out null.
   */
  @Test
  public void testTheFindModelIsInPlaceBeforeTheFirstOccurrenceIsPublished() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);
      assertThat(runSearch("ab", 1).occurrencesSeenWithoutAFindModel).isEmpty();
    });
  }

  /**
   * The failure the above prevents: a mouse press in the editor mid-search moves the cursor onto an occurrence that has
   * been published already, by way of {@link SearchResults#caretPositionChanged}. Driving that from a listener reaches
   * the same state a mouse press would find between two publications, and reaches it deterministically.
   */
  @Test
  public void testMovingTheCaretOntoAPartialResultDoesNotFail() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);

      SearchResults searchResults = new SearchResults(myFixture.getEditor(), myFixture.getProject());
      try {
        searchResults.setChunkMatchLimit(1);
        searchResults.addListener(new SearchResults.SearchResultsListener() {
          @Override
          public void searchResultsUpdated(@NotNull SearchResults sr) {
            List<FindResult> occurrences = sr.getOccurrences();
            if (!sr.isUpdating() || occurrences.isEmpty()) return;
            // The most recently published occurrence, so that this is a move rather than a no-op: the caret starts out at
            // offset 0, which is where the first occurrence begins.
            myFixture.getEditor().getCaretModel().moveToOffset(occurrences.get(occurrences.size() - 1).getStartOffset());
          }

          @Override
          public void cursorMoved() {}
        });

        searchResults.setUpdating(true);
        FindModel model = findModel("ab");
        assertTrue(searchResults.updateThreadSafe(model, false, null, searchResults.getStamp()).isDone());
        assertEquals(5, searchResults.getMatchesCount());
      }
      finally {
        searchResults.dispose();
      }
    });
  }

  /**
   * The callback the search hands back is what {@link LivePreviewController#updateInBackground} retries from, and that
   * handler runs the whole update again, toolbar included. So a search that gives up has to say so on the EDT however
   * far from it the search itself ran - rejecting on the pooled thread the search runs on re-enters the update there
   * and trips the EDT assertion.
   * <p>
   * Both ways a search can give up - a chunk losing its read action to a write action, and the document changing
   * between two chunks - reject through the same helper, so covering either one covers both. This drives the first,
   * by failing the second chunk once the first has been published.
   */
  @Test
  public void testASearchRunningOffTheEdtStillRejectsOnIt() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureFromText(TEXT);

      SearchResults searchResults = new SearchResults(myFixture.getEditor(), myFixture.getProject());
      try {
        searchResults.setChunkMatchLimit(1);
        AtomicInteger chunks = new AtomicInteger();
        searchResults.setChunkHook(() -> {
          if (chunks.getAndIncrement() == 1) throw new ProcessCanceledException();
        });

        CompletableFuture<Boolean> rejectedOnEdt = new CompletableFuture<>();
        searchResults.setUpdating(true);
        AppExecutorUtil.getAppExecutorService().execute(() -> {
          searchResults.updateThreadSafe(findModel("ab"), false, null, searchResults.getStamp())
            .doWhenRejected(() -> rejectedOnEdt.complete(EventQueue.isDispatchThread()));
        });

        // Waiting has to keep the event queue running: the search publishes its chunks onto it, and so does the
        // rejection being asserted on.
        assertTrue(PlatformTestUtil.waitForFuture(rejectedOnEdt, 30_000), "the search was rejected off the EDT");
      }
      finally {
        searchResults.setChunkHook(null);
        searchResults.dispose();
      }
    });
  }

  /**
   * The time budget alone does not bound a chunk usefully: a plain-text scan finds far more matches inside 50ms than
   * are cheap to apply, and applying them is the half that costs - every occurrence becomes a range highlighter on the
   * EDT. So a production search caps how many occurrences one chunk may carry, which is what keeps each publication's
   * EDT event short. Unlike the tests above, this one lets the search pick its own chunk boundaries, which means
   * running it off the EDT: that is the only place a search is chunked at all.
   */
  @Test
  public void testAProductionChunkIsBoundedByItsMatchCountAndNotOnlyByItsTimeBudget() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      int matches = LivePreviewController.MATCHES_LIMIT * 2 + 1; // enough to need three chunks, so one of them is a middle one
      configureFromText("ab ".repeat(matches));

      SearchResults searchResults = new SearchResults(myFixture.getEditor(), myFixture.getProject());
      try {
        Search search = new Search();
        searchResults.addListener(search);
        searchResults.setUpdating(true);

        CompletableFuture<Boolean> done = new CompletableFuture<>();
        AppExecutorUtil.getAppExecutorService().execute(() -> {
          searchResults.updateThreadSafe(findModel("ab"), false, null, searchResults.getStamp())
            .doWhenProcessed(() -> done.complete(!searchResults.isUpdating()));
        });
        // Waiting has to keep the event queue running: the search publishes its chunks onto it.
        assertTrue(PlatformTestUtil.waitForFuture(done, 30_000), "the search did not complete");

        assertEquals(matches, searchResults.getMatchesCount());
        assertThat(search.appended).isNotEmpty(); // the search really did take more than one chunk
        for (List<TextRange> chunk : search.appended) {
          assertTrue(chunk.size() <= LivePreviewController.MATCHES_LIMIT, "a chunk carried " + chunk.size() + " occurrences");
        }
        // The first chunk reaches the listeners as a full update rather than an append, so its size is the count the
        // first notification saw.
        int firstChunk = search.countsWhileRunning.getFirst();
        assertTrue(firstChunk <= LivePreviewController.MATCHES_LIMIT, "the first chunk carried " + firstChunk + " occurrences");
      }
      finally {
        searchResults.dispose();
      }
    });
  }

  private void configureFromText(@NotNull String text) {
    codeInsightFixture.get().configureByText("file.txt", text);
  }

  private static @NotNull FindModel findModel(@NotNull String stringToFind) {
    FindModel model = new FindModel();
    model.setStringToFind(stringToFind);
    return model;
  }

  private @NotNull Search runSearch(@NotNull String stringToFind, int chunkMatchLimit) {
    return runSearch(findModel(stringToFind), chunkMatchLimit);
  }

  private @NotNull Search runSearch(@NotNull FindModel model, int chunkMatchLimit) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    SearchResults searchResults = new SearchResults(myFixture.getEditor(), myFixture.getProject());
    try {
      searchResults.setChunkMatchLimit(chunkMatchLimit);
      Search search = new Search();
      searchResults.addListener(search);

      // What LivePreviewController does before handing the search off; it is also how a listener tells a partial result
      // set from a complete one.
      searchResults.setUpdating(true);
      ActionCallback callback = searchResults.updateThreadSafe(model, false, null, searchResults.getStamp());
      assertTrue(callback.isDone(), "the search did not complete");
      assertFalse(searchResults.isUpdating(), "the search is still reported as running");

      search.occurrences = ranges(searchResults.getOccurrences());
      search.cursorWhenFinished = searchResults.getCursor();
      return search;
    }
    finally {
      searchResults.dispose();
    }
  }

  private static @NotNull List<TextRange> ranges(@NotNull List<? extends TextRange> occurrences) {
    List<TextRange> ranges = new ArrayList<>(occurrences.size());
    for (TextRange occurrence : occurrences) {
      ranges.add(TextRange.create(occurrence));
    }
    return ranges;
  }

  private static @NotNull List<TextRange> flatten(@NotNull List<List<TextRange>> chunks) {
    List<TextRange> flattened = new ArrayList<>();
    for (List<TextRange> chunk : chunks) {
      flattened.addAll(chunk);
    }
    return flattened;
  }

  /** Records what a listener gets to see while the search is running, plus the state it settled on. */
  private static final class Search implements SearchResults.SearchResultsListener {
    private final List<List<TextRange>> appended = new ArrayList<>();
    private final List<Integer> countsWhileRunning = new ArrayList<>();
    private final List<FindResult> cursorsWhileRunning = new ArrayList<>();
    private final List<Integer> occurrencesSeenWithoutAFindModel = new ArrayList<>();
    private int fullUpdates;

    private List<TextRange> occurrences;
    private FindResult cursorWhenFinished;

    @Override
    public void searchResultsUpdated(@NotNull SearchResults sr) {
      fullUpdates++; // counted whether or not the search has settled, unlike everything record() below keeps
      record(sr);
    }

    @Override
    public void searchResultsAppended(@NotNull SearchResults sr, @NotNull List<? extends FindResult> added) {
      appended.add(ranges(added));
      record(sr);
    }

    @Override
    public void cursorMoved() {}

    private void record(@NotNull SearchResults sr) {
      if (!sr.isUpdating()) return; // the search has settled; this is no longer a partial result set
      countsWhileRunning.add(sr.getMatchesCount());
      if (sr.getCursor() != null) {
        cursorsWhileRunning.add(sr.getCursor());
      }
      if (sr.getFindModel() == null && sr.getMatchesCount() > 0) {
        occurrencesSeenWithoutAFindModel.add(sr.getMatchesCount());
      }
    }
  }
}
