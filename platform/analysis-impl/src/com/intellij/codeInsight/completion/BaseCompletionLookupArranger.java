// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.completion;

import com.intellij.analysis.AnalysisBundle;
import com.intellij.codeInsight.completion.impl.CompletionSorterImpl;
import com.intellij.codeInsight.completion.impl.TopPriorityLookupElement;
import com.intellij.codeInsight.lookup.Classifier;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupArranger;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.codeInsight.lookup.LookupEx;
import com.intellij.codeInsight.lookup.LookupFocusDegree;
import com.intellij.codeInsight.lookup.impl.EmptyLookupItem;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.NaturalComparator;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.patterns.StandardPatterns;
import com.intellij.platform.diagnostic.telemetry.TelemetryManager;
import com.intellij.platform.diagnostic.telemetry.helpers.TraceKt;
import com.intellij.psi.impl.source.tree.injected.InjectedLanguageEditorUtil;
import com.intellij.util.ProcessingContext;
import com.intellij.util.SlowOperations;
import com.intellij.util.SmartList;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.JBIterable;
import com.intellij.util.containers.MultiMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;

import static com.intellij.codeInsight.util.CodeCompletionKt.CodeCompletion;

public class BaseCompletionLookupArranger extends LookupArranger implements CompletionLookupArranger {
  private static final Logger LOG = Logger.getInstance(BaseCompletionLookupArranger.class);
  private static final Key<LookupElementPresentation> DEFAULT_PRESENTATION = Key.create("PRESENTATION_INVARIANT");
  private static final Comparator<LookupElementPresentation> PRESENTATION_COMPARATOR = Comparator
    .comparing(LookupElementPresentation::getItemText, NaturalComparator.INSTANCE)
    .thenComparing(p -> StringUtil.notNullize(p.getTailText()).length())
    .thenComparing(LookupElementPresentation::getTailText, NaturalComparator.INSTANCE)
    .thenComparing(LookupElementPresentation::getTypeText, NaturalComparator.INSTANCE);
  private static final Comparator<LookupElement> LOOKUP_ELEMENT_COMPARATOR =
    Comparator.comparing(DEFAULT_PRESENTATION::get, PRESENTATION_COMPARATOR);
  @ApiStatus.Internal
  public static final int MAX_PREFERRED_COUNT = 5;
  public static final Key<Object> FORCE_MIDDLE_MATCH = Key.create("FORCE_MIDDLE_MATCH");

  private final List<LookupElement> myFrozenItems = new ArrayList<>();
  /**
   * The top {@link #MAX_PREFERRED_COUNT} items of each {@link #arrangeItems()} call with no lookup.
   * {@link #trimToHalfLimit} keeps them, because the frontend lookup can show them.
   * The set holds at most a quarter of the limit, so the trim can still reach half of the limit.
   * When the set is full, it drops the items that were in the top of the oldest calls.
   */
  private final ReferenceLinkedOpenHashSet<LookupElement> myTrimRetainedItems = new ReferenceLinkedOpenHashSet<>();
  private final int myLimit = Registry.intValue("ide.completion.variant.limit");
  private boolean myOverflow;

  private volatile CompletionLocation myLocation;
  protected final @NotNull CompletionProcessEx myProcess;
  private final Map<CompletionSorterImpl, Classifier<LookupElement>> myClassifiers = Collections.synchronizedMap(new LinkedHashMap<>());
  private final Key<CompletionSorterImpl> mySorterKey = Key.create("SORTER_KEY");
  private final CompletionFinalSorter myFinalSorter = CompletionFinalSorter.newSorter(this);
  private volatile int myPrefixChanges;

  private @Nullable String myLastLookupPrefix;

  private final CompletionPreselectSkipper[] mySkippers = CompletionPreselectSkipper.EP_NAME.getExtensions();
  private final Set<LookupElement> mySkippedItems = Collections.newSetFromMap(new IdentityHashMap<>());

  public BaseCompletionLookupArranger(@NotNull CompletionProcessEx process) {
    myProcess = process;
  }

  /**
   * @return a multimap of sorters to items, where items are sorted by {@link #sortByPresentation}.
   */
  @ApiStatus.Internal
  protected final MultiMap<CompletionSorterImpl, LookupElement> groupItemsBySorter(@NotNull Iterable<? extends LookupElement> source) {
    MultiMap<CompletionSorterImpl, LookupElement> inputBySorter = MultiMap.createLinked();

    for (LookupElement element : source) {
      CompletionSorterImpl sorter = obtainSorter(element);
      inputBySorter.putValue(sorter, element);
    }

    for (CompletionSorterImpl sorter : inputBySorter.keySet()) {
      Collection<LookupElement> lookupElements = inputBySorter.get(sorter);
      List<LookupElement> sortedByPresentation = sortByPresentation(lookupElements);
      inputBySorter.put(sorter, sortedByPresentation);
    }

    return inputBySorter;
  }

  private @NotNull CompletionSorterImpl obtainSorter(@NotNull LookupElement element) {
    //noinspection ConstantConditions
    return element.getUserData(mySorterKey);
  }

  @Override
  public synchronized @NotNull Map<LookupElement, List<Pair<String, Object>>> getRelevanceObjects(@NotNull Iterable<? extends LookupElement> items,
                                                                                                  boolean hideSingleValued) {
    Map<LookupElement, List<Pair<String, Object>>> map = new IdentityHashMap<>();
    MultiMap<CompletionSorterImpl, LookupElement> inputBySorter = groupItemsBySorter(items);
    int sorterNumber = 0;
    for (CompletionSorterImpl sorter : inputBySorter.keySet()) {
      sorterNumber++;
      Collection<LookupElement> thisSorterItems = inputBySorter.get(sorter);
      for (LookupElement element : thisSorterItems) {
        map.put(element, new SmartList<>(new Pair<>("frozen", myFrozenItems.contains(element)),
                                         new Pair<>("sorter", sorterNumber)));
      }
      ProcessingContext context = createContext();
      Classifier<LookupElement> classifier = myClassifiers.get(sorter);
      while (classifier != null) {
        Set<LookupElement> itemSet = new ReferenceOpenHashSet<>(thisSorterItems);
        List<LookupElement> unsortedItems = ContainerUtil.filter(myItems, itemSet::contains);
        List<Pair<LookupElement, Object>> pairs = classifier.getSortingWeights(unsortedItems, context);
        if (!hideSingleValued || !haveSameWeights(pairs)) {
          for (Pair<LookupElement, Object> pair : pairs) {
            map.get(pair.first).add(Pair.create(classifier.getPresentableName(), pair.second));
          }
        }
        classifier = classifier.getNext();
      }
    }

    Map<LookupElement, List<Pair<String, Object>>> result = new Reference2ObjectLinkedOpenHashMap<>();
    Map<LookupElement, List<Pair<String, Object>>> additional = myFinalSorter.getRelevanceObjects(items);
    for (LookupElement item : items) {
      List<Pair<String, Object>> mainRelevance = map.get(item);
      List<Pair<String, Object>> additionalRelevance = additional.get(item);
      result.put(item, additionalRelevance == null ? mainRelevance : ContainerUtil.concat(mainRelevance, additionalRelevance));
    }
    return result;
  }

  @ApiStatus.Internal
  public void associateSorter(@NotNull LookupElement element, @NotNull CompletionSorterImpl sorter) {
    element.putUserData(mySorterKey, sorter);
  }

  private static boolean haveSameWeights(@NotNull List<? extends Pair<LookupElement, Object>> pairs) {
    if (pairs.isEmpty()) return true;

    for (int i = 1; i < pairs.size(); i++) {
      if (!Comparing.equal(pairs.get(i).second, pairs.getFirst().second)) {
        return false;
      }
    }

    return true;
  }

  @Override
  public void addElement(@NotNull LookupElement element,
                         @NotNull CompletionSorter sorter,
                         @NotNull PrefixMatcher prefixMatcher,
                         @NotNull LookupElementPresentation presentation) {
    registerMatcher(element, prefixMatcher);
    associateSorter(element, (CompletionSorterImpl)sorter);
    addElement(element, presentation);
  }

  @Override
  public void addElement(@NotNull CompletionResult result) {
    LookupElementPresentation presentation = new LookupElementPresentation();
    result.getLookupElement().renderElement(presentation);
    addElement(result.getLookupElement(), result.getSorter(), result.getPrefixMatcher(), presentation);
  }

  @Override
  public void addElement(@NotNull LookupElement element, @NotNull LookupElementPresentation presentation) {
    boolean shouldSkip = shouldSkip(element);
    presentation.freeze();
    element.putUserData(DEFAULT_PRESENTATION, presentation);
    CompletionSorterImpl sorter = obtainSorter(element);
    ProcessingContext context = createContext();
    Classifier<LookupElement> classifier = myClassifiers.computeIfAbsent(sorter, s -> s.buildClassifier(Classifier.empty()));
    classifier.addElement(element, context);

    boolean batchUpdate = Boolean.TRUE.equals(isInBatchUpdate.get());
    if (batchUpdate) {
      synchronized (this) {
        if (shouldSkip) {
          mySkippedItems.add(element);
        }
        batchItems.add(new Pair<>(element, presentation));
      }
    }
    else {
      synchronized (this) {
        if (shouldSkip) {
          mySkippedItems.add(element);
        }
        super.addElement(element, presentation);
      }
      trimToHalfLimit(context);
    }
  }

  private final ThreadLocal<Boolean> isInBatchUpdate = new ThreadLocal<>();
  private final List<Pair<LookupElement, LookupElementPresentation>> batchItems = new ArrayList<>();

  @ApiStatus.Internal
  public void batchUpdate(@NotNull Runnable runnable) {
    if (Boolean.TRUE.equals(isInBatchUpdate.get())) {
      runnable.run();
    }
    else {
      isInBatchUpdate.set(true);
      try {
        runnable.run();
      }
      finally {
        isInBatchUpdate.remove();
      }
      if (!batchItems.isEmpty()) {
        flushBatch();
      }
    }
  }

  private void flushBatch() {
    synchronized (this) {
      for (Pair<LookupElement, LookupElementPresentation> pair : batchItems) {
        super.addElement(pair.first, pair.second);
      }
      batchItems.clear();
    }
    trimToHalfLimit(createContext());
  }

  @Override
  public synchronized void prefixReplaced(@NotNull Lookup lookup, @NotNull String newPrefix) {
    super.prefixReplaced(lookup, newPrefix);
  }

  @Override
  public void itemSelected(@Nullable LookupElement lookupItem, char completionChar) {
    myProcess.itemSelected(lookupItem, completionChar);
  }

  /**
   * If the number of items exceeds the limit, trim the list to half the limit.
   */
  private void trimToHalfLimit(@NotNull ProcessingContext context) {
    List<LookupElement> removed;
    synchronized (this) {
      if (myItems.size() < myLimit) return;

      Set<LookupElement> retainedSet = new ReferenceOpenHashSet<>();
      retainedSet.addAll(getTopPriorityItems());
      retainedSet.addAll(getPrefixItems(true));
      retainedSet.addAll(getPrefixItems(false));
      retainedSet.addAll(myFrozenItems);
      myTrimRetainedItems.removeIf(element -> !element.isValid());
      retainedSet.addAll(myTrimRetainedItems);

      int halfLimit = myLimit / 2;
      if (retainedSet.size() < halfLimit) {
        List<LookupElement> items = getMatchingItems();
        Iterator<LookupElement> iterator = sortByRelevance(groupItemsBySorter(items)).iterator();

        while (retainedSet.size() < halfLimit && iterator.hasNext()) {
          retainedSet.add(iterator.next());
        }

        if (!iterator.hasNext()) return;
      }

      removed = retainItems(retainedSet);
      if (!myOverflow) {
        myOverflow = true;
        myProcess.addAdvertisement(AnalysisBundle.message("completion.not.all.variants.are.shown"), null);

        // restart completion on any prefix change
        myProcess.addWatchedPrefix(0, StandardPatterns.string());

        if (ApplicationManager.getApplication().isUnitTestMode()) printTestWarning();
      }
    }

    for (LookupElement element : removed) {
      removeItem(element, context);
    }
  }

  @SuppressWarnings("UseOfSystemOutOrSystemErr")
  private void printTestWarning() {
    System.err.println("Your test might miss some lookup items, because only " + (myLimit / 2) + " most relevant items are guaranteed to be shown in the lookup. You can:");
    System.err.println("1. Make the prefix used for completion longer, so that there are less suggestions.");
    System.err.println("2. Increase 'ide.completion.variant.limit' (using `Registry.get(\"ide.completion.variant.limit\").setValue(10000, getTestRootDisposable())`).");
    System.err.println("3. Ignore this warning.");
  }

  protected void removeItem(@NotNull LookupElement element, @NotNull ProcessingContext context) {
    CompletionSorterImpl sorter = obtainSorter(element);
    Classifier<LookupElement> classifier = myClassifiers.get(sorter);
    if (classifier != null) {
      classifier.removeElement(element, context);
    }
  }

  private @NotNull List<LookupElement> sortByPresentation(@NotNull Iterable<? extends LookupElement> source) {
    List<LookupElement> startMatches = new ArrayList<>();
    List<LookupElement> middleMatches = new ArrayList<>();
    for (LookupElement el : source) {
      List<LookupElement> list = itemMatcher(el).isStartMatch(el) ? startMatches : middleMatches;
      list.add(el);
    }
    ContainerUtil.sort(startMatches, LOOKUP_ELEMENT_COMPARATOR);
    ContainerUtil.sort(middleMatches, LOOKUP_ELEMENT_COMPARATOR);
    startMatches.addAll(middleMatches);
    return startMatches;
  }

  protected boolean isAlphaSorted() {
    return false;
  }

  @Override
  public Pair<List<LookupElement>, Integer> arrangeItems() {
    LookupElementListPresenter dummyListPresenter = new LookupElementListPresenter() {
      @Override
      public @NotNull String getAdditionalPrefix() {
        return "";
      }

      @Override
      public LookupElement getCurrentItem() {
        return null;
      }

      @Override
      public LookupElement getCurrentItemOrEmpty() {
        return null;
      }

      @Override
      public boolean isSelectionTouched() {
        return false;
      }

      @Override
      public int getSelectedIndex() {
        return 0;
      }

      @Override
      public int getLastVisibleIndex() {
        return 0;
      }

      @Override
      public @NotNull LookupFocusDegree getLookupFocusDegree() {
        return LookupFocusDegree.FOCUSED;
      }

      @Override
      public boolean isShown() {
        return false;
      }
    };
    synchronized (this) {
      Pair<List<LookupElement>, Integer> result = doArrangeItems(dummyListPresenter, false);
      retainTopItemsOnTrim(result.first);
      return result;
    }
  }

  private void retainTopItemsOnTrim(@NotNull List<LookupElement> listModel) {
    Set<LookupElement> modelItems = new ReferenceOpenHashSet<>(listModel);
    myTrimRetainedItems.removeIf(element -> !element.isValid() || !modelItems.contains(element));
    for (int i = Math.min(MAX_PREFERRED_COUNT, listModel.size()) - 1; i >= 0; i--) {
      myTrimRetainedItems.addAndMoveToLast(listModel.get(i));
    }
    int maxSize = myLimit / 4;
    while (myTrimRetainedItems.size() > maxSize) {
      myTrimRetainedItems.removeFirst();
    }
  }

  @Override
  public @NotNull Pair<List<LookupElement>, Integer> arrangeItems(@NotNull Lookup lookup, boolean onExplicitAction) {
    try (AccessToken ignore = SlowOperations.knownIssue("IDEA-347942, EA-661843")) {
      return doArrangeItems((LookupElementListPresenter)lookup, onExplicitAction);
    }
  }

  private synchronized @NotNull Pair<List<LookupElement>, Integer> doArrangeItems(@NotNull LookupElementListPresenter lookup,
                                                                                  boolean onExplicitAction) {
    return TraceKt.use(TelemetryManager.getInstance().getTracer(CodeCompletion).spanBuilder("arrangeItems"), _ -> {
      List<LookupElement> items = getMatchingItems();
      Iterable<LookupElement> filteredIterableItems;
      if (!hasCustomElements()) {
        filteredIterableItems = items;
      }
      else {
        filteredIterableItems = JBIterable.from(items)
          .filter(item -> !isCustomElement(item));
      }

      MultiMap<CompletionSorterImpl, LookupElement> sortedGroups = groupItemsBySorter(filteredIterableItems);
      Iterable<? extends LookupElement> sortedByRelevance = sortByRelevance(sortedGroups);

      sortedByRelevance = applyFinalSorter(sortedByRelevance);

      sortedByRelevance = combineCustomElements(sortedByRelevance);

      LookupElement relevantSelection = findMostRelevantItem(sortedByRelevance);
      List<LookupElement> listModel = isAlphaSorted() ?
                                      sortByPresentation(items) :
                                      fillModelByRelevance(lookup, new ReferenceOpenHashSet<>(items), sortedByRelevance,
                                                           relevantSelection);
      customizeListModel(listModel);
      int toSelect = getItemToSelect(lookup, listModel, onExplicitAction, relevantSelection);
      LOG.assertTrue(toSelect >= 0);

      return new Pair<>(listModel, toSelect);
    });
  }

  /**
   * Customizes the provided list model of lookup elements.
   * This method is called after sorting and creating a list for lookup
   *
   * @param model the list of {@link LookupElement} instances to modify and customize.
   */
  @ApiStatus.Internal
  protected void customizeListModel(@NotNull List<LookupElement> model) {
  }

  /**
   * Combines and returns a customized set of lookup elements based on the given main input.
   * This method is called after sorting and before creating a list for lookup
   *
   * @param main an iterable collection of {@link LookupElement} items representing
   *             the primary input elements to be combined.
   * @return an iterable collection of {@link LookupElement} items representing the combined result.
   */
  @ApiStatus.Internal
  protected @NotNull Iterable<? extends LookupElement> combineCustomElements(@NotNull Iterable<? extends LookupElement> main) {
    return main;
  }

  /**
   * Determines whether there are any custom elements present.
   *
   * @return true if custom elements are present, false otherwise.
   */
  @ApiStatus.Internal
  protected boolean hasCustomElements() {
    return false;
  }

  /**
   * Determines whether the specified lookup element matches custom elements.
   *
   * @param item the {@link LookupElement} to be checked for custom elements.
   * @return true if the lookup element represents custom elements, false otherwise.
   */
  @ApiStatus.Internal
  protected boolean isCustomElement(@NotNull LookupElement item) {
    return false;
  }

  // visible for plugins, see https://intellij-support.jetbrains.com/hc/en-us/community/posts/360008625980-Sorting-completions-in-provider
  protected @NotNull Iterable<? extends LookupElement> applyFinalSorter(Iterable<? extends LookupElement> sortedByRelevance) {
    if (sortedByRelevance.iterator().hasNext()) {
      return myFinalSorter.sort(sortedByRelevance, Objects.requireNonNull(myProcess.getParameters()));
    }
    return sortedByRelevance;
  }

  private @NotNull List<LookupElement> fillModelByRelevance(@NotNull LookupElementListPresenter lookup,
                                                            @NotNull Set<? extends LookupElement> items,
                                                            @NotNull Iterable<? extends LookupElement> sortedElements,
                                                            @Nullable LookupElement relevantSelection) {
    Iterator<? extends LookupElement> byRelevance = sortedElements.iterator();

    final LinkedHashSet<LookupElement> model = new LinkedHashSet<>();

    addTopPriorityItems(model);
    addPrefixItems(model);
    addFrozenItems(items, model);
    if (model.size() < MAX_PREFERRED_COUNT) {
      addSomeItems(model, byRelevance, _ -> model.size() >= MAX_PREFERRED_COUNT);
    }
    addCurrentlySelectedItemToTop(lookup, items, model);

    freezeTopItems(lookup, model);

    ensureItemAdded(items, model, byRelevance, lookup.getCurrentItem());
    ensureItemAdded(items, model, byRelevance, relevantSelection);
    ContainerUtil.addAll(model, byRelevance);

    return new ArrayList<>(model);
  }

  private static void ensureItemAdded(@NotNull Set<? extends LookupElement> items,
                                      @NotNull LinkedHashSet<? super LookupElement> model,
                                      @NotNull Iterator<? extends LookupElement> byRelevance,
                                      @Nullable LookupElement item) {
    if (item != null && items.contains(item) && !model.contains(item)) {
      addSomeItems(model, byRelevance, lastAdded -> lastAdded == item);
    }
  }

  @ApiStatus.Internal
  @Override
  final protected boolean isTopPriorityItem(@Nullable LookupElement item) {
    return item != null && TopPriorityLookupElement.isTopPriorityItem(item);
  }

  /**
   * @see TopPriorityLookupElement#NEVER_AUTOSELECT_TOP_PRIORITY_ITEM
   */
  private boolean isNeverAutoselectedTopPriorityItem(@Nullable LookupElement item) {
    if (item == null || !isTopPriorityItem(item)) return false;
    return TopPriorityLookupElement.isNeverAutoselectTopPriorityItem(item);
  }

  private void freezeTopItems(@NotNull LookupElementListPresenter lookup, @NotNull LinkedHashSet<? extends LookupElement> model) {
    myFrozenItems.clear();
    if (lookup.isShown()) {
      myFrozenItems.addAll(model);
    }
  }

  private void addFrozenItems(@NotNull Set<? extends LookupElement> items, @NotNull LinkedHashSet<? super LookupElement> model) {
    myFrozenItems.removeIf(element -> !element.isValid() || !items.contains(element));
    model.addAll(myFrozenItems);
  }

  private void addTopPriorityItems(@NotNull LinkedHashSet<? super LookupElement> model) {
    List<LookupElement> priorityItems = getTopPriorityItems();
    if (priorityItems.isEmpty()) return;
    ContainerUtil.addAll(model, sortByRelevance(groupItemsBySorter(priorityItems)));
  }

  private void addPrefixItems(@NotNull LinkedHashSet<? super LookupElement> model) {
    ContainerUtil.addAll(model, sortByRelevance(groupItemsBySorter(getPrefixItems(true))));
    ContainerUtil.addAll(model, sortByRelevance(groupItemsBySorter(getPrefixItems(false))));
  }

  private void addCurrentlySelectedItemToTop(@NotNull LookupElementListPresenter lookup,
                                             @NotNull Set<? extends LookupElement> items,
                                             @NotNull LinkedHashSet<? super LookupElement> model) {
    if (!lookup.isSelectionTouched()) {
      LookupElement lastSelection = lookup.getCurrentItem();
      if (items.contains(lastSelection) && lastSelection != null && !isCustomElement(lastSelection)) {
        model.add(lastSelection);
      }
    }
  }

  private static void addSomeItems(@NotNull Set<? super LookupElement> model,
                                   @NotNull Iterator<? extends LookupElement> iterator,
                                   @NotNull Predicate<? super LookupElement> stopWhen) {
    while (iterator.hasNext()) {
      LookupElement item = iterator.next();
      model.add(item);
      if (stopWhen.test(item)) {
        break;
      }
    }
  }

  @ApiStatus.Internal
  // thread safe
  protected @NotNull Iterable<LookupElement> sortByRelevance(@NotNull MultiMap<CompletionSorterImpl, LookupElement> inputBySorter) {
    if (inputBySorter.isEmpty()) return Collections.emptyList();

    List<Map.Entry<CompletionSorterImpl, Classifier<LookupElement>>> entries = new ArrayList<>(myClassifiers.entrySet());
    List<LookupElement> result = new ArrayList<>(); // need to collect, as the resulting Iterable can be iterated several times
    for (Map.Entry<CompletionSorterImpl, Classifier<LookupElement>> entry : entries) {
      Iterable<LookupElement> classified = entry.getValue().classify(inputBySorter.get(entry.getKey()), createContext());
      for (LookupElement element : classified) {
        result.add(element);
      }
    }
    return result;
  }

  private @NotNull ProcessingContext createContext() {
    ProcessingContext context = new ProcessingContext();
    context.put(PREFIX_CHANGES, myPrefixChanges);
    context.put(WEIGHING_CONTEXT, this);
    return context;
  }

  @ApiStatus.Internal
  public void setLastLookupPrefix(@NotNull String lookupPrefix) {
    myLastLookupPrefix = lookupPrefix;
  }

  public @Nullable String getLastLookupPrefix() {
    return myLastLookupPrefix;
  }

  @Override
  public @NotNull LookupArranger createEmptyCopy() {
    return new BaseCompletionLookupArranger(myProcess);
  }

  private int getItemToSelect(@NotNull LookupElementListPresenter lookup,
                              @NotNull List<? extends LookupElement> items,
                              boolean onExplicitAction,
                              @Nullable LookupElement mostRelevant) {
    if (items.isEmpty() || lookup.getLookupFocusDegree() == LookupFocusDegree.UNFOCUSED) {
      return 0;
    }

    if (lookup.isSelectionTouched() || !onExplicitAction) {
      final LookupElement lastSelection = lookup.getCurrentItem();
      int old = ContainerUtil.indexOfIdentity(items, lastSelection);
      if (old >= 0) {
        return old;
      }

      LookupElement selectedValue = lookup.getCurrentItemOrEmpty();
      if (selectedValue instanceof EmptyLookupItem emptyLookupItem && emptyLookupItem.isLoading()) {
        int index = lookup.getSelectedIndex();
        if (index >= 0 && index < items.size()) {
          return index;
        }
      }

      for (int i = 0; i < items.size(); i++) {
        LookupElementPresentation p1 = getDefaultPresentation(items.get(i));
        LookupElementPresentation p2 = lastSelection == null ? null : getDefaultPresentation(lastSelection);
        if (p1 != null && p2 != null && PRESENTATION_COMPARATOR.compare(p1, p2) == 0) {
          return i;
        }
      }
    }

    LookupElement exactMatch = getBestExactMatch(items);
    return Math.max(0, ContainerUtil.indexOfIdentity(items, exactMatch != null ? exactMatch : mostRelevant));
  }

  /**
   * @return the presentation returned by {@link LookupElement#renderElement} at the moment of this item's addition to the lookup.
   */
  @ApiStatus.Internal
  public static LookupElementPresentation getDefaultPresentation(@NotNull LookupElement item) {
    return item.getUserData(DEFAULT_PRESENTATION);
  }

  protected @NotNull List<LookupElement> getExactMatches(@NotNull List<? extends LookupElement> items) {
    Editor editor = InjectedLanguageEditorUtil.getTopLevelEditor(myProcess.getParameters().getEditor());
    String selectedText = editor.getSelectionModel().getSelectedText();
    List<LookupElement> exactMatches = new SmartList<>();
    for (LookupElement item : items) {
      if (isPrefixItem(item, true) || item.getLookupString().equals(selectedText)) {
        exactMatches.add(item);
      }
    }
    return exactMatches;
  }

  private @Nullable LookupElement getBestExactMatch(@NotNull List<? extends LookupElement> items) {
    List<LookupElement> exactMatches = getExactMatches(items);
    if (exactMatches.isEmpty()) return null;

    if (exactMatches.size() == 1) {
      return exactMatches.getFirst();
    }

    return sortByRelevance(groupItemsBySorter(exactMatches)).iterator().next();
  }

  private @Nullable LookupElement findMostRelevantItem(@NotNull Iterable<? extends LookupElement> sorted) {
    LookupElement candidate = null;
    for (LookupElement element : sorted) {
      if (mySkippedItems.contains(element)) continue;
      if (!isNeverAutoselectedTopPriorityItem(element)) {
        return element;
      }
      if (candidate == null) {
        candidate = element;
      }
    }

    return candidate;
  }

  private boolean shouldSkip(@NotNull LookupElement element) {
    CompletionLocation location = getLocation();
    for (CompletionPreselectSkipper skipper : mySkippers) {
      if (skipper.skipElement(element, location)) {
        if (LOG.isDebugEnabled()) {
          LOG.debug("Skipped element " + element + " by " + skipper);
        }
        return true;
      }
    }
    return false;
  }

  private @NotNull CompletionLocation getLocation() {
    if (myLocation == null) {
      synchronized (this) {
        if (myLocation == null) {
          myLocation = new CompletionLocation(Objects.requireNonNull(myProcess.getParameters()));
        }
      }
    }
    return myLocation;
  }

  @ApiStatus.Internal
  @Override
  public synchronized void prefixChanged(@NotNull String newAdditionalPrefix) {
    myPrefixChanges++;
    myFrozenItems.clear();
    myTrimRetainedItems.clear();
    super.prefixChanged(newAdditionalPrefix);
  }

  @Override
  public void prefixTruncated(@NotNull LookupEx lookup, int hideOffset) {
    if (hideOffset < lookup.getEditor().getCaretModel().getOffset()) {
      myProcess.scheduleRestart();
      return;
    }
    myProcess.prefixUpdated();
    lookup.hideLookup(false);
  }

  @Override
  public boolean isCompletion() {
    return true;
  }
}
