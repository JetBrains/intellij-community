// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source;

import com.intellij.extapi.psi.StubBasedPsiElementBase;
import com.intellij.ide.util.PsiNavigationSupport;
import com.intellij.lang.ASTFactory;
import com.intellij.lang.ASTNode;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.ParserDefinition;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Queryable;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWithId;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiConsistencyAssertions;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiLock;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiReference;
import com.intellij.psi.ResolveState;
import com.intellij.psi.impl.BlockSupportImpl;
import com.intellij.psi.impl.CheckUtil;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.ElementBase;
import com.intellij.psi.impl.FreeThreadedFileViewProvider;
import com.intellij.psi.impl.PsiDocumentManagerEx;
import com.intellij.psi.impl.PsiFileEx;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.ResolveScopeManager;
import com.intellij.psi.impl.SharedPsiElementImplUtil;
import com.intellij.psi.impl.file.PsiFileImplUtil;
import com.intellij.psi.impl.file.impl.EagerViewProviderRevalidation;
import com.intellij.psi.impl.file.impl.FileManagerEx;
import com.intellij.psi.impl.file.impl.FileManagerImpl;
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil;
import com.intellij.psi.impl.source.resolve.FileContextUtil;
import com.intellij.psi.impl.source.tree.AstSpine;
import com.intellij.psi.impl.source.tree.ChangeUtil;
import com.intellij.psi.impl.source.tree.CompositeElement;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.SharedImplUtil;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField;
import com.intellij.psi.impl.source.tree.mvcc.VersionedPayloadMap;
import com.intellij.psi.impl.source.tree.mvcc.VersionedPsiConsistencyException;
import com.intellij.psi.impl.source.tree.mvcc.VersionedPsiReference;
import com.intellij.psi.scope.PsiScopeProcessor;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiElementProcessor;
import com.intellij.psi.search.SearchScope;
import com.intellij.psi.stubs.LanguageStubDescriptor;
import com.intellij.psi.stubs.ObjectStubTree;
import com.intellij.psi.stubs.PsiFileStub;
import com.intellij.psi.stubs.PsiFileStubImpl;
import com.intellij.psi.stubs.StubBase;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.stubs.StubElementRegistryService;
import com.intellij.psi.stubs.StubRecoveryExtraStep;
import com.intellij.psi.stubs.StubRecoveryService;
import com.intellij.psi.stubs.StubTree;
import com.intellij.psi.stubs.StubTreeBuilder;
import com.intellij.psi.stubs.StubTreeLoader;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.IFileElementType;
import com.intellij.psi.tree.ILazyParseableElementType;
import com.intellij.psi.tree.IStubFileElementType;
import com.intellij.psi.tree.TokenSet;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.reference.SoftReference;
import com.intellij.testFramework.ReadOnlyLightVirtualFile;
import com.intellij.util.ArrayUtil;
import com.intellij.util.AstLoadingFilter;
import com.intellij.util.CharTable;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.PatchedWeakReference;
import com.intellij.util.containers.VarHandleWrapper;
import com.intellij.util.indexing.IndexingDataKeys;
import com.intellij.util.text.CharArrayUtil;
import com.intellij.util.text.CharSequenceSubSequence;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.intellij.psi.stubs.StubRecoveryService.logStubInconsistency;
import static com.intellij.util.ObjectUtils.tryCast;

public abstract class PsiFileImpl extends ElementBase implements PsiFileEx, PsiFileWithStubSupport, Queryable, Cloneable {
  private static final CharTable NON_INTERNING_CHAR_TABLE = new CharTable() {
    @Override
    public @NotNull CharSequence intern(@NotNull CharSequence text) {
      return text;
    }

    @Override
    public @NotNull CharSequence intern(@NotNull CharSequence baseText, int startOffset, int endOffset) {
      return new CharSequenceSubSequence(baseText, startOffset, endOffset);
    }
  };
  private static final Logger LOG = Logger.getInstance(PsiFileImpl.class);
  private static final VarHandleWrapper TREES = VarHandleWrapper.getFactory().create(PsiFileImpl.class, "myTrees", Object.class);
  static final @NonNls String STUB_PSI_MISMATCH = "stub-psi mismatch";

  private IElementType myElementType;
  protected IElementType myContentElementType;
  private long myModificationStamp;

  protected PsiFile myOriginalFile;
  private final AbstractFileViewProvider myViewProvider;
  /**
   * @see com.intellij.psi.impl.source.tree.TreeElement#creationVersion
   */
  private long myCreationVersion = InternalPsiVersioning.getCurrentPsiVersion(); // not final because cloneImpl resets it
  /**
   * The {@link FileTrees}, as {@link PsiVersionedField} content.
   */
  @SuppressWarnings("unused") // accessed through TREES
  private volatile Object myTrees;
  // We are attempting to avoid the logic with resurrection of PsiFiles in versioned environment.
  // For this reason, invalidation of psi files in versioned env is tracked without the involvement of `myPossiblyInvalidated`
  // because `myPossiblyInvalidated` can change from `true` to `false`.
  // With EagerViewProviderRevalidation, only the final invalidation sets this reference, and it never goes back.
  // So isValid reads it with no lock and no IO, and a frozen PSI version sees the value of its own version.
  private final VersionedPsiReference<Object> versionedInvalidationTrace = new VersionedPsiReference<>();
  private volatile boolean myPossiblyInvalidated;
  protected final PsiManagerEx myManager;
  public static final Key<Boolean> BUILDING_STUB = new Key<>("Don't use stubs mark!");
  private static final Key<String> TREE_LOAD_INFO = Key.create("TREE_LOAD_INFO");
  private final PsiLock myPsiLock;
  private volatile boolean myLoadingAst;

  protected PsiFileImpl(@NotNull IElementType elementType, IElementType contentElementType, @NotNull FileViewProvider provider) {
    this(provider);
    init(elementType, contentElementType);
  }

  protected PsiFileImpl(@NotNull FileViewProvider provider ) {
    myManager = (PsiManagerEx)provider.getManager();
    myViewProvider = (AbstractFileViewProvider)provider;
    PsiVersionedField.set(TREES, this, myCreationVersion, FileTrees.noStub(null, this, provider));
    myPsiLock = myViewProvider.getFilePsiLock();
  }

  public void setContentElementType(@NotNull IElementType contentElementType) {
    LOG.assertTrue(contentElementType instanceof ILazyParseableElementType, contentElementType);
    myContentElementType = contentElementType;
  }

  public IElementType getContentElementType() {
    return myContentElementType;
  }

  private @NotNull FileTrees getTrees() {
    return PsiVersionedField.getRequired(myTrees, this, myCreationVersion);
  }

  private @NotNull FileTrees getTrees(long psiVersion) {
    return PsiVersionedField.getRequired(myTrees, this, myCreationVersion, psiVersion);
  }

  protected void init(@NotNull IElementType elementType, @NotNull IElementType contentElementType) {
    myElementType = elementType;
    setContentElementType(contentElementType);
  }

  public TreeElement createContentLeafElement(CharSequence leafText) {
    if (myContentElementType instanceof ILazyParseableElementType) {
      return ASTFactory.lazy((ILazyParseableElementType)myContentElementType, leafText);
    }
    return ASTFactory.leaf(myContentElementType, leafText);
  }

  @Override
  public boolean isDirectory() {
    return false;
  }

  public @Nullable FileElement getTreeElement() {
    FileElement node = derefTreeElement();
    if (node != null) {
      node.assertPsiIdentity(this);
      return node;
    }

    if (!getViewProvider().correspondsToRealFile()) {
      return loadTreeElement();
    }

    return null;
  }

  /**
   * Does the same as {@link #getTreeElement()} for {@code trees}, but without {@link FileElement#assertPsiIdentity},
   * because the green stub lookup of each PSI element calls this method.
   */
  @Nullable FileElement getTreeElement(@NotNull FileTrees trees) {
    FileElement node = trees.derefTreeElement();
    if (node != null) {
      return node;
    }

    if (!getViewProvider().correspondsToRealFile()) {
      return getTreeElement();
    }

    return null;
  }

  FileElement derefTreeElement() {
    return getTrees().derefTreeElement();
  }

  @Override
  public VirtualFile getVirtualFile() {
    VirtualFile indexingFile = IndexingDataKeys.VIRTUAL_FILE.get(this);
    if (indexingFile != null) return indexingFile;
    return getViewProvider().supportsSendingPsiEvents() ? getViewProvider().getVirtualFile() : null;
  }

  @Override
  public boolean processChildren(@NotNull PsiElementProcessor<? super PsiFileSystemItem> processor) {
    return true;
  }

  @Override
  public boolean isValid() {
    if (myManager.getProject().isDisposed()) {
      // normally FileManager.dispose would call markInvalidated
      // but there's temporary disposed project in tests, which doesn't actually dispose its components :(
      return false;
    }
    if (EagerViewProviderRevalidation.isEnabled()) {
      return isValidPure();
    }
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      // todo: rework after lazy validation happens in a dumb task: IJPL-250756
      return true;
      // in versioned environment, we would like to not touch VFS, so we don't evalute the validity of virtual file.
      // We do not allow resurrection of PsiFiles (this is a questionable logic, and we try to not rely on it),
      // so resurrection is not invoked.
      // Instead, we track invalidation in a versioned reference.
      // So once a file is invalidated, it cannot become valid anymore.
      //Object trace = versionedInvalidationTrace.get();
      //return trace == null;
    }

    if (!myViewProvider.getVirtualFile().isValid()) {
      // PSI listeners receive VFS deletion events and do markInvalidated
      // but some VFS listeners receive the same events before that and ask PsiFile.isValid
      return false;
    }

    if (!myPossiblyInvalidated) return true;

    // synchronized by read-write action
    if (((FileManagerEx)myManager.getFileManager()).evaluateValidity(this)) {
      myPossiblyInvalidated = false;
      PsiInvalidElementAccessException.setInvalidationTrace(this, null);
      return true;
    }
    return false;
  }

  private boolean isValidPure() {
    if (versionedInvalidationTrace.get() != null) {
      return false;
    }
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      // a frozen PSI version does not touch the VFS
      return true;
    } else {
      return myViewProvider.getVirtualFile().isValid();
    }
  }

  @Override
  public final void markInvalidated() {
    myPossiblyInvalidated = true;
    Object invalidation = DebugUtil.onInvalidated(this);
    versionedInvalidationTrace.set(invalidation == null ? new Throwable("unknown reason") : invalidation);
  }

  @Override
  public boolean isContentsLoaded() {
    return derefTreeElement() != null;
  }

  protected void assertReadAccessAllowed() {
    VirtualFile virtualFile = myViewProvider.getVirtualFile();
    if (virtualFile instanceof ReadOnlyLightVirtualFile) return;
    InternalPsiVersioning.assertReadAccessOrVersionedEnvironment();
  }

  /**
   * Does the check of {@link #assertReadAccessAllowed()} and {@link InternalPsiVersioning#isInsideVersioningButNotLocks()}
   * with one check of the lock state.
   *
   * @return {@code true} if the current computation runs in a versioned environment without locks
   */
  private boolean isInsideVersioningElseAssertReadAccess() {
    if (myViewProvider.getVirtualFile() instanceof ReadOnlyLightVirtualFile) {
      return InternalPsiVersioning.isInsideVersioningButNotLocks();
    }
    return InternalPsiVersioning.isInsideVersioningElseSoftAssertReadAccess();
  }

  private @NotNull FileElement loadTreeElement() {
    assertReadAccessAllowed();

    if (myPossiblyInvalidated) {
      PsiUtilCore.ensureValid(this); // for invalidation trace diagnostics
    }

    FileViewProvider viewProvider = getViewProvider();
    if (viewProvider.correspondsToRealFile()) {
      VirtualFile vFile = viewProvider.getVirtualFile();
      AstLoadingFilter.assertTreeLoadingAllowed(vFile);
      if (myManager.isAssertOnFileLoading(vFile)) {
        reportProhibitedAstAccess(vFile);
      }
    }

    try (AccessToken ignored = myPsiLock.lock()) {
      FileElement treeElement = derefTreeElement();
      if (treeElement != null) {
        if (InternalPsiVersioning.isVersionedSyntaxTreeEnabled() && viewProvider.correspondsToRealFile() && !treeElement.isVersioned()) {
          VersionedPsiConsistencyException exception = new VersionedPsiConsistencyException.ViewProvider("Illegal state: attempted to attach a versioned=" + treeElement.isVersioned() + " tree to a physical=" + viewProvider.correspondsToRealFile() + " file.");
          LOG.error(exception);
        }
        return treeElement;
      }

      // A stamp mismatch means the content changed after the stub was attached and no reparse cleared the stub,
      // for example because the GC collected the document that carried the pending change.
      // The mismatch alone does not prove staleness: a commit with no PSI change also moves the stamp,
      // and the stub stays valid (see ChangedPsiRangeUtil.getChangedPsiRange).
      // A drop on the mismatch alone would therefore discard a valid stub and its cached PSI.
      // The stub records structure, not text, so the only reliable staleness test is the
      // reconciliation inside withAst. Run it first; the catch below classifies a failure.
      boolean stubMayBeStale = !InternalPsiVersioning.isInsideVersioningButNotLocks() &&
                               getTrees().isStubStale(viewProvider.getModificationStamp());

      boolean shouldNodeBeVersioned = shouldNodeBeVersioned(viewProvider);

      treeElement = InternalPsiVersioning.inVersionedEnvironment(shouldNodeBeVersioned, () -> {
        if (shouldNodeBeVersioned) {
          FileElement fileElement = InternalPsiVersioning.runModificationOfVersionedPsi(() -> createFileElement(viewProvider.getContents()));
          return fileElement;
        } else {
          return createFileElement(viewProvider.getContents());
        }
      });
      treeElement.setPsi(this);
      treeElement.putUserData(TREE_LOAD_INFO, "length=" + treeElement.getTextLength() +
                                              ", stamp=" + viewProvider.getModificationStamp() +
                                              ", versionedEnv=" + InternalPsiVersioning.isInsideVersioningButNotLocks() +
                                              ", forkedTimeline=" + InternalPsiVersioning.isInForkedTimeline());

      myLoadingAst = true;
      try {
        try {
          updateTrees(getTrees().withAst(createTreeElementPointer(treeElement)));
        }
        catch (StubTreeLoader.StubTreeAndIndexUnmatchCoarseException e) {
          if (!stubMayBeStale) throw e;
          // A failure under a mismatched stamp proves that the stub was a stale cache, not an index fault.
          // The failure path has already dropped the stub (see FileTrees.syncPsiWithStub),
          // so the retry attaches the AST with nothing to reconcile, and no report is filed.
          // A failure under an equal stamp is rethrown above and becomes the 'PSI and index do not match' report.
          LOG.info("dropped a stale stub for " + viewProvider.getVirtualFile());
          updateTrees(getTrees().withAst(createTreeElementPointer(treeElement)));
        }
      }
      finally {
        myLoadingAst = false;
      }
      treeElement.assertPsiIdentity(this);

      if (LOG.isDebugEnabled() && viewProvider.correspondsToRealFile()) {
        LOG.debug("Loaded text for file " + viewProvider.getVirtualFile().getPresentableUrl());
      }

      return treeElement;
    }
    catch (StubTreeLoader.StubTreeAndIndexUnmatchCoarseException e) {
      throw e.createCompleteException();
    }
  }

  /**
   * Returns the state of the file content at the time when {@link #loadTreeElement} created {@code tree}, for diagnostics only.
   * Returns {@code null} when the tree has another origin, for example a clone.
   */
  @ApiStatus.Internal
  public static @Nullable @NonNls String getTreeLoadInfo(@NotNull ASTNode tree) {
    return tree.getUserData(TREE_LOAD_INFO);
  }

  /**
   * Reports unexpected AST loading in tests.<p></p>
   *
   * AST loading is expensive and should be avoided for files that aren't already opened in the editor.
   * Resolving references during editor highlighting should be done via stubs (see {@link com.intellij.extapi.psi.StubBasedPsiElementBase})
   * or other indices, otherwise highlighting can become quite slow and memory-hungry due to parsing a lot of
   * other files and building their ASTs.<p></p>
   *
   * To help prevent this performance issue, there's a mode in tests when AST loading for non-opened files is prohibited.
   * To fix it, find in the stack trace where an AST-requiring API is called and consider using stubs or other indices instead.
   * In a rare case when loading AST is actually OK (e.g. during reference search for "unused symbol" highlighting),
   * you can switch off this check, e.g. via {@link com.intellij.testFramework.fixtures.CodeInsightTestFixture#allowTreeAccessForFile}.
   * <p></p>
   *
   * Note that this failure can be nondeterministic due to garbage collector which might or might not have collected previously loaded AST.
   * To make debugging simpler in this case, you can increase the chance of failure by starting the test with a smaller Xmx.
   */
  private static void reportProhibitedAstAccess(VirtualFile vFile) {
    LOG.error("Access to tree elements not allowed for '" + vFile.getPresentableUrl() + "'.\n" +
              "Try using stub-based PSI API to avoid expensive AST loading for files that aren't already opened in the editor.\n" +
              "Consult this method's javadoc for more details.");
  }

  @Override
  public @NotNull StubbedSpine getStubbedSpine() {
    return withGreenStubTreeOrAst(
      stubTree -> stubTree.getSpine(),
      ast -> {
        AstSpine astSpine = ast.getStubbedSpine();
        if (!getTrees().useSpineRefs()) {
          // check before the lock, so that a forked timeline does not wait for a commit of the main timeline
          FileTrees.assertSpineRefsAllowed();
          try (AccessToken ignored = myPsiLock.lock()) {
            updateTrees(getTrees().switchToSpineRefs(FileTrees.getAllSpinePsi(astSpine)));
          }
        }
        return astSpine;
      }
    );
  }

  /**
   * @deprecated use {@link #getStubDescriptor()} instead
   */
  @Deprecated
  public @Nullable IStubFileElementType<?> getElementTypeForStubBuilder() {
    ParserDefinition definition = LanguageParserDefinitions.INSTANCE.forLanguage(getLanguage());
    IFileElementType type = definition == null ? null : definition.getFileNodeType();
    return type instanceof IStubFileElementType ? (IStubFileElementType<?>)type : null;
  }

  public @Nullable LanguageStubDescriptor getStubDescriptor() {
    return StubElementRegistryService.getInstance().getStubDescriptor(getLanguage());
  }

  protected @NotNull FileElement createFileElement(CharSequence docText) {
    FileElement treeElement;
    TreeElement contentLeaf = createContentLeafElement(docText);

    if (contentLeaf instanceof FileElement) {
      treeElement = (FileElement)contentLeaf;
      if (isIndexingFileCopy()) {
        treeElement.setCharTable(NON_INTERNING_CHAR_TABLE);
      }
    }
    else {
      CompositeElement xxx = ASTFactory.composite(myElementType);
      assert xxx instanceof FileElement : "BUMM";
      treeElement = (FileElement)xxx;
      treeElement.rawAddChildrenWithoutNotifications(contentLeaf);
    }

    return treeElement;
  }

  @Override
  public void clearCaches() {
    myModificationStamp++;
  }

  @Override
  public String getText() {
    ASTNode tree = derefTreeElement();
    if (!isValid()) {
      ProgressManager.checkCanceled();

      // even invalid PSI can calculate its text by concatenating its children
      if (tree != null) {
        return tree.getText();
      }

      throw new PsiInvalidElementAccessException(this);
    }
    String string = getViewProvider().getContents().toString();
    if (tree != null && string.length() != tree.getTextLength()) {
      PsiConsistencyAssertions.assertNoFileTextMismatch(this, tree, string);
    }
    return string;
  }

  @Override
  public int getTextLength() {
    ASTNode tree = derefTreeElement();
    if (tree != null) return tree.getTextLength();

    PsiUtilCore.ensureValid(this);
    return getViewProvider().getContents().length();
  }

  @Override
  public TextRange getTextRange() {
    return new TextRange(0, getTextLength());
  }

  @Override
  public PsiElement getNextSibling() {
    return SharedPsiElementImplUtil.getNextSibling(this);
  }

  @Override
  public PsiElement getPrevSibling() {
    return SharedPsiElementImplUtil.getPrevSibling(this);
  }

  @Override
  public long getModificationStamp() {
    PsiElement context = getContext();
    PsiFile contextFile = context == null || !context.isValid() ? null : context.getContainingFile();
    long contextStamp = contextFile == null ? 0 : contextFile.getModificationStamp();
    return myModificationStamp + contextStamp;
  }

  @Override
  public void subtreeChanged() {
    FileElement tree = getTreeElement();
    if (tree != null) {
      tree.clearCaches();
    }

    FileTrees trees = getTrees();
    if (InternalPsiVersioning.isInForkedTimeline()) {
      if (trees.derefStub() != null) {
        throw new IllegalStateException("In forked timeline, a file should not have a stub tree");
      }
      if (trees.useSpineRefs()) {
        throw new IllegalStateException("In forked timeline, spine refs should be already cleared");
      }
    } else {
      try (AccessToken ignored = myPsiLock.lock()) {
        if (getTrees().useSpineRefs()) {
          LOG.error("Somebody has requested stubbed spine during PSI operations; not only is this expensive, but will also cause stub PSI invalidation");
        }
        updateTrees(getTrees().clearStub("subtreeChanged"));
      }
    }
    clearCaches();
    getViewProvider().rootChanged(this);
  }

  @Override
  @SuppressWarnings("CloneDoesntCallSuperClone")
  protected PsiFileImpl clone() {
    FileViewProvider viewProvider = getViewProvider();
    FileViewProvider providerCopy = viewProvider.clone();
    Language language = getLanguage();
    if (providerCopy == null) {
      throw new AssertionError("Unable to clone the view provider: " + viewProvider + "; " + language);
    }
    PsiFileImpl clone = BlockSupportImpl.getFileCopy(this, providerCopy);
    copyCopyableDataTo(clone);
    // The clone gets the tree of this file, so a builder in the clone must see the depth mark of this file.
    if (BlockSupportImpl.isTooDeep(this)) {
      clone.putUserData(BlockSupportImpl.TREE_DEPTH_LIMIT_EXCEEDED, Boolean.TRUE);
    }

    if (getTreeElement() != null) {
      // this is basically always collapsed environment, as by contract `providerCopy` is not physical
      // alternatively, for a non-physical view provider, we could have a persistent tree
      boolean runInVersionedEnv = providerCopy.correspondsToRealFile() || InternalPsiVersioning.isVersionedComputation();
      FileElement treeClone = InternalPsiVersioning.inVersionedEnvironment(runInVersionedEnv, () -> (FileElement)calcTreeElement().clone());
      // not set by provider in clone
      clone.setTreeElementPointer(treeClone); // should not use setTreeElement here because cloned file still have VirtualFile (SCR17963)
      treeClone.setPsi(clone);
    }
    else {
      clone.setTreeElementPointer(null);
    }

    if (viewProvider.supportsSendingPsiEvents()) {
      clone.myOriginalFile = this;
    }
    else if (myOriginalFile != null) {
      clone.myOriginalFile = myOriginalFile;
    }

    FileManagerImpl.clearPsiCaches(providerCopy);

    return clone;
  }

  @Override
  public @NotNull String getName() {
    return getViewProvider().getVirtualFile().getName();
  }

  @Override
  public PsiElement setName(@NotNull String name) throws IncorrectOperationException {
    checkSetName(name);
    return PsiFileImplUtil.setName(this, name);
  }

  @Override
  public void checkSetName(String name) {
    if (!getViewProvider().supportsSendingPsiEvents()) return;
    PsiFileImplUtil.checkSetName(this, name);
  }

  @Override
  public boolean isWritable() {
    return getViewProvider().getVirtualFile().isWritable();
  }

  @Override
  public PsiDirectory getParent() {
    return getContainingDirectory();
  }

  @Override
  public @Nullable PsiDirectory getContainingDirectory() {
    if (InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return null;
    }
    VirtualFile file = getViewProvider().getVirtualFile();
    VirtualFile parentFile = file.getParent();
    if (parentFile == null) return null;
    if (!parentFile.isValid()) {
      LOG.error("Invalid parent: " + parentFile + " of file " + file + ", file.valid=" + file.isValid());
      return null;
    }
    return getManager().findDirectory(parentFile);
  }

  @Override
  public @NotNull PsiFile getContainingFile() {
    return this;
  }

  @Override
  public void delete() throws IncorrectOperationException {
    checkDelete();
    PsiFileImplUtil.doDelete(this);
  }

  @Override
  public void checkDelete() throws IncorrectOperationException {
    if (!getViewProvider().supportsSendingPsiEvents()) {
      if (PsiFileImplUtil.canDeleteNonPhysicalFile(this)) return;
      throw new IncorrectOperationException();
    }
    CheckUtil.checkWritable(this);
  }

  @Override
  public @NotNull PsiFile getOriginalFile() {
    return myOriginalFile == null ? this : myOriginalFile;
  }

  public void setOriginalFile(@NotNull PsiFile originalFile) {
    myOriginalFile = originalFile.getOriginalFile();

    FileViewProvider original = myOriginalFile.getViewProvider();
    ((AbstractFileViewProvider)original).registerAsCopy(myViewProvider);
  }

  @Override
  public PsiFile @NotNull [] getPsiRoots() {
    FileViewProvider viewProvider = getViewProvider();
    Set<Language> languages = viewProvider.getLanguages();

    PsiFile[] roots = new PsiFile[languages.size()];
    int i = 0;
    for (Language language : languages) {
      PsiFile psi = viewProvider.getPsi(language);
      if (psi == null) {
        LOG.error("PSI is null for "+language+"; in file: "+this);
      }
      roots[i++] = psi;
    }
    if (roots.length > 1) {
      Arrays.sort(roots, FILE_BY_LANGUAGE_ID);
    }
    return roots;
  }
  private static final Comparator<PsiFile> FILE_BY_LANGUAGE_ID = Comparator.comparing(o -> o.getLanguage().getID());

  @Override
  public boolean isPhysical() {
    return getViewProvider().supportsSendingPsiEvents();
  }

  @Override
  public @NotNull Language getLanguage() {
    return myElementType.getLanguage();
  }

  @Override
  public @Nullable IFileElementType getFileElementType() {
    return myElementType instanceof IFileElementType ? (IFileElementType)myElementType
                                                     : tryCast(myContentElementType, IFileElementType.class);
  }

  @Override
  public @NotNull FileViewProvider getViewProvider() {
    return myViewProvider;
  }

  @Override
  public final @NotNull Document getFileDocument() {
    return PsiFileEx.super.getFileDocument();
  }

  /**
   * Drops stubs and installs {@code element} as the single source of truth for the tree structure of this file.
   */
  public void setTreeElementPointer(@Nullable FileElement element) {
    FileTrees updatedTree;
    if (element == null) {
      updatedTree = getTrees().dropStubAndFileElement();
    } else {
      try {
        updatedTree = getTrees().dropStubAndFileElement().withAst(createTreeElementPointer(element));
      }
      catch (StubTreeLoader.StubTreeAndIndexUnmatchCoarseException e) {
        // we need to catch this exception syntactically because it is checked
        // but it is not possible -- we are dropping the stub prior to installing a new tree pointer,
        // so no validation against stub and PSI actually happens
        throw new RuntimeException(e);
      }
    }
    updateTrees(updatedTree);
  }

  @Override
  public PsiElement findElementAt(int offset) {
    return getViewProvider().findElementAt(offset);
  }

  @Override
  public PsiReference findReferenceAt(int offset) {
    return getViewProvider().findReferenceAt(offset);
  }

  @Override
  public char @NotNull [] textToCharArray() {
    return CharArrayUtil.fromSequence(getViewProvider().getContents());
  }

  public <T> T @NotNull [] findChildrenByClass(Class<T> aClass) {
    List<T> result = new ArrayList<>();
    for (PsiElement child : getChildren()) {
      if (aClass.isInstance(child)) {
        //noinspection unchecked
        result.add((T)child);
      }
    }
    return result.toArray(ArrayUtil.newArray(aClass, result.size()));
  }

  public @Nullable <T> T findChildByClass(Class<T> aClass) {
    for (PsiElement child : getChildren()) {
      if (aClass.isInstance(child)) {
        //noinspection unchecked
        return (T)child;
      }
    }
    return null;
  }

  public boolean isTemplateDataFile() {
    return false;
  }

  @Override
  public PsiElement getContext() {
    return FileContextUtil.getFileContext(this);
  }

  @Override
  public void onContentReload() {
    ApplicationManager.getApplication().assertWriteAccessAllowed();

    clearContent("onContentReload");
  }

  final void clearContent(String reason) {
    DebugUtil.performPsiModification(reason, () -> {
      try (AccessToken ignored = myPsiLock.lock()) {
        FileElement treeElement = derefTreeElement();
        if (treeElement != null) {
          treeElement.detachFromFile();
          DebugUtil.onInvalidated(treeElement);
        }
        updateTrees(getTrees().clearStub(reason));
        setTreeElementPointer(null);
      }
    });
    clearCaches();
  }

  /**
   * @return a root stub of {@link #getStubTree()}, or null if the file is not stub-based or AST has been loaded.
   */
  public @Nullable StubElement<?> getStub() {
    StubTree stubHolder = getStubTree();
    return stubHolder != null ? stubHolder.getRoot() : null;
  }

  /**
   * A green stub is a stub object that can co-exist with tree (AST). So, contrary to {@link #getStub()}, can be non-null
   * even if the AST has been loaded in this file. It can be used in cases when retrieving information from a stub is cheaper
   * than from AST.
   * <p>
   * Implementation note: green stub is erased in the files that are changed after they had been switched to AST mode.
   * So it is recommended to cache long computations performed in AST mode.
   *
   * @return a stub object corresponding to the file's content, or null if it's not available (e.g. has been garbage-collected)
   * @see #getStub()
   * @see #getStubTree()
   *
   * @deprecated Use {@link #withGreenStubOrAst} to avoid race condition. Race condition can happen when AST is attached to
   *             the {@code PsiFile} when stub is being retrieved from the file system. In such case {@code getGreenStub} may
   *             return {@code null}. Between call to {@code getGreenStub} and access to the AST, the AST may be GC-ed, as it
   *             is only softly referenced. This will result in file reparse, which leads to performance degradation
   *             and especially to the hard-to-locate flakiness of tests.
   */
  @Deprecated
  public final @Nullable StubElement<?> getGreenStub() {
    StubTree stubHolder = getGreenStubTree();
    return stubHolder != null ? stubHolder.getRoot() : null;
  }

  /**
   * @return a stub tree object having {@link #getGreenStub()} as a root, or null if there's no green stub available
   * @deprecated Use {@link #getStubTreeOrFileElement()} or {@link #withGreenStubTreeOrAst(Function, Function)}.
   *             See deprecation note of {@link #getGreenStub()}
   */
  @Deprecated
  public final @Nullable StubTree getGreenStubTree() {
    if (isInsideVersioningElseAssertReadAccess()) {
      // as of now, we do not allow working with stubs inside versioned environment, as stubs are not represented as a versioned structure
      // so the green stub functionality is disabled.
      return null;
    }

    FileTrees trees = getTrees();
    StubTree deref = trees.derefStub();
    if (deref != null) {
      return deref;
    }
    if (trees.derefTreeElement() != null) {
      return null;
    }
    return getStubTreeOrFileElement(false).first;
  }

  /**
   * @see #getGreenStub() documentation
   */
  public final <T> T withGreenStubOrAst(
    Function<PsiFileStub<?>, T> stubProcessor,
    Function<FileElement, T> astProcessor
  ) {
    //noinspection rawtypes,unchecked
    return withGreenStubOrAst((Class<PsiFileStub<?>>)(Class)PsiFileStub.class, stubProcessor, astProcessor);
  }

  /**
   * @see #getGreenStub() documentation
   */
  public final <T, S extends PsiFileStub<?>> T withGreenStubOrAst(
    Class<S> stubClass,
    Function<S, T> stubProcessor,
    Function<FileElement, T> astProcessor
  ) {
    if (isInsideVersioningElseAssertReadAccess()) {
      return astProcessor.apply(calcTreeElement());
    }
    FileTrees trees = getTrees();
    StubTree deref = trees.derefStub();
    FileElement fileElement = null;
    if (deref == null) {
      fileElement = getTreeElement(trees);
      if (fileElement != null) {
        return astProcessor.apply(fileElement);
      }
      Pair<@Nullable StubTree, @Nullable FileElement> result = getStubTreeOrFileElement(false);
      deref = result.first;
      fileElement = result.second;
    }
    StubElement<?> stubElement = deref != null ? deref.getRoot() : null;
    if (stubElement != null && !stubClass.isAssignableFrom(stubElement.getClass())) {
      LanguageStubDescriptor descriptor = getStubDescriptor();
      String elementTypeName = descriptor != null ? descriptor.getFileElementSerializer().getExternalId() : null;
      Logger.getInstance(PsiFileImpl.class).error("stub: " + stubElement.getClass().getName() + "; file: " + elementTypeName);
      stubElement = null;
    }
    if (stubElement != null) {
      //noinspection unchecked
      return stubProcessor.apply((S)stubElement);
    }
    if (fileElement == null) {
      fileElement = calcTreeElement();
    }
    return astProcessor.apply(fileElement);
  }

  public final <T> T withGreenStubTreeOrAst(
    Function<StubTree, T> stubProcessor,
    Function<FileElement, T> astProcessor
  ) {
    if (isInsideVersioningElseAssertReadAccess()) {
      return astProcessor.apply(calcTreeElement());
    }
    FileTrees trees = getTrees();
    StubTree deref = trees.derefStub();
    if (deref != null) {
      return stubProcessor.apply(deref);
    }
    FileElement fileElement = getTreeElement(trees);
    if (fileElement != null) {
      return astProcessor.apply(fileElement);
    }
    Pair<@Nullable StubTree, @Nullable FileElement> result = getStubTreeOrFileElement(false);
    if (result.first != null) {
      return stubProcessor.apply(result.first);
    }
    fileElement = result.second;
    if (fileElement == null) {
      fileElement = calcTreeElement();
    }
    return astProcessor.apply(fileElement);
  }


  /**
   * @return a stub tree, if this file has it, and only if AST isn't loaded
   * @implNote for non-physical files, this method can still load AST even if it's not yet loaded
   */
  @Override
  public @Nullable StubTree getStubTree() {
    boolean insideVersioning = isInsideVersioningElseAssertReadAccess();

    FileTrees trees = getTrees();
    FileElement treeElement = getTreeElement(trees);
    if (treeElement != null) {
      return null;
    }
    StubTree deref = trees.derefStub();
    if (deref != null) {
      return deref;
    }
    Pair<StubTree, FileElement> result = getStubTreeOrFileElement(insideVersioning);
    return result.second == null ? result.first : null;
  }

  public @NotNull Pair<@Nullable StubTree, @Nullable FileElement> getStubTreeOrFileElement() {
    return getStubTreeOrFileElement(isInsideVersioningElseAssertReadAccess());
  }

  /**
   * @param insideVersioning the result of {@link #isInsideVersioningElseAssertReadAccess()}, which the caller has already computed
   */
  private @NotNull Pair<@Nullable StubTree, @Nullable FileElement> getStubTreeOrFileElement(boolean insideVersioning) {
    FileTrees trees = getTrees();
    StubTree deref = trees.derefStub();
    FileElement treeElement = getTreeElement(trees);
    if (deref != null || treeElement != null) {
      return Pair.create(deref, treeElement);
    }

    if (insideVersioning || Boolean.TRUE.equals(getUserData(BUILDING_STUB)) || myLoadingAst || getStubDescriptor() == null) {
      return Pair.empty();
    }

    VirtualFile vFile = getVirtualFile();

    ObjectStubTree<?> tree = StubTreeLoader.getInstance().readOrBuild(getProject(), vFile, this);
    if (!(tree instanceof StubTree)) return Pair.empty();
    FileViewProvider viewProvider = getViewProvider();
    List<Pair<LanguageStubDescriptor, PsiFile>> roots = StubTreeBuilder.getStubbedRootDescriptors(viewProvider);

    try (AccessToken ignored = myPsiLock.lock()) {
      FileTrees treesOnLock = getTrees();
      FileElement treeElementOnLock = getTreeElement(treesOnLock);
      StubTree dereferencedOnLock = treesOnLock.derefStub();
      if (dereferencedOnLock != null || treeElementOnLock != null) {
        return Pair.create(dereferencedOnLock, treeElementOnLock);
      }

      PsiFileStubImpl<?> baseRoot = (PsiFileStubImpl<?>)((StubTree)tree).getRoot();
      if (!baseRoot.rootsAreSet()) {
        LOG.error("Stub roots must be set when stub tree was read or built with StubTreeLoader");
        return Pair.empty();
      }
      PsiFileStub<?>[] stubRoots = baseRoot.getStubRoots();
      if (stubRoots.length != roots.size()) {
        com.intellij.util.Function<PsiFileStub<?>, String> stubToString =
          stub -> "{" + stub.getClass().getSimpleName() + " " + stub.getFileElementType().getLanguage() + "}";
        logStubInconsistency(getProject(), LOG, "readOrBuilt roots = " + StringUtil.join(stubRoots, stubToString, ", ") + "; " +
                             StubTreeLoader.getFileViewProviderMismatchDiagnostics(viewProvider));
        StubRecoveryService.scheduleReindexing(this, StubRecoveryExtraStep.DROP_PSI_CACHES,
                                              StubRecoveryExtraStep.SAVE_DOCUMENT, StubRecoveryExtraStep.REPARSE_FILE);
        return Pair.empty();
      }

      StubTree result = null;
      for (int i = 0; i < roots.size(); i++) {
        PsiFileImpl eachPsiRoot = (PsiFileImpl)roots.get(i).second;
        if (eachPsiRoot.derefStub() == null) {
          StubTree stubTree = eachPsiRoot.setStubTree(stubRoots[i]);
          if (eachPsiRoot == this) {
            result = stubTree;
          }
        }
      }

      assert result != null : "Current file not in root list: " + roots + ", vp=" + viewProvider;
      return Pair.create(result, null);
    }
    catch (StubTreeLoader.StubTreeAndIndexUnmatchCoarseException e) {
      throw e.createCompleteException();
    }
  }

  private @NotNull StubTree setStubTree(PsiFileStub<?> root) throws StubTreeLoader.StubTreeAndIndexUnmatchCoarseException {
    //noinspection unchecked
    ((StubBase<PsiFile>)root).setPsi(this);
    StubTree stubTree = new StubTree(root);
    FileElement fileElement = getTreeElement();
    stubTree.setDebugInfo("created in getStubTree(), with AST = " + (fileElement != null));
    updateTrees(getTrees().withStub(stubTree, fileElement));
    return stubTree;
  }

  @ApiStatus.Internal
  public final @Nullable StubTree derefStub() {
    return getTrees().derefStub();
  }

  private void updateTrees(@NotNull FileTrees trees) {
    TreeElement treeElement = trees.derefTreeElement();
    if (InternalPsiVersioning.isVersionedSyntaxTreeEnabled() && treeElement != null && getViewProvider().correspondsToRealFile() && !treeElement.isVersioned()) {
      VersionedPsiConsistencyException exception = new VersionedPsiConsistencyException.ViewProvider("Attempt to set non-versioned tree to a physical view provider");
      LOG.error(exception);
    }
    updateTreesDirectly(trees);
  }

  // this function exists only for cloneImpl
  private void updateTreesDirectly(@NotNull FileTrees trees) {
    trees.assertConsistency(this);
    PsiVersionedField.set(TREES, this, myCreationVersion, trees);
  }

  @Override
  @ApiStatus.Internal
  public void liveVersionChanged(long minVersion) {
    super.liveVersionChanged(minVersion);
    if (myTrees instanceof VersionedPayloadMap) {
      PsiVersionedField.cleanUp(TREES, this, myCreationVersion, minVersion);
    }
  }

  protected PsiFileImpl cloneImpl(FileElement treeElementClone) {
    PsiFileImpl clone = (PsiFileImpl)super.clone();
    clone.myCreationVersion = InternalPsiVersioning.getCurrentPsiVersion();
    TREES.setVolatile(clone, null);
    // we need to update trees without assertion about collapsed tree in a physical FileViewProvider, as clients usually clone PsiFile and only then set the cloned viewProvider there.
    clone.updateTreesDirectly(FileTrees.noStub(treeElementClone, clone, clone.getViewProvider())); // should not use setTreeElement here because the cloned file still has VirtualFile (SCR17963)
    treeElementClone.setPsi(clone);

    return clone;
  }

  private boolean isKeepTreeElementByHardReference() {
    return !getViewProvider().supportsSendingPsiEvents();
  }

  private @NotNull Supplier<FileElement> createTreeElementPointer(@NotNull FileElement treeElement) {
    if (isKeepTreeElementByHardReference()) {
      return () -> treeElement;
    }
    return myManager.isBatchFilesProcessingMode()
                 ? new PatchedWeakReference<>(treeElement)
                 : new SoftReference<>(treeElement);
  }

  @Override
  public final PsiManager getManager() {
    return myManager;
  }

  @Override
  public PsiElement getNavigationElement() {
    return this;
  }

  @Override
  public PsiElement getOriginalElement() {
    return getOriginalFile();
  }

  public final @NotNull FileElement calcTreeElement() {
    FileElement treeElement = getTreeElement();
    return treeElement != null ? treeElement : loadTreeElement();
  }

  /**
   * Does the same as {@link #calcTreeElement()}, but does not read the current PSI version again for a loaded tree.
   * It also skips {@link FileElement#assertPsiIdentity} for a loaded tree, because each {@link SpineRef} resolution calls this method.
   *
   * @param psiVersion the current PSI version, which the caller has already read
   */
  final @NotNull FileElement calcTreeElement(long psiVersion) {
    FileElement treeElement = getTrees(psiVersion).derefTreeElement(psiVersion);
    return treeElement != null ? treeElement : calcTreeElement();
  }

  @Override
  public PsiElement @NotNull [] getChildren() {
    return calcTreeElement().getChildrenAsPsiElements((TokenSet)null, ARRAY_FACTORY);
  }

  @Override
  public PsiElement getFirstChild() {
    return SharedImplUtil.getFirstChild(getNode());
  }

  @Override
  public PsiElement getLastChild() {
    return SharedImplUtil.getLastChild(getNode());
  }

  @Override
  public void acceptChildren(@NotNull PsiElementVisitor visitor) {
    SharedImplUtil.acceptChildren(visitor, getNode());
  }

  @Override
  public int getStartOffsetInParent() {
    return 0;
  }

  @Override
  public int getTextOffset() {
    return 0;
  }

  @Override
  public boolean textMatches(@NotNull CharSequence text) {
    return calcTreeElement().textMatches(text);
  }

  @Override
  public boolean textMatches(@NotNull PsiElement element) {
    return calcTreeElement().textMatches(element);
  }

  @Override
  public boolean textContains(char c) {
    return calcTreeElement().textContains(c);
  }

  @Override
  public final PsiElement copy() {
    return clone();
  }

  @Override
  public PsiElement add(@NotNull PsiElement element) throws IncorrectOperationException {
    CheckUtil.checkWritable(this);
    TreeElement elementCopy = ChangeUtil.copyToElement(element);
    calcTreeElement().addInternal(elementCopy, elementCopy, null, null);
    elementCopy = ChangeUtil.decodeInformation(elementCopy);
    return SourceTreeToPsiMap.treeElementToPsi(elementCopy);
  }

  @Override
  public PsiElement addBefore(@NotNull PsiElement element, PsiElement anchor) throws IncorrectOperationException {
    CheckUtil.checkWritable(this);
    TreeElement elementCopy = ChangeUtil.copyToElement(element);
    calcTreeElement().addInternal(elementCopy, elementCopy, SourceTreeToPsiMap.psiElementToTree(anchor), Boolean.TRUE);
    elementCopy = ChangeUtil.decodeInformation(elementCopy);
    return SourceTreeToPsiMap.treeElementToPsi(elementCopy);
  }

  @Override
  public PsiElement addAfter(@NotNull PsiElement element, PsiElement anchor) throws IncorrectOperationException {
    CheckUtil.checkWritable(this);
    TreeElement elementCopy = ChangeUtil.copyToElement(element);
    calcTreeElement().addInternal(elementCopy, elementCopy, SourceTreeToPsiMap.psiElementToTree(anchor), Boolean.FALSE);
    elementCopy = ChangeUtil.decodeInformation(elementCopy);
    return SourceTreeToPsiMap.treeElementToPsi(elementCopy);
  }

  @Override
  public final void checkAdd(@NotNull PsiElement element) {
    CheckUtil.checkWritable(this);
  }

  @Override
  public PsiElement addRange(PsiElement first, PsiElement last) throws IncorrectOperationException {
    return SharedImplUtil.addRange(this, first, last, null, null);
  }

  @Override
  public PsiElement addRangeBefore(@NotNull PsiElement first, @NotNull PsiElement last, PsiElement anchor)
    throws IncorrectOperationException {
    return SharedImplUtil.addRange(this, first, last, SourceTreeToPsiMap.psiElementToTree(anchor), Boolean.TRUE);
  }

  @Override
  public PsiElement addRangeAfter(PsiElement first, PsiElement last, PsiElement anchor)
    throws IncorrectOperationException {
    return SharedImplUtil.addRange(this, first, last, SourceTreeToPsiMap.psiElementToTree(anchor), Boolean.FALSE);
  }

  @Override
  public void deleteChildRange(PsiElement first, PsiElement last) throws IncorrectOperationException {
    CheckUtil.checkWritable(this);
    if (first == null) {
      LOG.assertTrue(last == null);
      return;
    }
    ASTNode firstElement = SourceTreeToPsiMap.psiElementToTree(first);
    ASTNode lastElement = SourceTreeToPsiMap.psiElementToTree(last);
    CompositeElement treeElement = calcTreeElement();
    LOG.assertTrue(firstElement.getTreeParent() == treeElement);
    LOG.assertTrue(lastElement.getTreeParent() == treeElement);
    CodeEditUtil.removeChildren(treeElement, firstElement, lastElement);
  }

  @Override
  public PsiElement replace(@NotNull PsiElement newElement) throws IncorrectOperationException {
    CompositeElement treeElement = calcTreeElement();
    return SharedImplUtil.doReplace(this, treeElement, newElement);
  }

  @Override
  public PsiReference getReference() {
    return null;
  }

  @Override
  public PsiReference @NotNull [] getReferences() {
    return SharedPsiElementImplUtil.getReferences(this);
  }

  @Override
  public boolean processDeclarations(@NotNull PsiScopeProcessor processor,
                                     @NotNull ResolveState state,
                                     PsiElement lastParent,
                                     @NotNull PsiElement place) {
    return true;
  }

  @Override
  public @NotNull GlobalSearchScope getResolveScope() {
    return ResolveScopeManager.getElementResolveScope(this);
  }

  @Override
  public @NotNull SearchScope getUseScope() {
    return ResolveScopeManager.getElementUseScope(this);
  }

  @Override
  public ItemPresentation getPresentation() {
    return new ItemPresentation() {
      @Override
      public String getPresentableText() {
        return getName();
      }

      @Override
      public String getLocationString() {
        VirtualFile file = getViewProvider().getVirtualFile().getParent();
        if (file != null && file.isValid() && file.isDirectory()) {
          return file.getPresentableUrl();
        }
        return null;
      }

      @Override
      public Icon getIcon(boolean open) {
        return PsiFileImpl.this.getIcon(0);
      }
    };
  }

  @Override
  public void navigate(boolean requestFocus) {
    assert canNavigate() : "Couldn't navigate to "+this+": isValid="+isValid()+"; getVirtualFile()="+getVirtualFile()+"; getOriginalFile()="+getOriginalFile();
    //noinspection ConstantConditions
    PsiNavigationSupport.getInstance().getDescriptor(this).navigate(requestFocus);
  }

  @Override
  public boolean canNavigate() {
    return PsiNavigationSupport.getInstance().canNavigate(this);
  }

  @Override
  public boolean canNavigateToSource() {
    return canNavigate();
  }

  @Override
  public final @NotNull Project getProject() {
    return getManager().getProject();
  }

  @Override
  public @NotNull FileASTNode getNode() {
    return calcTreeElement();
  }

  /**
   * @implNote for non-physical files, this method can still load AST even if it's not yet loaded
   */
  public @Nullable FileASTNode getNodeIfLoaded() {
    return getTreeElement();
  }

  @Override
  public boolean isEquivalentTo(PsiElement another) {
    return this == another;
  }

  public @NotNull StubTree calcStubTree() {
    StubTree tree = derefStub();
    if (tree != null) {
      return tree;
    }
    FileElement fileElement = calcTreeElement();
    try (AccessToken ignored = myPsiLock.lock()) {
      tree = derefStub();

      if (tree == null) {
        assertReadAccessAllowed();
        LanguageStubDescriptor stubDescriptor = getStubDescriptor();
        if (stubDescriptor == null) {
          VirtualFile vFile = getVirtualFile();
          String message = "ContentElementType: " + getContentElementType() +
                           "; file: " + this + (vFile.isValid() ? "" : " (" + vFile + " invalid)") +
                           "\n\t" + "Boolean.TRUE.equals(getUserData(BUILDING_STUB)) = " + Boolean.TRUE.equals(getUserData(BUILDING_STUB)) +
                           "\n\t" + "getTreeElement() = " + getTreeElement() +
                           "\n\t" + "vFile instanceof VirtualFileWithId = " + (vFile instanceof VirtualFileWithId) +
                           "\n\t" + "StubUpdatingIndex.canHaveStub(vFile) = " + StubTreeLoader.getInstance().canHaveStub(vFile);
          StubRecoveryService.scheduleReindexing(this, StubRecoveryExtraStep.DROP_PSI_CACHES,
                                                StubRecoveryExtraStep.SAVE_DOCUMENT, StubRecoveryExtraStep.REPARSE_FILE);
          throw new AssertionError(message);
        }

        StubElement<?> currentStubTree = stubDescriptor.getStubDefinition().getBuilder().buildStubTree(this);
        if (currentStubTree == null) {
          throw new AssertionError("Stub tree wasn't built for " + stubDescriptor + "; file: " + this);
        }

        tree = new StubTree((PsiFileStub<?>)currentStubTree);
        tree.setDebugInfo("created in calcStubTree");
        updateTrees(getTrees().withStub(tree, fileElement));
      }

      return tree;
    }
    catch (StubTreeLoader.StubTreeAndIndexUnmatchCoarseException e) {
      throw e.createCompleteException();
    }
  }

  @Override
  public void putInfo(@NotNull Map<? super String, ? super String> info) {
    putInfo(this, info);
  }

  public static void putInfo(@NotNull PsiFile psiFile, @NotNull Map<? super String, ? super String> info) {
    info.put("fileName", psiFile.getName());
    info.put("fileType", psiFile.getFileType().toString());
  }

  @Override
  public String toString() {
    return myElementType.toString();
  }

  public final void beforeAstChange() {
    checkWritable();
    if (InternalPsiVersioning.isInForkedTimeline()) {
      if (getTrees().useSpineRefs()) {
        throw new IllegalStateException("It is not allowed to switching to strong refs inside isolated commit");
      }
    }
    try (AccessToken ignored = myPsiLock.lock()) {
      FileTrees trees = getTrees();
      FileTrees updated = trees.switchToStrongRefs();
      if (updated != trees) {
        updateTrees(updated);
      }
    }
  }

  /**
   * Finds the AST node of each cached stubbed PSI element of this file.
   * Then computes the trees of this file without the stub and without spine refs.
   * An isolated commit calls this on the main timeline before it enters the forked timeline.
   * This method does not change the refs of the PSI on the main timeline.
   * It loads the AST if the GC collected the AST while the cached PSI is alive.
   * <p>
   * The returned action writes the trees and the AST refs of the cached stubbed PSI elements at the forked version.
   * A reader of the main timeline can later switch this file to spine refs at the main version.
   * The forked version reaches the main version, so without its own values the fork would see these spine refs.
   *
   * @return an action that sets the computed trees and the AST refs in the forked timeline
   * @throws IllegalStateException if this file has a stub tree and no AST
   */
  @ApiStatus.Internal
  public final @NotNull Runnable prepareForIsolatedCommit() {
    if (InternalPsiVersioning.isInForkedTimeline()) {
      throw new IllegalStateException("This function is not allowed in isolated timeline");
    }
    FileTrees trees = getTrees();
    FileElement ast = trees.derefTreeElement();
    if (ast == null && trees.hasCachedPsi()) {
      // the load binds the cached PSI to the new nodes and replaces the trees
      ast = calcTreeElement();
      trees = getTrees();
    }
    // the live stub PSI keeps the stub tree reachable, and the fork would have no AST node for this PSI
    if (ast == null && trees.derefStub() != null) {
      throw new IllegalStateException("Cannot initiate isolated timeline for stub-only file: " + myViewProvider.getVirtualFile());
    }
    FileTrees isolatedTrees = trees.withoutStubAndSpineRefs();
    List<StubBasedPsiElementBase<?>> boundPsi = new ArrayList<>();
    List<ASTNode> boundNodes = new ArrayList<>();
    if (ast != null) {
      AstSpine spine = ast.getStubbedSpine();
      List<CompositeElement> spineNodes = spine.getSpineNodes();
      for (int i = 1; i < spine.getStubCount(); i++) {
        PsiElement psi = spine.getCachedStubPsi(i);
        if (psi instanceof StubBasedPsiElementBase<?>) {
          boundPsi.add((StubBasedPsiElementBase<?>)psi);
          boundNodes.add(spineNodes.get(i));
        }
      }
    }
    return () -> {
      if (!InternalPsiVersioning.isInForkedTimeline()) {
        throw new IllegalStateException("This function is allowed only in isolated timeline");
      }
      for (int i = 0; i < boundPsi.size(); i++) {
        boundPsi.get(i).setSubstrateRef(SubstrateRef.createAstRef(boundNodes.get(i)));
      }
      updateTrees(isolatedTrees);
    };
  }

  private void checkWritable() {
    PsiDocumentManager docManager = PsiDocumentManager.getInstance(getProject());
    if (docManager instanceof PsiDocumentManagerEx &&
        !((PsiDocumentManagerEx)docManager).isCommitInProgress() &&
        !(myViewProvider instanceof FreeThreadedFileViewProvider)) {
      CheckUtil.checkWritable(this);
    }
  }

  @ApiStatus.Internal
  public boolean isIndexingFileCopy() {
    return getUserData(IndexingDataKeys.VIRTUAL_FILE) != null;
  }

  @ApiStatus.Internal
  public static boolean shouldNodeBeVersioned(@NotNull FileViewProvider viewProvider) {
    // We create persistent trees for real physical files.
    // also, if we are operating in a versioned environment, the created tree should also be versioned,
    // because they will likely be used for real physical files later, like in document commit.
    // This is the case for write action for example
    // but if there is an explicit non-versioned environment, then we create a collapsed tree no matter what.
    return InternalPsiVersioning.isVersionedComputation() || viewProvider.isPhysical();
  }
}
