// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.util.gotoByName;

import com.intellij.concurrency.JobLauncher;
import com.intellij.concurrency.SensitiveProgressWrapper;
import com.intellij.ide.actions.searcheverywhere.FoundItemDescriptor;
import com.intellij.navigation.ChooseByNameContributor;
import com.intellij.navigation.GotoClassContributor;
import com.intellij.navigation.NavigationItem;
import com.intellij.navigation.StreamingChooseByNameContributor;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.codeStyle.MatcherWithFallback;
import com.intellij.psi.codeStyle.MinusculeMatcher;
import com.intellij.psi.codeStyle.NameUtil;
import com.intellij.psi.codeStyle.PreferStartMatchMatcherWrapper;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.util.proximity.PsiProximityComparator;
import com.intellij.util.CollectConsumer;
import com.intellij.util.Consumer;
import com.intellij.util.Processor;
import com.intellij.util.SmartList;
import com.intellij.util.SynchronizedCollectConsumer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FindSymbolParameters;
import com.intellij.util.indexing.IdFilter;
import com.intellij.util.text.matching.MatchedFragment;
import com.intellij.util.text.matching.MatchingMode;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

public class DefaultChooseByNameItemProvider implements ChooseByNameInScopeItemProvider {
  private static final Logger LOG = Logger.getInstance(DefaultChooseByNameItemProvider.class);
  private static final char UNIVERSAL_SEPARATOR_CHAR = '\u0000';
  private static final String UNIVERSAL_SEPARATOR = String.valueOf(UNIVERSAL_SEPARATOR_CHAR);

  @ApiStatus.Internal
  public static final int EXACT_MATCH_BONUS = 5000;
  @ApiStatus.Internal
  public static final int EXACT_MATCH_DEGREE = PreferStartMatchMatcherWrapper.START_MATCH_WEIGHT + EXACT_MATCH_BONUS;
  private static final String EXACT_MATCH_REGISTRY_KEY = "search.everywhere.qualified.symbols.exact.match.priority";

  private final SmartPsiElementPointer<PsiElement> myContext;

  public DefaultChooseByNameItemProvider(@Nullable PsiElement context) {
    myContext = context == null ? null : SmartPointerManager.getInstance(context.getProject()).createSmartPsiElementPointer(context);
  }

  @Override
  public boolean filterElements(@NotNull ChooseByNameViewModel base,
                                @NotNull String pattern,
                                boolean everywhere,
                                @NotNull ProgressIndicator indicator,
                                @NotNull Processor<Object> consumer) {
    return filterElementsWithWeights(base, createParameters(base, pattern, everywhere), indicator,
                                     res -> consumer.process(res.getItem()));
  }

  @Override
  public boolean filterElements(@NotNull ChooseByNameViewModel base,
                                @NotNull FindSymbolParameters parameters,
                                @NotNull ProgressIndicator indicator,
                                @NotNull Processor<Object> consumer) {
    return filterElementsWithWeights(base, parameters, indicator, res -> consumer.process(res.getItem()));
  }

  @Override
  public boolean filterElementsWithWeights(@NotNull ChooseByNameViewModel base,
                                           @NotNull String pattern,
                                           boolean everywhere,
                                           @NotNull ProgressIndicator indicator,
                                           @NotNull Processor<? super FoundItemDescriptor<?>> consumer) {
    return filterElementsWithWeights(base, createParameters(base, pattern, everywhere), indicator, consumer);
  }

  @Override
  public boolean filterElementsWithWeights(@NotNull ChooseByNameViewModel base,
                                           @NotNull FindSymbolParameters parameters,
                                           @NotNull ProgressIndicator indicator,
                                           @NotNull Processor<? super FoundItemDescriptor<?>> consumer) {
    return ProgressManager.getInstance().computePrioritized(
      () -> filterElements(base, indicator, myContext == null ? null : myContext.getElement(),
                           () -> base.getModel().getNames(parameters.isSearchInLibraries()), consumer, parameters));
  }

  /**
   * Filters and sorts elements in the given choose by name popup according to the given pattern.
   *
   * @param indicator Progress indicator which can be used to cancel the operation
   * @param context The PSI element currently open in the editor (used for proximity ordering of returned results)
   * @param consumer The consumer to which the results (normally NavigationItem instances) are passed
   * @return true if the operation completed normally, false if it was interrupted
   */
  public static boolean filterElements(@NotNull ChooseByNameViewModel base,
                                       @NotNull String pattern,
                                       boolean everywhere,
                                       @NotNull ProgressIndicator indicator,
                                       @Nullable PsiElement context,
                                       @NotNull Processor<Object> consumer) {
    return filterElements(base, indicator, context, null,
                          res -> consumer.process(res.getItem()),
                          createParameters(base, pattern, everywhere));
  }

  private static boolean filterElements(@NotNull ChooseByNameViewModel base,
                                        @NotNull ProgressIndicator indicator,
                                        @Nullable PsiElement context,
                                        @Nullable Supplier<String[]> allNamesProducer,
                                        @NotNull Processor<? super FoundItemDescriptor<?>> consumer,
                                        @NotNull FindSymbolParameters parameters) {
    boolean everywhere = parameters.isSearchInLibraries();
    String pattern = parameters.getCompletePattern();
    if (base.getProject() != null) {
      base.getProject().putUserData(ChooseByNamePopup.CURRENT_SEARCH_PATTERN, pattern);
    }

    boolean preferStartMatches = !pattern.startsWith("*");

    List<StreamingChooseByNameContributor> streamedContributors = getStreamedContributors(base);
    if (streamedContributors.isEmpty()) {
      List<MatchResult> namesList = getSortedNamesForAllWildcards(base, parameters, indicator, allNamesProducer, preferStartMatches);

      indicator.checkCanceled();

      return processByNames(base, everywhere, indicator, context, consumer, namesList, parameters, Collections.emptyList());
    }

    // The streamed contributors run in parallel with the name-based phase, and each element reaches the consumer
    // when it arrives. The two sides share one consumer, so the calls go through one lock.
    AtomicBoolean stopped = new AtomicBoolean();
    Object consumerLock = new Object();
    Processor<FoundItemDescriptor<?>> sharedConsumer = descriptor -> {
      synchronized (consumerLock) {
        if (stopped.get()) return false;
        boolean keepGoing = consumer.process(descriptor);
        if (!keepGoing) {
          stopped.set(true);
        }
        return keepGoing;
      }
    };

    // A cancellation of this wrapper stops only the streamed side, not the search of the caller
    ProgressIndicator streamIndicator = new SensitiveProgressWrapper(indicator);
    List<Future<Boolean>> streamed = new ArrayList<>(streamedContributors.size());
    try {
      for (StreamingChooseByNameContributor contributor : streamedContributors) {
        streamed.add(ApplicationManager.getApplication().executeOnPooledThread(
          () -> streamContributor(base, contributor, parameters, streamIndicator, preferStartMatches, sharedConsumer)));
      }

      List<MatchResult> namesList = getSortedNamesForAllWildcards(base, parameters, indicator, allNamesProducer, preferStartMatches);

      indicator.checkCanceled();

      boolean completed = processByNames(base, everywhere, indicator, context, sharedConsumer, namesList, parameters, streamedContributors);
      if (stopped.get()) return false;
      for (Future<Boolean> future : streamed) {
        completed &= waitForStreamedContributor(future, indicator);
      }
      return completed && !stopped.get();
    }
    finally {
      // An early exit abandons an unfinished stream instead of a join: the caller can hold a read action,
      // and a join under it would block a pending write action. The cancel reaches the stream at its next
      // cancellation check, and the stopped gate blocks a late delivery.
      stopped.set(true);
      streamIndicator.cancel();
    }
  }

  private static @Unmodifiable @NotNull List<StreamingChooseByNameContributor> getStreamedContributors(@NotNull ChooseByNameViewModel base) {
    if (!(base.getModel() instanceof ContributorsBasedGotoByModel model)) return Collections.emptyList();
    if (!Registry.is("search.everywhere.streamed.contributors", true)) return Collections.emptyList();
    return model.getStreamedContributors();
  }

  /**
   * Runs one streamed contributor under {@code indicator} and sends each element to {@code consumer}
   * with the weight that the name-based phase gives. Returns {@code false} when the stream did not
   * run to its end: a cancellation or a consumer stop.
   */
  private static boolean streamContributor(@NotNull ChooseByNameViewModel base,
                                           @NotNull StreamingChooseByNameContributor contributor,
                                           @NotNull FindSymbolParameters parameters,
                                           @NotNull ProgressIndicator indicator,
                                           boolean preferStartMatches,
                                           @NotNull Processor<? super FoundItemDescriptor<?>> consumer) {
    ChooseByNameModel model = base.getModel();
    String pattern = parameters.getCompletePattern();
    MinusculeMatcher nameMatcher = buildPatternMatcher(convertToMatchingPattern(base, buildNamePattern(base, pattern)), preferStartMatches);
    MinusculeMatcher fullMatcher = buildFullMatcher(parameters, base);
    String exactMatchPattern = buildExactMatchPattern(base, pattern);
    GotoClassContributor qualifiedNameSource = contributor instanceof GotoClassContributor gotoClassContributor ? gotoClassContributor : null;
    AtomicBoolean keepGoing = new AtomicBoolean(true);
    try {
      ProgressManager.getInstance().executeProcessUnderProgress(() -> {
        contributor.processStreamedElements(parameters, item -> {
          indicator.checkCanceled();
          MatchResult qualifiedResult = matchStreamedQualifiedName(model, fullMatcher, item, qualifiedNameSource);
          if (qualifiedResult == null) return true;
          String name = item.getName();
          MatchResult nameResult = name == null ? null : matchName(nameMatcher, name);
          int degree = nameResult != null ? nameResult.matchingDegree : qualifiedResult.matchingDegree;
          int weight = isExactQualifiedMatch(exactMatchPattern, qualifiedResult) ? degree + EXACT_MATCH_BONUS : degree;
          boolean accepted = consumer.process(new FoundItemDescriptor<>(item, weight));
          keepGoing.compareAndSet(true, accepted);
          return accepted;
        });
      }, indicator);
    }
    catch (CancellationException e) {
      return false;
    }
    catch (IndexNotReadyException e) {
      return true;
    }
    catch (Throwable e) {
      rethrowControlFlowException(e);
      LOG.error(e);
      return true;
    }
    return keepGoing.get();
  }

  /**
   * Waits for the end of one streamed contributor. The wait polls {@code indicator}, so a pending
   * write action cancels the caller instead of a block under its read action.
   */
  private static boolean waitForStreamedContributor(@NotNull Future<Boolean> future, @NotNull ProgressIndicator indicator) {
    try {
      while (true) {
        indicator.checkCanceled();
        try {
          return future.get(10, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException ignored) {
        }
      }
    }
    catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
    catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof CancellationException) return false;
      LOG.error(cause);
      return true;
    }
  }

  private static @NotNull List<MatchResult> getSortedNamesForAllWildcards(@NotNull ChooseByNameViewModel base,
                                                                          @NotNull FindSymbolParameters parameters,
                                                                          @NotNull ProgressIndicator indicator,
                                                                          @Nullable Supplier<String[]> allNamesProducer,
                                                                          boolean preferStartMatches) {
    final var rawPattern = parameters.getCompletePattern();
    final var qualifiedNamePattern = buildQualifiedNamePattern(base,rawPattern);
    final var qualifiedMatchingPattern = convertToMatchingPattern(base, qualifiedNamePattern);
    final var namePattern = buildNamePattern(base, rawPattern);
    final var matchingPattern = convertToMatchingPattern(base, namePattern);
    if (qualifiedMatchingPattern.isEmpty() && !base.canShowListForEmptyPattern()) return Collections.emptyList();

    // eskr: what if we returned an ordered set here? Microbenchmark required!
    // can essentially check only the qualified name pattern here
    final var result = getSortedNames(base, parameters, indicator, allNamesProducer, rawPattern, matchingPattern, qualifiedMatchingPattern, preferStartMatches);
    if (!qualifiedNamePattern.contains("*")) return result;

    final Set<String> allNames = new HashSet<>(ContainerUtil.map(result, mr -> mr.elementName));
    for (int i = 1; i < qualifiedNamePattern.length() - 1; i++) {
      if (qualifiedNamePattern.charAt(i) != '*') continue;

      final var matchingSubPattern = convertToMatchingPattern(base, qualifiedNamePattern.substring(i + 1));
      final var resultForSuffix = getSortedNames(base, parameters, indicator, allNamesProducer, rawPattern, matchingSubPattern, preferStartMatches);

      for (final var singleMatch : resultForSuffix) {
        if (allNames.add(singleMatch.elementName)) {
          result.add(singleMatch);
        }
      }
    }
    return result;
  }

  private static @NotNull List<MatchResult> getSortedNames(@NotNull ChooseByNameViewModel base,
                                                           @NotNull FindSymbolParameters parameters,
                                                           @NotNull ProgressIndicator indicator,
                                                           @Nullable Supplier<String[]> allNamesProducer,
                                                           @NotNull String rawPattern,
                                                           @NotNull String namePattern,
                                                           boolean preferStartMatches) {
    return getSortedNames(base, parameters, indicator, allNamesProducer, rawPattern, namePattern, null, preferStartMatches);
  }

  private static @NotNull List<MatchResult> getSortedNames(@NotNull ChooseByNameViewModel base,
                                                           @NotNull FindSymbolParameters parameters,
                                                           @NotNull ProgressIndicator indicator,
                                                           @Nullable Supplier<String[]> allNamesProducer,
                                                           @NotNull String rawPattern,
                                                           @NotNull String namePattern,
                                                           @Nullable String qualifiedNamePattern,
                                                           boolean preferStartMatches) {
    final var namesList = getAllNames(base, parameters, indicator, allNamesProducer, namePattern, qualifiedNamePattern, preferStartMatches);

    indicator.checkCanceled();

    final var started = System.currentTimeMillis();
    final var comparingPattern = qualifiedNamePattern != null ? qualifiedNamePattern : namePattern;
    final Comparator<MatchResult> byNameEquality =
      Comparator.comparing((MatchResult mr) -> !rawPattern.equalsIgnoreCase(mr.elementName))
        .thenComparing((MatchResult mr) -> !comparingPattern.equalsIgnoreCase(mr.elementName))
        .thenComparing(Comparator.naturalOrder());
    namesList.sort(cancellable(byNameEquality));
    if (LOG.isDebugEnabled()) {
      LOG.debug("sorted:"+ (System.currentTimeMillis() - started) + ",results:" + namesList.size());
    }
    return namesList;
  }

  /**
   * Makes a sort cancellable without paying for {@link ProgressManager#checkCanceled()} on every comparison:
   * sorting ~100k names performs millions of comparisons, so the check is done once per {@code 1024} of them.
   * The returned comparator is stateful and must be used for a single-threaded sort only.
   */
  @ApiStatus.Internal
  protected static @NotNull <T> Comparator<T> cancellable(@NotNull Comparator<? super T> delegate) {
    int[] counter = {0};
    return (o1, o2) -> {
      if ((++counter[0] & 0x3FF) == 0) {
        ProgressManager.checkCanceled();
      }
      return delegate.compare(o1, o2);
    };
  }

  private static @NotNull List<MatchResult> getAllNames(@NotNull ChooseByNameViewModel base,
                                                        @NotNull FindSymbolParameters parameters,
                                                        @NotNull ProgressIndicator indicator,
                                                        @Nullable Supplier<String[]> allNamesProducer,
                                                        @NotNull String namePattern,
                                                        @Nullable String qualifiedNamePattern,
                                                        boolean preferStartMatches) {
    final List<MatchResult> namesList = new ArrayList<>();
    final CollectConsumer<MatchResult> collector = new SynchronizedCollectConsumer<>(namesList);
    if (base.getModel() instanceof ChooseByNameModelEx chooseByNameModelEx) {
      indicator.checkCanceled();
      final var started = System.currentTimeMillis();
      final var qualifiedNameMatcher = qualifiedNamePattern != null && !qualifiedNamePattern.equals(namePattern)
                                       ? buildPatternMatcher(qualifiedNamePattern, preferStartMatches) : null;
      final var nameMatcher = buildPatternMatcher(namePattern, preferStartMatches);
      Processor<String> nameProcessor = name -> {
        indicator.checkCanceled();
        final var result = matches(base, namePattern, nameMatcher, qualifiedNamePattern, qualifiedNameMatcher, name);
        if (result != null) {
          collector.consume(result);
          return true;
        }
        if (base.getModel() instanceof MatchResultCustomizerModel customizerModel) {
          for (final var altName : customizerModel.getAltNames(name)) {
            final var altResult = matches(base, namePattern, nameMatcher, qualifiedNamePattern, qualifiedNameMatcher, altName, name);
            if (altResult != null) {
              collector.consume(altResult);
              return true;
            }
          }
        }
        return false;
      };
      // A streamed contributor gives whole elements in parallel, so the name phase skips it.
      if (chooseByNameModelEx instanceof ContributorsBasedGotoByModel gotoModel) {
        gotoModel.processNames(nameProcessor, parameters, getStreamedContributors(base));
      }
      else {
        chooseByNameModelEx.processNames(nameProcessor, parameters);
      }
      if (LOG.isDebugEnabled()) {
        LOG.debug("loaded + matched:"+ (System.currentTimeMillis() - started)+ "," + collector.getResult().size());
      }
    }
    else {
      if (allNamesProducer == null) {
        throw new IllegalArgumentException("Need to specify allNamesProducer when using a model which isn't a ChooseByNameModelEx");
      }
      final var names = allNamesProducer.get();
      final var started = System.currentTimeMillis();
      processNamesByPattern(base, names, namePattern, collector, preferStartMatches);
      if (LOG.isDebugEnabled()) {
        LOG.debug("matched:"+ (System.currentTimeMillis() - started)+ "," + names.length);
      }
    }
    synchronized (collector) {
      return new ArrayList<>(namesList);
    }
  }

  private static @NotNull FindSymbolParameters createParameters(@NotNull ChooseByNameViewModel base, @NotNull String pattern, boolean everywhere) {
    ChooseByNameModel model = base.getModel();
    IdFilter idFilter = model instanceof ContributorsBasedGotoByModel ? IdFilter.getProjectIdFilter(
      ((ContributorsBasedGotoByModel)model).getProject(), everywhere) : null;
    GlobalSearchScope searchScope = FindSymbolParameters.searchScopeFor(base.getProject(), everywhere);
    return new FindSymbolParameters(pattern, buildNamePattern(base, pattern), searchScope, idFilter);
  }

  protected static boolean processByNames(@NotNull ChooseByNameViewModel base,
                                        boolean everywhere,
                                        @NotNull ProgressIndicator indicator,
                                        @Nullable PsiElement context,
                                        @NotNull Processor<? super FoundItemDescriptor<?>> consumer,
                                        @NotNull List<? extends MatchResult> namesList,
                                        @NotNull  FindSymbolParameters parameters) {
    return processByNames(base, everywhere, indicator, context, consumer, namesList, parameters, Collections.emptyList());
  }

  private static boolean processByNames(@NotNull ChooseByNameViewModel base,
                                        boolean everywhere,
                                        @NotNull ProgressIndicator indicator,
                                        @Nullable PsiElement context,
                                        @NotNull Processor<? super FoundItemDescriptor<?>> consumer,
                                        @NotNull List<? extends MatchResult> namesList,
                                        @NotNull FindSymbolParameters parameters,
                                        @NotNull List<? extends ChooseByNameContributor> excludedContributors) {
    List<Candidate> sameNameElements = new SmartList<>();

    ChooseByNameModel model = base.getModel();
    Comparator<Candidate> weightComparator = new Comparator<>() {
      @SuppressWarnings("unchecked") final
      Comparator<Object> modelComparator = model instanceof Comparator ? (Comparator<Object>)model :
                                           new PathProximityComparator(context);

      @Override
      public int compare(Candidate o1, Candidate o2) {
        int result = modelComparator.compare(o1.element(), o2.element());
        return result != 0 ? result : o1.qualifiedResult().compareTo(o2.qualifiedResult());
      }
    };

    MinusculeMatcher fullMatcher = buildFullMatcher(parameters, base);
    // Null when the search text cannot express an exact qualified match. See buildExactMatchPattern.
    String exactMatchPattern = buildExactMatchPattern(base, parameters.getCompletePattern());
    // An exact match goes first inside one name group. The plain Goto Class and Goto Symbol popups
    // drop the weight and keep the emission order, so the sort is what fixes them.
    // The order across name groups comes from namesList and stays as it is.
    Comparator<Candidate> groupComparator =
      exactMatchPattern == null ? weightComparator
                                : Comparator.comparing((Candidate c) -> !c.exactMatch()).thenComparing(weightComparator);

    for (MatchResult result : namesList) {
      indicator.checkCanceled();
      String name = result.elementName;

      // use interruptible call if possible
      Object[] elements = model instanceof ContributorsBasedGotoByModel
                          ? ((ContributorsBasedGotoByModel)model).getElementsByName(name, parameters, indicator, excludedContributors)
                          : model.getElementsByName(name, everywhere, buildNamePattern(base, parameters.getCompletePattern()));
      if (elements.length > 1) {
        sameNameElements.clear();
        for (final Object element : elements) {
          indicator.checkCanceled();
          MatchResult qualifiedResult = matchQualifiedName(model, fullMatcher, element);
          if (qualifiedResult != null) {
            sameNameElements.add(new Candidate(element, qualifiedResult, isExactQualifiedMatch(exactMatchPattern, qualifiedResult)));
          }
        }
        sameNameElements.sort(groupComparator);
        List<FoundItemDescriptor<?>> processedItems =
          ContainerUtil.map(sameNameElements, c -> new FoundItemDescriptor<>(c.element(), weightOf(result, c.exactMatch())));
        if (!ContainerUtil.process(processedItems, consumer)) return false;
      }
      else if (elements.length == 1) {
        MatchResult qualifiedResult = matchQualifiedName(model, fullMatcher, elements[0]);
        if (qualifiedResult != null) {
          int weight = weightOf(result, isExactQualifiedMatch(exactMatchPattern, qualifiedResult));
          if (!consumer.process(new FoundItemDescriptor<>(elements[0], weight))) return false;
        }
      }
    }
    return true;
  }

  /** One element of a group of elements that share a short name. */
  private record Candidate(@NotNull Object element, @NotNull MatchResult qualifiedResult, boolean exactMatch) { }

  private static int weightOf(@NotNull MatchResult nameResult, boolean exactMatch) {
    return exactMatch ? nameResult.matchingDegree + EXACT_MATCH_BONUS : nameResult.matchingDegree;
  }

  private static boolean isExactQualifiedMatch(@Nullable String exactMatchPattern, @NotNull MatchResult qualifiedResult) {
    return exactMatchPattern != null && isExactQualifiedMatch(exactMatchPattern, qualifiedResult.elementName);
  }

  @ApiStatus.Internal
  protected @NotNull PathProximityComparator getPathProximityComparator() {
    return new PathProximityComparator(myContext == null ? null : myContext.getElement());
  }

  private static @NotNull MinusculeMatcher buildFullMatcher(@NotNull FindSymbolParameters parameters, @NotNull ChooseByNameViewModel base) {
    final var fullRawPattern = buildFullPattern(base, parameters.getCompletePattern());
    final var fullNamePattern = buildFullPattern(base, base.transformPattern(parameters.getCompletePattern()));

    final var matcherFactory = ChooseByNameMatcherFactory.Companion.tryGetInstance();
    if (matcherFactory != null) {
      final var fullNameMatcher = matcherFactory.createMatcher(fullNamePattern, false);
      final var fullRawMatcher = matcherFactory.createMatcher(fullRawPattern, false);
      if (fullNameMatcher != null && fullRawMatcher != null) {
        return fullNamePattern.equals(fullRawPattern) ? fullNameMatcher : new MatcherWithFallback(fullNameMatcher, fullRawMatcher);
      }
    }

    return NameUtil.buildMatcherWithFallback(fullRawPattern, fullNamePattern, MatchingMode.IGNORE_CASE);
  }

  private static @NotNull String buildFullPattern(@NotNull ChooseByNameViewModel base, @NotNull String pattern) {
    var fullPattern = "*" + removeModelSpecificMarkup(base.getModel(), pattern);
    for (final var separator : base.getModel().getSeparators()) {
      fullPattern = StringUtil.replace(fullPattern, separator, "*" + UNIVERSAL_SEPARATOR + "*");
    }
    return fullPattern;
  }

  private static @NotNull String buildQualifiedNamePattern(@NotNull ChooseByNameViewModel base, @NotNull String pattern) {
    return removeModelSpecificMarkup(base.getModel(), base.transformPattern(pattern));
  }

  /**
   * The normalized qualified name an element must end with to count as an exact match,or null when the search text cannot express one.
   */
  private static @Nullable String buildExactMatchPattern(@NotNull ChooseByNameViewModel base, @NotNull String rawPattern) {
    if (!Registry.is(EXACT_MATCH_REGISTRY_KEY, true)) return null;

    ChooseByNameModel model = base.getModel();
    String transformedPattern = buildQualifiedNamePattern(base, rawPattern);
    if (!keepsTheLastName(model, removeModelSpecificMarkup(model, rawPattern), transformedPattern)) return null;

    return normalizeExactMatchPattern(model.getSeparators(), transformedPattern);
  }

  /**
   * True when {@link ChooseByNameViewModel#transformPattern} keeps the last name of the search text.
   * <p>
   * A model can drop the end of the search text. {@link GotoClassModel2} drops "#member", because the
   * Classes tab opens the class first and goes to the member after that. The class alone then answers
   * a part of the search text, so it is not an exact match. {@link GotoSymbolModel2} keeps "#member"
   * and drops only a method signature, which is not a name.
   */
  private static boolean keepsTheLastName(@NotNull ChooseByNameModel model,
                                          @NotNull String rawPattern,
                                          @NotNull String transformedPattern) {
    // A signature is not a part of a name. "pkg.Cls#method(int)" comes from Copy Reference.
    int signatureStart = rawPattern.indexOf('(');
    String rawName = signatureStart < 0 ? rawPattern : rawPattern.substring(0, signatureStart);
    return buildNamePattern(model, rawName).equals(buildNamePattern(model, transformedPattern));
  }

  /** @see #buildExactMatchPattern */
  @ApiStatus.Internal
  @VisibleForTesting
  public static @Nullable String normalizeExactMatchPattern(String @NotNull [] separators, @NotNull String rawPattern) {
    String pattern = rawPattern.stripTrailing();
    if (pattern.isEmpty() || pattern.indexOf('*') >= 0) return null;

    boolean hasSeparator = false;
    for (String separator : separators) {
      if (pattern.contains(separator)) {
        hasSeparator = true;
        pattern = StringUtil.replace(pattern, separator, UNIVERSAL_SEPARATOR);
      }
    }
    return hasSeparator ? pattern : null;
  }

  /**
   * True when the search text names the element exactly.
   */
  @ApiStatus.Internal
  @VisibleForTesting
  public static boolean isExactQualifiedMatch(@NotNull String normalizedPattern, @NotNull String normalizedFullName) {
    int offset = normalizedFullName.length() - normalizedPattern.length();
    if (offset < 0) return false;
    if (!normalizedFullName.regionMatches(offset, normalizedPattern, 0, normalizedPattern.length())) return false;
    if (offset == 0) return true;

    char preceding = normalizedFullName.charAt(offset - 1);
    return preceding == UNIVERSAL_SEPARATOR_CHAR || !Character.isJavaIdentifierPart(preceding);
  }

  /**
   * True when the weight holds the {@link #EXACT_MATCH_BONUS} bonus.
   */
  @ApiStatus.Internal
  public static boolean isInExactMatchDegreeRange(int degree) {
    return degree >= EXACT_MATCH_DEGREE - 1000;
  }

  private static @NotNull String buildNamePattern(@NotNull ChooseByNameViewModel base, @NotNull String pattern) {
    String transformedPattern = base.transformPattern(pattern);
    return buildNamePattern(base.getModel(), transformedPattern);
  }

  private static @NotNull String buildNamePattern(@NotNull ChooseByNameModel model, @NotNull String pattern) {
    var lastSeparatorOccurrence = 0;
    for (final var separator : model.getSeparators()) {
      int idx = pattern.lastIndexOf(separator);
      if (idx == pattern.length() - 1) {  // avoid empty name
        idx = pattern.lastIndexOf(separator, idx - 1);
      }
      lastSeparatorOccurrence = Math.max(lastSeparatorOccurrence, idx == -1 ? idx : idx + separator.length());
    }

    return pattern.substring(lastSeparatorOccurrence);
  }

  /**
   * The match of a streamed element against the full matcher. The full name comes from the contributor
   * itself when it gives one, with no lock. The full name of the model can come from the PSI of any
   * contributor, so the fallback reads it under a read action.
   */
  private static @Nullable MatchResult matchStreamedQualifiedName(@NotNull ChooseByNameModel model,
                                                                  @NotNull MinusculeMatcher fullMatcher,
                                                                  @NotNull NavigationItem item,
                                                                  @Nullable GotoClassContributor nameSource) {
    String fullName = nameSource != null ? nameSource.getQualifiedName(item) : null;
    if (fullName == null) {
      fullName = ReadAction.compute(() -> model.getFullName(item));
    }
    if (fullName == null) return null;

    for (String separator : model.getSeparators()) {
      fullName = StringUtil.replace(fullName, separator, UNIVERSAL_SEPARATOR);
    }
    return matchName(fullMatcher, fullName);
  }

  private static @Nullable MatchResult matchQualifiedName(@NotNull ChooseByNameModel model, @NotNull MinusculeMatcher fullMatcher, @NotNull Object element) {
    String fullName = model.getFullName(element);
    if (fullName == null) return null;

    for (String separator : model.getSeparators()) {
      fullName = StringUtil.replace(fullName, separator, UNIVERSAL_SEPARATOR);
    }
    return matchName(fullMatcher, fullName);
  }

  @Override
  public @NotNull List<String> filterNames(@NotNull ChooseByNameViewModel base, String @NotNull [] names, @NotNull String pattern) {
    boolean preferStartMatches = pattern.startsWith("*");
    pattern = convertToMatchingPattern(base, pattern);
    if (pattern.isEmpty() && !base.canShowListForEmptyPattern()) return Collections.emptyList();

    final List<String> filtered = new ArrayList<>();
    processNamesByPattern(base, names, pattern, result -> {
      synchronized (filtered) {
        filtered.add(result.elementName);
      }
    }, preferStartMatches);
    synchronized (filtered) {
      return filtered;
    }
  }

  private static void processNamesByPattern(final @NotNull ChooseByNameViewModel base,
                                            final String @NotNull [] names,
                                            final @NotNull String namePattern,
                                            final @NotNull Consumer<? super MatchResult> consumer,
                                            final boolean preferStartMatches) {
    final var nameMatcher = buildPatternMatcher(namePattern, preferStartMatches);
    final Processor<String> nameProcessor = name -> {
      ProgressManager.checkCanceled();
      MatchResult result = matches(base, namePattern, nameMatcher, name);
      if (result != null) {
        consumer.consume(result);
      }
      return true;
    };
    if (!JobLauncher.getInstance().invokeConcurrentlyUnderContextProgress(Arrays.asList(names), nameProcessor)) {
      throw new ProcessCanceledException();
    }
  }

  private static @NotNull String convertToMatchingPattern(@NotNull ChooseByNameViewModel base, @NotNull String pattern) {
    return addSearchPatternInEntireQueryDecorationIfNeeded(base, removeModelSpecificMarkup(base.getModel(), pattern));
  }

  private static @NotNull String addSearchPatternInEntireQueryDecorationIfNeeded(@NotNull ChooseByNameViewModel base, @NotNull String pattern) {
    final var trimmedPattern = pattern.trim();
    if (base.isSearchInAnyPlace() && trimmedPattern.length() > 1) {
      return "*" + pattern;
    }
    return pattern;
  }

  private static @NotNull String removeModelSpecificMarkup(@NotNull ChooseByNameModel model, @NotNull String pattern) {
    if (model instanceof ContributorsBasedGotoByModel) {
      pattern = ((ContributorsBasedGotoByModel)model).removeModelSpecificMarkup(pattern);
    }
    return pattern;
  }

  protected static @Nullable MatchResult matches(@NotNull ChooseByNameViewModel base,
                                                 @NotNull String namePattern,
                                                 @NotNull MinusculeMatcher nameMatcher,
                                                 @Nullable String name) {
    return matches(base, namePattern, nameMatcher, null, null, name, null);
  }

  protected static @Nullable MatchResult matches(@NotNull ChooseByNameViewModel base,
                                                 @NotNull String namePattern,
                                                 @NotNull MinusculeMatcher nameMatcher,
                                                 @Nullable String qualifiedNamePattern,
                                                 @Nullable MinusculeMatcher qualifiedNameMatcher,
                                                 @Nullable String name) {
    return matches(base, namePattern, nameMatcher, qualifiedNamePattern, qualifiedNameMatcher, name, null);
  }

  @ApiStatus.Internal
  protected static @Nullable MatchResult matches(@NotNull ChooseByNameViewModel base,
                                                 @NotNull String namePattern,
                                                 @NotNull MinusculeMatcher nameMatcher,
                                                 @Nullable String qualifiedNamePattern,
                                                 @Nullable MinusculeMatcher qualifiedNameMatcher,
                                                 @Nullable String name,
                                                 @Nullable String nameForMatch) {
    if (name == null) {
      return null;
    }
    if (base.getModel() instanceof CustomMatcherModel) {
      try {
        //noinspection CastToIncompatibleInterface
        // The only usage in monorepo so far is in rider, it just returns TRUE here. So, pointless?
        final var customMatch = ((CustomMatcherModel)base.getModel()).matches(name, namePattern) ? new MatchResult(name, 0, true) : null;
        //if (LOG.isDebugEnabled() && customMatch != null) {
        //  LOG.debug("custom result weight for name [" + name + "] = " + customMatch.matchingDegree);
        //}
        return customMatch;
      }
      catch (Exception e) {
        LOG.info(e);
        return null; // no matches appears valid result for "bad" pattern
      }
    }
    final var qualifiedMatch = qualifiedNameMatcher != null ? matchName(qualifiedNameMatcher, name, nameForMatch) : null;
    final var defaultMatch = qualifiedMatch != null ? qualifiedMatch : matchName(nameMatcher, name, nameForMatch);
    //if (LOG.isDebugEnabled() && defaultMatch != null) {
    //  LOG.debug("default result weight for name [" + name + "] = " + defaultMatch.matchingDegree);
    //}
    return defaultMatch;
  }

  private static @Nullable MatchResult matchName(@NotNull MinusculeMatcher matcher, @NotNull String name, @Nullable String nameForMatch) {
    @Nullable List<@NotNull MatchedFragment> fragments = matcher.match(name);
    return fragments != null ? new MatchResult(nameForMatch != null ? nameForMatch : name, matcher.matchingDegree(name, false, fragments), MinusculeMatcher.isStartMatch(fragments)) : null;
  }

  private static @Nullable MatchResult matchName(@NotNull MinusculeMatcher matcher, @NotNull String name) {
    return matchName(matcher, name, null);
  }

  protected static @NotNull MinusculeMatcher buildPatternMatcher(@NotNull String pattern, boolean preferStartMatches) {
    final var customProductByNameMatcherFactory = ChooseByNameMatcherFactory.Companion.tryGetInstance();
    if (customProductByNameMatcherFactory != null) {
      final var customProductMatcher = customProductByNameMatcherFactory.createMatcher(pattern, preferStartMatches);
      if (customProductMatcher != null) {
        return customProductMatcher;
      }
    }

    NameUtil.MatcherBuilder builder = NameUtil.buildMatcher(pattern).withMatchingMode(MatchingMode.IGNORE_CASE);
    if (preferStartMatches) {
      builder.preferringStartMatches();
    }

    return builder.build();
  }

  @ApiStatus.Internal
  protected static final class PathProximityComparator implements Comparator<Object> {
    private final @NotNull PsiProximityComparator myProximityComparator;

    private PathProximityComparator(final @Nullable PsiElement context) {
      myProximityComparator = new PsiProximityComparator(context);
    }

    private static boolean isCompiledWithoutSource(Object o) {
      return o instanceof PsiCompiledElement && ((PsiCompiledElement)o).getNavigationElement() == o;
    }

    @Override
    public int compare(final Object o1, final Object o2) {
      int rc = myProximityComparator.compare(o1, o2);
      if (rc != 0) return rc;

      int o1Weight = isCompiledWithoutSource(o1) ? 1 : 0;
      int o2Weight = isCompiledWithoutSource(o2) ? 1 : 0;
      return o1Weight - o2Weight;
    }
  }
}