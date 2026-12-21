// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl;

import com.google.common.collect.ImmutableRangeSet;
import com.google.common.collect.Maps;
import com.google.common.collect.Range;
import com.google.common.collect.RangeSet;
import com.intellij.extapi.psi.PsiFileBase;
import com.intellij.icons.AllIcons;
import com.intellij.lang.Language;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.RecursionGuard;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.Version;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.ResolveState;
import com.intellij.psi.scope.DelegatingScopeProcessor;
import com.intellij.psi.scope.PsiScopeProcessor;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiModificationTracker;
import com.intellij.psi.util.QualifiedName;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.Processor;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyLanguageFacadeKt;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.PythonLanguage;
import com.jetbrains.python.ast.PyAstElementVisitor;
import com.jetbrains.python.ast.impl.PyPsiUtilsCore;
import com.jetbrains.python.ast.impl.PyUtilCore;
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache;
import com.jetbrains.python.documentation.docstrings.DocStringUtil;
import com.jetbrains.python.psi.FutureFeature;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyAugAssignmentStatement;
import com.jetbrains.python.psi.PyBinaryExpression;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.psi.PyElementVisitor;
import com.jetbrains.python.psi.PyExceptPart;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFromImportStatement;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyIfPart;
import com.jetbrains.python.psi.PyIfStatement;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyImportStatement;
import com.jetbrains.python.psi.PyImportedNameDefiner;
import com.jetbrains.python.psi.PyKeywordArgument;
import com.jetbrains.python.psi.PyQualifiedExpression;
import com.jetbrains.python.psi.PyRecursiveElementVisitor;
import com.jetbrains.python.psi.PyReferenceExpression;
import com.jetbrains.python.psi.PyStarImportElement;
import com.jetbrains.python.psi.PyStatementPart;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.PyTypeAliasStatement;
import com.jetbrains.python.psi.PyUtil;
import com.jetbrains.python.psi.PythonVisitorFilter;
import com.jetbrains.python.psi.StructuredDocString;
import com.jetbrains.python.psi.impl.references.PyReferenceImpl;
import com.jetbrains.python.psi.impl.stubs.PyVersionSpecificStubBaseKt;
import com.jetbrains.python.psi.resolve.ImportedResolveResult;
import com.jetbrains.python.psi.resolve.PyResolveImportUtil;
import com.jetbrains.python.psi.resolve.PyResolveProcessor;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.psi.resolve.RatedResolveResult;
import com.jetbrains.python.psi.resolve.VariantsProcessor;
import com.jetbrains.python.psi.stubs.PyDunderAll;
import com.jetbrains.python.psi.stubs.PyFileStub;
import com.jetbrains.python.psi.types.PyModuleType;
import com.jetbrains.python.psi.types.PyType;
import com.jetbrains.python.psi.types.TypeEvalContext;
import com.jetbrains.python.pyi.PyiUtil;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.io.File;
import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

public class PyFileImpl extends PsiFileBase implements PyFile {
  protected volatile @Nullable PyType myType;

  //private volatile Boolean myAbsoluteImportEnabled;
  private final Map<FutureFeature, Boolean> myFutureFeatures;
  private volatile @Nullable PyDunderAll myDunderAll;
  private volatile boolean myDunderAllCalculated;
  private volatile @Nullable List<String> myLazyModules;
  private volatile boolean myLazyModulesCalculated;
  private volatile @NotNull SoftReference<ExportedNameCache> myExportedNameCache = new SoftReference<>(null);
  private volatile @NotNull SoftReference<TopLevelChildren> myTopLevelChildren = new SoftReference<>(null);
  private final @NotNull PsiModificationTracker myProjectModificationTracker;

  private final class ExportedNameCache {
    private final Set<String> myNameDefinerNegativeCache = new HashSet<>();
    private long myProjectModCount = -1;
    private final long myFileModificationStamp;
    private final Map<String, List<PsiNamedElement>> myNamedElements = Maps.newHashMap();
    private final List<PyImportedNameDefiner> myImportedNameDefiners = new ArrayList<>();

    private ExportedNameCache(long fileModificationStamp) {
      myFileModificationStamp = fileModificationStamp;

      final StubElement<?> stub = getStub();
      LanguageLevel languageLevel = getEffectiveLanguageLevel();
      processDeclarations(PyFileImpl.this, stub, languageLevel, element -> {
        if (element instanceof PsiNamedElement namedElement &&
            !(element instanceof PyKeywordArgument) &&
            !(stub == null && element.getParent() instanceof PyImportElement)) {
          myNamedElements.computeIfAbsent(namedElement.getName(), _ -> new ArrayList<>()).add(namedElement);
        }
        if (element instanceof PyImportedNameDefiner) {
          myImportedNameDefiners.add((PyImportedNameDefiner)element);
        }
        if (element instanceof PyFromImportStatement fromImportStatement) {
          final PyStarImportElement starImportElement = fromImportStatement.getStarImportElement();
          if (starImportElement != null) {
            myImportedNameDefiners.add(starImportElement);
          }
          else {
            Collections.addAll(myImportedNameDefiners, fromImportStatement.getImportElements());
          }
        }
        else if (element instanceof PyImportStatement importStatement) {
          Collections.addAll(myImportedNameDefiners, importStatement.getImportElements());
        }
        return true;
      });
      TypeEvalContext typeEvalContext = TypeEvalContext.codeInsightFallback(getProject());
      for (List<PsiNamedElement> elements : myNamedElements.values()) {
        prioritizeNameRedefinitions(elements, typeEvalContext);
      }

      Collections.reverse(myImportedNameDefiners);
    }

    private static boolean processDeclarations(@NotNull PsiElement element,
                                               @Nullable StubElement<?> stub,
                                               @NotNull LanguageLevel languageLevel,
                                               @NotNull Processor<? super PsiElement> processor) {
      // collectAllChildren descends into an except part on both paths, so there is none to do here. It used to be
      // done here too, which on the AST path, where the walk already descends, processed those children twice.
      for (PsiElement child : collectAllChildren(element, stub, languageLevel)) {
        if (!processor.process(child)) {
          return false;
        }
      }
      return true;
    }

    private @NotNull List<RatedResolveResult> multiResolve(@NotNull String name) {
      synchronized (myNameDefinerNegativeCache) {
        final long projectModCount = myProjectModificationTracker.getModificationCount();
        if (projectModCount != myProjectModCount) {
          myNameDefinerNegativeCache.clear();
          myProjectModCount = projectModCount;
        }
        else {
          if (myNameDefinerNegativeCache.contains(name)) {
            return Collections.emptyList();
          }
        }
      }

      final PyResolveProcessor processor = new PyResolveProcessor(name);
      boolean stopped = false;
      if (myNamedElements.containsKey(name)) {
        for (PsiNamedElement element : myNamedElements.get(name)) {
          if (!processor.execute(element, ResolveState.initial())) {
            stopped = true;
            break;
          }
        }
      }
      if (!stopped) {
        for (PyImportedNameDefiner definer : myImportedNameDefiners) {
          if (!processor.execute(definer, ResolveState.initial())) {
            break;
          }
        }
      }
      final Map<PsiElement, PyImportedNameDefiner> results = processor.getResults();
      if (!results.isEmpty()) {
        final ResolveResultList resultList = new ResolveResultList();
        final TypeEvalContext typeEvalContext = TypeEvalContext.codeInsightFallback(getProject());
        for (Map.Entry<PsiElement, PyImportedNameDefiner> entry : results.entrySet()) {
          final PsiElement element = entry.getKey();
          final PyImportedNameDefiner definer = entry.getValue();
          if (element != null) {
            final int elementRate = PyReferenceImpl.getRate(element, typeEvalContext);
            if (definer != null) {
              resultList.add(new ImportedResolveResult(element, elementRate, definer));
            }
            else {
              resultList.poke(element, elementRate);
            }
          }
        }

        return resultList;
      }
      return Collections.emptyList();
    }

    private void rememberAbsentName(@NotNull String name, long projectModCount) {
      synchronized (myNameDefinerNegativeCache) {
        if (projectModCount == myProjectModCount) {
          myNameDefinerNegativeCache.add(name);
        }
      }
    }

    public long getFileModificationStamp() {
      return myFileModificationStamp;
    }
  }

  protected void prioritizeNameRedefinitions(@NotNull List<PsiNamedElement> definitions, @NotNull TypeEvalContext typeEvalContext) {
    // Group overloads with their respective implementations
    List<List<PsiNamedElement>> grouped = StreamEx.of(definitions)
      .groupRuns((e1, e2) -> PyiUtil.isOverload(e1, typeEvalContext) && e2 instanceof PyFunction)
      .toList();
    definitions.clear();
    StreamEx.ofReversed(grouped)
      .flatCollection(Function.identity())
      .into(definitions);
  }

  public PyFileImpl(FileViewProvider viewProvider) {
    this(viewProvider, PythonLanguage.getInstance());
  }

  public PyFileImpl(FileViewProvider viewProvider, Language language) {
    super(viewProvider, language);
    myFutureFeatures = new HashMap<>();
    myProjectModificationTracker = PsiModificationTracker.getInstance(getProject());
  }

  /**
   * Returns the effective language level of this file, the level that selects the {@code sys.version_info} branches of its stub.
   * It is not {@link #getLanguageLevel()}: a {@code .pyi} file parses with the latest level.
   * The level stays until this file changes, or until a level changes without a PSI change, see
   * {@link PythonLanguageLevelPusher#getLevelModificationTracker()}.
   */
  @ApiStatus.Internal
  public final @NotNull LanguageLevel getEffectiveLanguageLevel() {
    return CachedValuesManager.getCachedValue(this, () ->
      CachedValueProvider.Result.create(PyLanguageFacadeKt.getEffectiveLanguageLevel(this),
                                        this, PythonLanguageLevelPusher.getLevelModificationTracker()));
  }

  @Override
  public @NotNull FileType getFileType() {
    return PythonFileType.INSTANCE;
  }

  @Override
  public String toString() {
    return "PyFile:" + getName();
  }

  @Override
  public PyFunction findTopLevelFunction(@NotNull String name) {
    return findByName(name, getTopLevelFunctions());
  }

  @Override
  public PyClass findTopLevelClass(@NotNull String name) {
    return findByName(name, getTopLevelClasses());
  }

  @Override
  public @Nullable PyTargetExpression findTopLevelAttribute(@NotNull String name) {
    return findByName(name, getTopLevelAttributes());
  }

  @Override
  public @NotNull List<PyTypeAliasStatement> getTypeAliasStatements() {
    return collectChildren(PyTypeAliasStatement.class);
  }

  @Override
  public @Nullable PyTypeAliasStatement findTypeAliasStatement(@NotNull String name) {
    return findByName(name, getTypeAliasStatements());
  }

  private static @Nullable <T extends PsiNamedElement> T findByName(@NotNull String name, @NotNull List<T> namedElements) {
    for (T namedElement : namedElements) {
      if (name.equals(namedElement.getName())) {
        return namedElement;
      }
    }
    return null;
  }

  @Override
  public Icon getIcon(int flags) {
    return PythonFileType.INSTANCE.getIcon();
  }

  @Override
  public void accept(@NotNull PsiElementVisitor visitor) {
    if (isAcceptedFor(visitor.getClass())) {
      if (visitor instanceof PyElementVisitor pyVisitor) {
        pyVisitor.visitPyFile(this);
      }
      else if (visitor instanceof PyAstElementVisitor pyVisitor) {
        pyVisitor.visitPyFile(this);
      }
      else {
        super.accept(visitor);
      }
    }
  }
  //
  //@Override
  //public PsiElement getNavigationElement() {
  //  final PsiElement element = PyiUtil.getOriginalElement(this);
  //  return element != null ? element : super.getNavigationElement();
  //}

  @Override
  public boolean isAcceptedFor(@NotNull Class visitorClass) {
    for (Language lang : getViewProvider().getLanguages()) {
      final List<PythonVisitorFilter> filters = PythonVisitorFilter.INSTANCE.allForLanguage(lang);
      for (PythonVisitorFilter filter : filters) {
        if (!filter.isSupported(visitorClass, this)) {
          return false;
        }
      }
    }
    return true;
  }

  private final Key<Set<PyFile>> PROCESSED_FILES = Key.create("PyFileImpl.processDeclarations.processedFiles");

  @Override
  public boolean processDeclarations(final @NotNull PsiScopeProcessor processor,
                                     @NotNull ResolveState resolveState,
                                     PsiElement lastParent,
                                     @NotNull PsiElement place) {
    final List<String> dunderAll = getDunderAll();
    final List<String> remainingDunderAll = dunderAll == null ? null : new ArrayList<>(dunderAll);
    PsiScopeProcessor wrapper = new DelegatingScopeProcessor(processor) {
      @Override
      public boolean execute(@NotNull PsiElement element, @NotNull ResolveState state) {
        if (!super.execute(element, state)) return false;
        if (remainingDunderAll != null && element instanceof PyElement) {
          remainingDunderAll.remove(((PyElement)element).getName());
        }
        return true;
      }
    };

    Set<PyFile> pyFiles = resolveState.get(PROCESSED_FILES);
    if (pyFiles == null) {
      pyFiles = new HashSet<>();
      resolveState = resolveState.put(PROCESSED_FILES, pyFiles);
    }
    if (pyFiles.contains(this)) return true;
    pyFiles.add(this);
    for (PyClass c : getTopLevelClasses()) {
      if (c == lastParent) continue;
      if (!wrapper.execute(c, resolveState)) return false;
    }
    for (PyFunction f : getTopLevelFunctions()) {
      if (f == lastParent) continue;
      if (!wrapper.execute(f, resolveState)) return false;
    }
    for (PyTargetExpression e : getTopLevelAttributes()) {
      if (e == lastParent) continue;
      if (!wrapper.execute(e, resolveState)) return false;
    }

    for (PyImportElement e : getImportTargets()) {
      if (e == lastParent) continue;
      if (!wrapper.execute(e, resolveState)) return false;
    }

    for (PyFromImportStatement e : getFromImports()) {
      if (e == lastParent) continue;
      if (!e.processDeclarations(wrapper, resolveState, null, this)) return false;
    }

    if (remainingDunderAll != null) {
      for (String s : remainingDunderAll) {
        if (!PyNames.isIdentifier(s)) {
          continue;
        }
        if (!processor.execute(new LightNamedElement(myManager, PythonLanguage.getInstance(), s), resolveState)) return false;
      }
    }
    return true;
  }

  @Override
  public @NotNull List<PyClass> getTopLevelClasses() {
    return collectChildren(PyClass.class);
  }

  @Override
  public @NotNull List<PyFunction> getTopLevelFunctions() {
    return collectChildren(PyFunction.class);
  }

  @Override
  public List<PyTargetExpression> getTopLevelAttributes() {
    return collectChildren(PyTargetExpression.class);
  }

  @Override
  public @Nullable PsiElement findExportedName(final String name) {
    final List<RatedResolveResult> results = multiResolveName(name);
    final List<PsiElement> elements = new ArrayList<>();
    for (RatedResolveResult result : results) {
      final PsiElement element = result.getElement();
      final ImportedResolveResult importedResult = PyUtil.as(result, ImportedResolveResult.class);
      if (importedResult != null) {
        final PyImportedNameDefiner definer = importedResult.getDefiner();
        if (definer != null) {
          elements.add(definer);
        }
      }
      else if (element != null && element.getContainingFile() == this) {
        elements.add(element);
      }
    }
    final PsiElement element = elements.isEmpty() ? null : elements.get(elements.size() - 1);
    if (element != null && !element.isValid()) {
      throw new PsiInvalidElementAccessException(element);
    }
    return element;
  }

  @Override
  public @NotNull List<RatedResolveResult> multiResolveName(final @NotNull String name) {
    return multiResolveName(name, true);
  }

  @Override
  public @NotNull List<RatedResolveResult> multiResolveName(@NotNull String name, boolean exported) {
    final long modCount = myProjectModificationTracker.getModificationCount();
    final RecursionGuard.StackStamp stamp = RecursionManager.markStack();
    final Ref<ExportedNameCache> usedCache = new Ref<>();
    final List<RatedResolveResult> results = RecursionManager.doPreventingRecursion(this, false, () -> {
      final ExportedNameCache cache = getExportedNameCache();
      usedCache.set(cache);
      return cache.multiResolve(name);
    });
    if (results != null && !results.isEmpty()) {
      return results;
    }
    // Keep an empty result in the negative cache only when no recursion guard cut the resolve.
    if (results != null && stamp.mayCacheNow()) {
      usedCache.get().rememberAbsentName(name, modCount);
    }
    final List<String> allNames = getDunderAll();
    if (allNames != null && !name.contains(".") && allNames.contains(name)) {
      final ResolveResultList allFallbackResults = new ResolveResultList();

      PyResolveImportUtil
        .resolveModuleAt(QualifiedName.fromComponents(name), getContainingDirectory(), PyResolveImportUtil.fromFoothold(this))
        .forEach(module -> allFallbackResults.poke(module, RatedResolveResult.RATE_LOW));

      final PsiElement allElement = findExportedName(PyNames.ALL);
      allFallbackResults.poke(allElement, RatedResolveResult.RATE_LOW);

      return allFallbackResults;
    }
    return Collections.emptyList();
  }

  private ExportedNameCache getExportedNameCache() {
    ExportedNameCache cache = myExportedNameCache.get();
    final long fileModificationStamp = getModificationStamp();
    if (cache != null && fileModificationStamp != cache.getFileModificationStamp()) {
      myExportedNameCache.clear();
      cache = null;
    }
    if (cache == null) {
      cache = new ExportedNameCache(fileModificationStamp);
      myExportedNameCache = new SoftReference<>(cache);
    }
    return cache;
  }

  @Override
  public @Nullable PsiElement getElementNamed(final String name) {
    final List<RatedResolveResult> results = multiResolveName(name);
    final List<PsiElement> elements = PyUtil.filterTopPriorityElements(results);
    final PsiElement element = elements.isEmpty() ? null : elements.get(elements.size() - 1);
    if (element != null) {
      if (!element.isValid()) {
        throw new PsiInvalidElementAccessException(element);
      }
      return element;
    }
    return null;
  }

  @Override
  public @NotNull Iterable<PyElement> iterateNames() {
    final List<PyElement> result = new ArrayList<>();
    final VariantsProcessor processor = new VariantsProcessor(this) {
      @Override
      protected void addElement(@NotNull String name, @NotNull PsiElement element) {
        element = PyUtil.turnDirIntoInit(element);
        if (element instanceof PyElement) {
          result.add((PyElement)element);
        }
      }
    };
    processor.setAllowedNames(getDunderAll());
    processDeclarations(processor, ResolveState.initial(), null, this);
    return result;
  }

  @Override
  public @NotNull List<PyImportElement> getImportTargets() {
    final List<PyImportElement> ret = new ArrayList<>();
    final List<PyImportStatement> imports = collectChildren(PyImportStatement.class);
    for (PyImportStatement one : imports) {
      ContainerUtil.addAll(ret, one.getImportElements());
    }
    return ret;
  }

  @Override
  public @NotNull List<PyFromImportStatement> getFromImports() {
    return collectChildren(PyFromImportStatement.class);
  }

  @Override
  public @Nullable List<String> getDunderAll() {
    final PyDunderAll dunderAll = getVersionedDunderAll();
    return dunderAll == null ? null : dunderAll.namesOn(getEffectiveLanguageLevel());
  }

  @ApiStatus.Internal
  @Override
  public @Nullable List<String> getDunderAllOnAllLevels() {
    final PyDunderAll dunderAll = getVersionedDunderAll();
    return dunderAll == null ? null : dunderAll.getNames();
  }

  private @Nullable PyDunderAll getVersionedDunderAll() {
    return withGreenStubOrAst(
      PyFileStub.class,
      stub -> stub.getVersionedDunderAll(),
      ast -> {
        if (!myDunderAllCalculated) {
          myDunderAll = calculateDunderAll();
          myDunderAllCalculated = true;
        }
        return myDunderAll;
      }
    );
  }

  @ApiStatus.Internal
  public @Nullable PyDunderAll calculateDunderAll() {
    final DunderAllBuilder builder = new DunderAllBuilder();
    accept(builder);
    return builder.result();
  }

  @Override
  public @Nullable List<String> getDunderLazyModules() {
    if (!myLazyModulesCalculated) {
      final List<String> lazyModules = PyUtilCore.getDunderLazyModulesNames(this);
      myLazyModules = lazyModules == null ? null : Collections.unmodifiableList(lazyModules);
      myLazyModulesCalculated = true;
    }
    return myLazyModules;
  }

  private static class DunderAllBuilder extends PyRecursiveElementVisitor {
    private static final ImmutableRangeSet<Version> ALL_VERSIONS = ImmutableRangeSet.of(Range.all());

    /** A name of a list of strings, and the versions of the statements that give it. */
    private record Entry(@NotNull String name, @NotNull ImmutableRangeSet<Version> versions) {
    }

    private final @NotNull List<Entry> myResult = new ArrayList<>();
    /** The versions of the statement that the visitor is in. */
    private @NotNull ImmutableRangeSet<Version> myVersions = ALL_VERSIONS;
    private boolean myDynamic = false;
    private boolean myFoundDunderAll = false;

    // hashlib builds __all__ by concatenating multiple lists of strings, and we want to understand this
    private final @NotNull Map<String, List<Entry>> myDunderLike = new HashMap<>();

    @Override
    public void visitPyFile(@NotNull PyFile node) {
      if (node.getText().contains(PyNames.ALL)) {
        super.visitPyFile(node);
      }
    }

    @Override
    public void visitPyIfStatement(@NotNull PyIfStatement node) {
      final List<PyStatementPart> parts = new ArrayList<>();
      parts.add(node.getIfPart());
      Collections.addAll(parts, node.getElifParts());
      ContainerUtil.addIfNotNull(parts, node.getElsePart());
      for (PyStatementPart part : parts) {
        if (part instanceof PyIfPart ifPart && ifPart.getCondition() != null) {
          ifPart.getCondition().accept(this);
        }
        final ImmutableRangeSet<Version> outerVersions = myVersions;
        final RangeSet<Version> partVersions = PyVersionSpecificStubBaseKt.evaluateVersionRangeForIfStatementPart(node, part);
        if (partVersions != null) {
          myVersions = myVersions.intersection(partVersions);
        }
        part.getStatementList().accept(this);
        myVersions = outerVersions;
      }
    }

    @Override
    public void visitPyTargetExpression(@NotNull PyTargetExpression node) {
      if (myDynamic) return;

      if (PyNames.ALL.equals(node.getName())) {
        myFoundDunderAll = true;
        final PyExpression value = node.findAssignedValue();
        if (value instanceof PyBinaryExpression binaryExpression) {
          if (binaryExpression.isOperator("+")) {
            processSubList(getStringListFromValue(binaryExpression.getLeftExpression()));
            processSubList(getStringListFromValue(binaryExpression.getRightExpression()));
          }
          else {
            myDynamic = true;
          }
        }
        else {
          processSubList(getStringListFromValue(value));
        }
      }

      if (!myFoundDunderAll) {
        final List<Entry> entries = getStringListFromValue(node.findAssignedValue());
        if (entries != null) {
          myDunderLike.put(node.getName(), assignDunderLike(myDunderLike.get(node.getName()), entries));
        }
      }
    }

    /**
     * Returns the entries of a list after an assignment of {@code entries} to it.
     * The assignment replaces the earlier entries only on the versions of the assignment.
     * So the assignments in the branches of a version check keep the entries of each branch.
     */
    private @NotNull List<Entry> assignDunderLike(@Nullable List<Entry> earlierEntries, @NotNull List<Entry> entries) {
      final List<Entry> result = new ArrayList<>();
      if (earlierEntries != null) {
        for (Entry entry : earlierEntries) {
          final ImmutableRangeSet<Version> versions = entry.versions().difference(myVersions);
          if (!versions.isEmpty()) {
            result.add(new Entry(entry.name(), versions));
          }
        }
      }
      for (Entry entry : entries) {
        result.add(new Entry(entry.name(), entry.versions().intersection(myVersions)));
      }
      return result;
    }

    @Override
    public void visitPyAugAssignmentStatement(@NotNull PyAugAssignmentStatement node) {
      if (myDynamic || !myFoundDunderAll) return;

      if (PyNames.ALL.equals(node.getTarget().getName())) {
        processSubList(getStringListFromValue(node.getValue()));
      }
    }

    @Override
    public void visitPyCallExpression(@NotNull PyCallExpression node) {
      if (myDynamic || !myFoundDunderAll) return;

      final PyExpression callee = node.getCallee();
      if (callee instanceof PyQualifiedExpression) {
        final PyExpression qualifier = ((PyQualifiedExpression)callee).getQualifier();
        if (qualifier != null && PyNames.ALL.equals(qualifier.getText())) {
          final String calleeName = callee.getName();
          if (PyNames.APPEND.equals(calleeName)) {
            final PyStringLiteralExpression argument = node.getArgument(0, PyStringLiteralExpression.class);
            if (argument != null) {
              myResult.add(new Entry(argument.getStringValue(), myVersions));
              return;
            }
          }
          else if (PyNames.EXTEND.equals(calleeName)) {
            final PyExpression argument = node.getArgument(0, PyExpression.class);
            processSubList(getStringListFromValue(argument));
            return;
          }

          myDynamic = true;
        }
      }
    }

    @Override
    public void visitPyClass(@NotNull PyClass node) {
    }

    @Nullable
    PyDunderAll result() {
      if (myDynamic || !myFoundDunderAll) return null;
      final List<String> names = new ArrayList<>(myResult.size());
      final Map<Integer, RangeSet<Version>> gatedVersions = new LinkedHashMap<>();
      for (Entry entry : myResult) {
        if (!entry.versions().encloses(Range.all())) {
          gatedVersions.put(names.size(), entry.versions());
        }
        names.add(entry.name());
      }
      return new PyDunderAll(Collections.unmodifiableList(names), Collections.unmodifiableMap(gatedVersions));
    }

    private void processSubList(@Nullable List<Entry> entries) {
      if (entries == null) {
        myDynamic = true;
      }
      else {
        for (Entry entry : entries) {
          myResult.add(new Entry(entry.name(), entry.versions().intersection(myVersions)));
        }
      }
    }

    private @Nullable List<Entry> getStringListFromValue(@Nullable PyExpression expression) {
      if (expression instanceof PyReferenceExpression && !((PyReferenceExpression)expression).isQualified()) {
        return myDunderLike.get(((PyReferenceExpression)expression).getReferencedName());
      }
      final List<String> names = PyUtil.strListValue(expression);
      return names == null ? null : ContainerUtil.map(names, name -> new Entry(name, ALL_VERSIONS));
    }
  }

  @Override
  public boolean hasImportFromFuture(FutureFeature feature) {
    return withGreenStubOrAst(
      PyFileStub.class,
      stub -> stub.getFutureFeatures().get(feature.ordinal()),
      ast -> {
        Boolean enabled = myFutureFeatures.get(feature);
        if (enabled == null) {
          enabled = calculateImportFromFuture(feature);
          myFutureFeatures.put(feature, enabled);
          // NOTE: ^^^ not synchronized. if two threads will try to modify this, both can only be expected to set the same value.
        }
        return enabled;
      }
    );
  }

  @Override
  public String getDeprecationMessage() {
    return withGreenStubOrAst(
      PyFileStub.class,
      stub -> stub.getDeprecationMessage(),
      ast -> extractDeprecationMessage()
    );
  }

  public String extractDeprecationMessage() {
    if (canHaveDeprecationMessage(getText())) {
      return PyFunction.extractDeprecationMessage(getStatements());
    }
    else {
      return null;
    }
  }

  private static boolean canHaveDeprecationMessage(String text) {
    return text.contains(PyNames.DEPRECATION_WARNING) || text.contains(PyNames.PENDING_DEPRECATION_WARNING);
  }

  public boolean calculateImportFromFuture(FutureFeature feature) {
    return PyPsiUtilsCore.hasImportFromFuture(getNode(), feature);
  }

  @Override
  public @Nullable PyType getType(@NotNull TypeEvalContext context, @NotNull TypeEvalContext.Key key) {
    if (myType == null) myType = new PyModuleType(this);
    return myType;
  }

  @Override
  public @Nullable StructuredDocString getStructuredDocString() {
    return DocStringUtil.getStructuredDocString(this);
  }

  @Override
  public void clearCaches() {
    super.clearCaches();
    ControlFlowCache.clear(this);
    myDunderAllCalculated = false;
    myLazyModulesCalculated = false;
    myFutureFeatures.clear(); // probably no need to synchronize
    myExportedNameCache.clear();
    myTopLevelChildren.clear();
  }

  @Override
  public void delete() throws IncorrectOperationException {
    String path = getVirtualFile().getPath();
    super.delete();
    PyUtil.deletePycFiles(path);
  }

  @Override
  public PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    String path = getVirtualFile().getPath();
    final PsiElement newElement = super.setName(name);
    PyUtil.deletePycFiles(path);
    return newElement;
  }

  @Override
  public ItemPresentation getPresentation() {
    return new ItemPresentation() {
      @Override
      public String getPresentableText() {
        return getModuleName(PyFileImpl.this);
      }

      @Override
      public String getLocationString() {
        final String name = getLocationName();
        return name != null ? "(" + name + ")" : null;
      }

      @Override
      public Icon getIcon(final boolean open) {
        if (PyUtil.isPackage(PyFileImpl.this)) {
          return AllIcons.Nodes.Package;
        }
        return PyFileImpl.this.getIcon(0);
      }

      private static @NotNull String getModuleName(@NotNull PyFile file) {
        if (PyUtil.isPackage(file)) {
          final PsiDirectory dir = file.getContainingDirectory();
          if (dir != null) {
            return dir.getName();
          }
        }
        return FileUtilRt.getNameWithoutExtension(file.getName());
      }

      private @Nullable String getLocationName() {
        final QualifiedName name = QualifiedNameFinder.findShortestImportableQName(PyFileImpl.this);
        if (name != null) {
          final QualifiedName prefix = name.removeTail(1);
          if (prefix.getComponentCount() > 0) {
            return prefix.toString();
          }
        }
        final String relativePath = getRelativeContainerPath();
        if (relativePath != null) {
          return relativePath;
        }
        final PsiDirectory psiDirectory = getParent();
        if (psiDirectory != null) {
          return psiDirectory.getVirtualFile().getPresentableUrl();
        }
        return null;
      }

      private @Nullable String getRelativeContainerPath() {
        final PsiDirectory psiDirectory = getParent();
        if (psiDirectory != null) {
          final VirtualFile virtualFile = getVirtualFile();
          if (virtualFile != null) {
            final VirtualFile root = ProjectFileIndex.getInstance(getProject()).getContentRootForFile(virtualFile);
            if (root != null) {
              final VirtualFile parent = virtualFile.getParent();
              final VirtualFile rootParent = root.getParent();
              if (rootParent != null && parent != null) {
                return VfsUtilCore.getRelativePath(parent, rootParent, File.separatorChar);
              }
            }
          }
        }
        return null;
      }
    };
  }

  /** The types that the callers of {@link #collectChildren} ask for. */
  private static final List<Class<? extends PyElement>> TOP_LEVEL_CHILD_TYPES =
    List.of(PyClass.class, PyFunction.class, PyTargetExpression.class,
            PyImportStatement.class, PyFromImportStatement.class, PyTypeAliasStatement.class);

  /**
   * The top-level children of this file, grouped by {@link #TOP_LEVEL_CHILD_TYPES}.
   * <p>
   * One walk fills every group, over the stub of the file or over its AST, whichever
   * {@link #collectAllChildren} finds. The same walk serves {@link ExportedNameCache}.
   */
  private static final class TopLevelChildren {
    private final long myModificationStamp;
    private final @NotNull LanguageLevel myLanguageLevel;
    private final Map<Class<? extends PyElement>, List<PyElement>> myByType;

    private TopLevelChildren(@NotNull PyFileImpl file,
                             @Nullable StubElement<?> stub,
                             long modificationStamp,
                             @NotNull LanguageLevel languageLevel) {
      myModificationStamp = modificationStamp;
      myLanguageLevel = languageLevel;
      final Map<Class<? extends PyElement>, List<PyElement>> byType = new HashMap<>();
      for (Class<? extends PyElement> type : TOP_LEVEL_CHILD_TYPES) {
        byType.put(type, new ArrayList<>());
      }
      for (PsiElement child : collectAllChildren(file, stub, languageLevel)) {
        for (Class<? extends PyElement> type : TOP_LEVEL_CHILD_TYPES) {
          if (type.isInstance(child)) {
            byType.get(type).add((PyElement)child);
          }
        }
      }
      byType.replaceAll((_, children) -> List.copyOf(children));
      myByType = byType;
    }

    private boolean isValidFor(long modificationStamp, @NotNull LanguageLevel languageLevel) {
      return myModificationStamp == modificationStamp && myLanguageLevel == languageLevel;
    }

    private <T extends PyElement> @NotNull List<T> get(@NotNull Class<T> type) {
      //noinspection unchecked
      return (List<T>)myByType.get(type);
    }
  }

  private @NotNull TopLevelChildren getTopLevelChildren() {
    TopLevelChildren cache = myTopLevelChildren.get();
    final long modificationStamp = getModificationStamp();
    // The modification stamp misses a level that changes without a PSI change
    final LanguageLevel languageLevel = getEffectiveLanguageLevel();
    if (cache != null && !cache.isValidFor(modificationStamp, languageLevel)) {
      myTopLevelChildren.clear();
      cache = null;
    }
    if (cache == null) {
      cache = new TopLevelChildren(this, getGreenStub(), modificationStamp, languageLevel);
      myTopLevelChildren = new SoftReference<>(cache);
    }
    return cache;
  }

  /** The top-level children of this file of {@code type}, which {@link #TOP_LEVEL_CHILD_TYPES} must contain. */
  private @NotNull <T extends PyElement> List<T> collectChildren(Class<T> type) {
    return getTopLevelChildren().get(type);
  }

  /**
   * Adds the children of {@code stub} that {@code languageLevel} keeps, and the children of an except part among them.
   * An except part is the only part of a compound statement with a stub of its own, so it is the only one that nests:
   * the stub of a file holds the children of an {@code if} or a {@code try} body directly, but not those of an
   * {@code except} clause. The walk over the AST descends into it, so without this the two answer differently.
   */
  private static void collectStubChildren(@NotNull StubElement<?> stub,
                                          @NotNull LanguageLevel languageLevel,
                                          @NotNull List<PsiElement> result) {
    for (StubElement<?> child : PyVersionSpecificStubBaseKt.getChildrenStubs(stub, languageLevel)) {
      result.add(child.getPsi());
      if (child.getPsi() instanceof PyExceptPart) {
        collectStubChildren(child, languageLevel, result);
      }
    }
  }

  private static @NotNull List<PsiElement> collectAllChildren(@NotNull PsiElement element,
                                                              @Nullable StubElement<?> stub,
                                                              @NotNull LanguageLevel languageLevel) {
    List<PsiElement> result = new ArrayList<>();
    if (stub != null) {
      collectStubChildren(stub, languageLevel, result);
    }
    else {
      element.acceptChildren(new PyTypeCheckedTopLevelElementVisitor(languageLevel) {
        @Override
        protected void checkAddElement(PsiElement node) {
          result.add(node);
        }
      });
    }
    return result;
  }
}
