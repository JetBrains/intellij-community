// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi.search.searches;

import com.intellij.openapi.application.DumbAwareSearchParameters;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.LocalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.search.QuerySearchRequest;
import com.intellij.psi.search.SearchRequestCollector;
import com.intellij.psi.search.SearchRequestQuery;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.search.SearchSession;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.MergeQuery;
import com.intellij.util.PairProcessor;
import com.intellij.util.Processor;
import com.intellij.util.Query;
import com.intellij.util.QueryExecutor;
import com.intellij.util.UniqueResultsQuery;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Locates all references to a specified PSI element.
 * <p>
 * A {@code search} method only builds a {@link Query}. The search runs when the caller calls
 * {@link Query#forEach}, {@link Query#findAll}, {@link Query#findFirst} or a similar method of the query.
 * The search asks every {@link #EP_NAME} executor and every {@link ReferenceSearcher} for the references.
 * The platform executors register word requests in {@link SearchParameters#getOptimizer()}.
 * {@link PsiSearchHelper#processRequests} then merges the word requests and scans the candidate files in parallel.
 *
 * <h3>Which thread</h3>
 * Run the query on a background thread. The search reads the indexes and the PSI of many files and can take seconds.
 * Run it under a {@link com.intellij.openapi.progress.ProgressIndicator} or inside a coroutine.
 * The search cancels on the indicator or on the coroutine job. Without them, the search cannot be canceled.
 * Do not run the query on the EDT.
 *
 * <h3>Outside a read action</h3>
 * This is the preferred way. The search takes a short read action for each candidate file.
 * It scans the files on several threads. When a write action starts, the search yields and continues with the files that it has not scanned yet.
 * In the dumb mode the search waits for the smart mode before it runs an executor.
 * The first platform executor waits for the smart mode to collect the {@link ReferenceSearcher} requests, and the other executors run after it.
 * Do not wrap the whole search in {@code ReadAction.nonBlocking}, {@code readAction {}} or {@code smartReadAction {}}.
 * Each write action cancels such a read action, and the search starts again from the first file.
 *
 * <h3>Inside a read action</h3>
 * This is allowed, but the read action of the caller blocks every write action until the search ends.
 * The search still scans the files on several threads. Once a write action waits, it continues on the calling thread only.
 * Then the consumer can get a reference a second time, because a canceled scan thread can still run the consumer for that reference.
 * The search cannot wait for the smart mode inside a read action. In the dumb mode it delivers no result and spins
 * until the dumb mode ends or the caller cancels the read action.
 * Run the query inside a read action only when the scope is small, for example a {@link LocalSearchScope} of one file.
 * The usage highlighting in an editor does this.
 *
 * <h3>The consumer of {@link Query#forEach}</h3>
 * The platform executors call the consumer inside a read action and on an arbitrary thread.
 * A plugin executor can call the consumer outside a read action. Wrap the PSI access of the consumer in a read action when the search runs outside a read action.
 * A nested read action is cheap. Keep the consumer short, because it runs under the read action of the search and delays the write actions.
 * Do not start a write action in the consumer. Return {@code false} from the consumer to stop the search.
 *
 * <h3>The results</h3>
 * A {@link PsiReference} from the result is valid until the next PSI change.
 * Use the references in the same read action, or check {@code reference.getElement().isValid()} before each later use.
 * Do not keep the references across a write action. Call {@link Query#findFirst} or {@link Query#anyMatch} when one reference is enough.
 *
 * <h3>Example</h3>
 * <pre>{@code
 * // on a background thread, under a progress indicator, outside a read action
 * ReferencesSearch.search(method, GlobalSearchScope.projectScope(project)).forEach(reference -> {
 *   // a plugin executor can call the consumer outside a read action
 *   result.add(ReadAction.computeBlocking(() -> SmartPointerManager.createPointer(reference.getElement())));
 *   return true;
 * });
 * }</pre>
 *
 * <h3>For an executor</h3>
 * Extend {@link com.intellij.openapi.application.QueryExecutorBase} with {@code requireReadAction = true}, or implement {@link ReferenceSearcher}.
 * Both run the executor inside a read action, and both wait for the smart mode when the executor is not {@link com.intellij.openapi.project.DumbAware}.
 * Read the scope with {@link SearchParameters#getEffectiveSearchScope()}. It takes its own read action, so an executor can call it on any thread.
 * Prefer {@link SearchParameters#getOptimizer()} and {@link SearchRequestCollector#searchWord} over an own file scan.
 * The platform merges the word requests of all executors into one index query and one scan of each candidate file.
 *
 * @author max
 * @see PsiReference
 * @see ReferenceSearcher
 * @see com.intellij.model.search.SearchService
 */
public final class ReferencesSearch extends ExtensibleQueryFactory<PsiReference, ReferencesSearch.SearchParameters> {
  public static final ExtensionPointName<QueryExecutor<PsiReference, ReferencesSearch.SearchParameters>> EP_NAME = ExtensionPointName.create("com.intellij.referencesSearch");
  private static final ReferencesSearch INSTANCE = new ReferencesSearch();

  private ReferencesSearch() {
    super(EP_NAME);
  }

  /**
   * The parameters of one reference search.
   * <p>
   * The constructor runs on any thread. It takes a read action to get the project of the element.
   * The first call of {@link #getEffectiveSearchScope()} takes a read action, because it computes the use scope of the element.
   */
  public static class SearchParameters implements DumbAwareSearchParameters, com.intellij.model.search.SearchParameters<PsiReference> {
    private final PsiElement myElementToSearch;
    private final SearchScope myScope;
    private volatile SearchScope myEffectiveScope;
    private final boolean myIgnoreAccessScope;
    private final SearchRequestCollector myOptimizer;
    private final Project myProject;
    private final boolean isSharedOptimizer;

    public SearchParameters(@NotNull PsiElement elementToSearch, @NotNull SearchScope scope, boolean ignoreAccessScope, @Nullable SearchRequestCollector optimizer) {
      myElementToSearch = elementToSearch;
      myScope = scope;
      myIgnoreAccessScope = ignoreAccessScope;
      isSharedOptimizer = optimizer != null;
      myOptimizer = optimizer == null ? new SearchRequestCollector(new SearchSession(elementToSearch)) : optimizer;
      myProject = PsiUtilCore.getProjectInReadAction(elementToSearch);
    }

    public SearchParameters(@NotNull PsiElement elementToSearch, @NotNull SearchScope scope, boolean ignoreAccessScope) {
      this(elementToSearch, scope, ignoreAccessScope, null);
    }

    @Override
    public final boolean areValid() {
      return isQueryValid();
    }

    @Override
    public boolean isQueryValid() {
      return myElementToSearch.isValid();
    }

    @Override
    public @NotNull Project getProject() {
      return myProject;
    }

    public @NotNull PsiElement getElementToSearch() {
      return myElementToSearch;
    }

    /**
     * @return the user-visible search scope, most often "Project Files" or "Project and Libraries".
     * Searchers most likely need to use {@link #getEffectiveSearchScope()}.
     */
    public SearchScope getScopeDeterminedByUser() {
      return myScope;
    }


    public boolean isIgnoreAccessScope() {
      return myIgnoreAccessScope;
    }

    public @NotNull SearchRequestCollector getOptimizer() {
      return myOptimizer;
    }

    /**
     * @return the scope determined by the user, cut to the use scope of the element unless {@link #isIgnoreAccessScope()}.
     * The first call computes the use scope in its own read action, so any thread can call this method.
     */
    public @NotNull SearchScope getEffectiveSearchScope () {
      if (myIgnoreAccessScope) {
        return myScope;
      }

      SearchScope scope = myEffectiveScope;
      if (scope == null) {
        scope = ReadAction.computeBlocking(() -> computeEffectiveSearchScope());
        if (scope == null) return LocalSearchScope.EMPTY;
        myEffectiveScope = scope;
      }
      return scope;
    }

    /** @return {@code null} when the element is invalid, so the next call computes the scope again */
    private @Nullable SearchScope computeEffectiveSearchScope() {
      if (!myElementToSearch.isValid()) return null;
      SearchScope useScope = PsiSearchHelper.getInstance(myElementToSearch.getProject()).getUseScope(myElementToSearch);
      return myScope.intersectWith(useScope);
    }
  }

  /**
   * Searches for references to the specified element in the scope in which such references are expected to be found, according to
   * dependencies and access rules.
   * <p>
   * The scope is the whole project with its libraries, cut to the use scope of the element.
   * This is the most expensive form. Pass a {@link LocalSearchScope} or a narrower {@link GlobalSearchScope} when you know where the references are.
   * This method takes a read action to get the project of the element.
   *
   * @param element the element (declaration) the references to which are requested.
   * @return the query allowing to enumerate the references.
   */
  public static @NotNull Query<PsiReference> search(@NotNull PsiElement element) {
    return search(element, GlobalSearchScope.allScope(PsiUtilCore.getProjectInReadAction(element)), false);
  }

  /**
   * Searches for references to the specified element in the specified scope.
   *
   * @param element the element (declaration) the references to which are requested.
   * @param searchScope the scope in which the search is performed.
   * @return the query allowing to enumerate the references.
   */
  public static @NotNull Query<PsiReference> search(@NotNull PsiElement element, @NotNull SearchScope searchScope) {
    return search(element, searchScope, false);
  }

  /**
   * Searches for references to the specified element in the specified scope, optionally returning also references which
   * are invalid because of access rules (e.g., references to a private method from a different class).
   *
   * @param element the element (declaration) the references to which are requested.
   * @param searchScope the scope in which the search is performed.
   * @param ignoreAccessScope if true, references which are invalid because of access rules are included in the results.
   * @return the query allowing to enumerate the references.
   */
  public static @NotNull Query<PsiReference> search(@NotNull PsiElement element, @NotNull SearchScope searchScope, boolean ignoreAccessScope) {
    return search(new SearchParameters(element, searchScope, ignoreAccessScope));
  }

  /**
   * Searches for references to the specified element according to the specified parameters.
   *
   * @param parameters the parameters for the search (contain also the element the references to which are requested).
   * @return the query allowing to enumerate the references.
   */
  public static @NotNull Query<PsiReference> search(@NotNull SearchParameters parameters) {
    Query<PsiReference> result = INSTANCE.createQuery(parameters);
    if (parameters.isSharedOptimizer) {
      return uniqueResults(result);
    }

    SearchRequestCollector requests = parameters.getOptimizer();

    return uniqueResults(new MergeQuery<>(result, new SearchRequestQuery(parameters.getProject(), requests)));
  }

  private static @NotNull Query<PsiReference> uniqueResults(@NotNull Query<? extends PsiReference> composite) {
    return new UniqueResultsQuery<>(composite, ReferenceDescriptor.MAPPER);
  }

  /**
   * Adds a reference search for {@code element} to {@code collector} instead of running it now.
   * <p>
   * An executor calls this from {@code processQuery} to search the references of a related element, for example the references of a property for a getter.
   * The platform runs the added search together with the other requests of the collector, in one scan of each candidate file.
   * The platform calls {@code processor} in the thread context of the executor that found the reference. This is not always a read action.
   * Pass {@code inReadAction = true} to the other overload when the processor reads PSI.
   */
  public static void searchOptimized(@NotNull PsiElement element,
                                     @NotNull SearchScope searchScope,
                                     boolean ignoreAccessScope,
                                     @NotNull SearchRequestCollector collector,
                                     @NotNull Processor<? super PsiReference> processor) {
    searchOptimized(element, searchScope, ignoreAccessScope, collector, false,
                    (psiReference, collector1) -> processor.process(psiReference));
  }

  public static void searchOptimized(@NotNull PsiElement element,
                                     @NotNull SearchScope searchScope,
                                     boolean ignoreAccessScope,
                                     @NotNull SearchRequestCollector collector,
                                     boolean inReadAction,
                                     @NotNull PairProcessor<? super PsiReference, ? super SearchRequestCollector> processor) {
    SearchRequestCollector nested = new SearchRequestCollector(collector.getSearchSession());
    Query<PsiReference> query = search(new SearchParameters(element, searchScope, ignoreAccessScope, nested));
    collector.searchQuery(new QuerySearchRequest(query, nested, inReadAction, processor));
  }
}
