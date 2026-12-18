// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.extapi.psi;

import com.intellij.lang.ASTNode;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Attachment;
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments;
import com.intellij.openapi.progress.ProgressIndicatorProvider;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectCoreUtil;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.SourceTreeToPsiMap;
import com.intellij.psi.impl.source.SubstrateRef;
import com.intellij.psi.impl.source.tree.CompositeElement;
import com.intellij.psi.impl.source.tree.FileElement;
import com.intellij.psi.impl.source.tree.RecursiveTreeElementWalkingVisitor;
import com.intellij.psi.impl.source.tree.SharedImplUtil;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField;
import com.intellij.psi.impl.source.tree.mvcc.VersionedPayloadMap;
import com.intellij.psi.stubs.IStubElementType;
import com.intellij.psi.stubs.ObjectStubBase;
import com.intellij.psi.stubs.PsiFileStub;
import com.intellij.psi.stubs.PsiFileStubImpl;
import com.intellij.psi.stubs.StubElement;
import com.intellij.psi.stubs.StubRecoveryExtraStep;
import com.intellij.psi.stubs.StubRecoveryService;
import com.intellij.psi.stubs.StubTree;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.ArrayFactory;
import com.intellij.util.ArrayUtil;
import com.intellij.util.containers.VarHandleWrapper;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * A base class for PSI elements that support both stub and AST substrates. The purpose of stubs is to hold the most important information
 * (like element names, access modifiers, function parameters, etc.), save it in the index and use it during code analysis instead of
 * parsing the AST, which can be quite expensive. Ideally, only the files loaded in the editor should ever be parsed, all other information
 * needed (e.g., for resolving references in these files) should be taken from stub-based PSI.<p/>
 *
 * During indexing, this element is created from text (using {@link #StubBasedPsiElementBase(ASTNode)}), then a stub with relevant
 * information is built from it ({@link IStubElementType#createStub(PsiElement, StubElement)}), and this stub is saved in the index.
 * Then a StubIndex query returns an instance of this element based on a stub created with {@link #StubBasedPsiElementBase(StubElement, IStubElementType)}
 * constructor. To the clients, such an element looks exactly like the one created from AST, and all the methods should work the same way.<p/>
 *
 * Code analysis clients should be careful not to invoke methods on this class that can't be implemented using only the information from
 * stubs. Such a case is supported: {@link #getNode()} will switch the implementation from stub to AST substrate and get this information,
 * but this is slow performance-wise. Thus, stubs should be designed so that they hold all the information that's relevant for
 * reference resolution and other code analysis.<p/>
 *
 * The subclasses should be careful not to switch to AST prematurely. For example, {@link #getParentByStub()} should be used as much
 * as possible in overridden {@link #getParent()}, and getStubOrPsiChildren methods should be preferred over {@link #getChildren()}.<p/>
 *
 * After switching to AST, {@link #getStub()} will return null, but {@link #getGreenStub()} can still be used to retrieve stub objects
 * if they're needed. The AST itself is not held on a strong reference and can be garbage-collected. This makes it possible to hold many
 * stub-based PSI elements in the memory at once, but results in occasionally expensive {@link #getNode()} calls that have to load and parse
 * the AST anew.
 *
 * @see IStubElementType
 * @see com.intellij.psi.impl.source.PsiFileWithStubSupport
 */
public class StubBasedPsiElementBase<T extends StubElement> extends ASTDelegatePsiElement {
  public static final Key<String> CREATION_TRACE = Key.create("CREATION_TRACE");
  public static final boolean ourTraceStubAstBinding = "true".equals(System.getProperty("trace.stub.ast.binding", "false"));
  private static final VarHandleWrapper SUBSTRATE_REF =
    VarHandleWrapper.getFactory().create(StubBasedPsiElementBase.class, "mySubstrateRef", Object.class);
  /**
   * @see TreeElement#creationVersion
   */
  private long myCreationVersion = InternalPsiVersioning.getCurrentPsiVersion(); // not final because clone resets it
  /**
   * The {@link SubstrateRef}, as {@link PsiVersionedField} content.
   */
  private volatile Object mySubstrateRef;
  private final @NotNull IElementType myElementType;

  public StubBasedPsiElementBase(@NotNull T stub, @NotNull IStubElementType<?,?> nodeType) {
    mySubstrateRef = SubstrateRef.createStubRef(stub);
    myElementType = nodeType;
  }

  public StubBasedPsiElementBase(@NotNull T stub, @NotNull IElementType nodeType) {
    mySubstrateRef = SubstrateRef.createStubRef(stub);
    myElementType = nodeType;
  }

  public StubBasedPsiElementBase(@NotNull ASTNode node) {
    mySubstrateRef = SubstrateRef.createAstRef(node);
    myElementType = node.getElementType();
  }

  /**
   * This constructor is created to allow inheriting from this class in JVM languages which doesn't support multiple constructors (e.g. Scala).
   * If your language does support multiple constructors use {@link #StubBasedPsiElementBase(StubElement, IStubElementType)} and
   * {@link #StubBasedPsiElementBase(ASTNode)} instead.
   */
  public StubBasedPsiElementBase(T stub, IElementType nodeType, ASTNode node) {
    if (stub != null) {
      if (nodeType == null) throw new IllegalArgumentException("null cannot be passed to 'nodeType' when 'stub' is non-null");
      if (node != null) throw new IllegalArgumentException("null must be passed to 'node' parameter when 'stub' is non-null");
      mySubstrateRef = SubstrateRef.createStubRef(stub);
      myElementType = nodeType;
    }
    else {
      if (node == null) throw new IllegalArgumentException("'stub' and 'node' parameters cannot be null both");
      if (nodeType != null) throw new IllegalArgumentException("null must be passed to 'nodeType' parameter when 'node' is non-null");
      mySubstrateRef = SubstrateRef.createAstRef(node);
      myElementType = node.getElementType();
    }
  }

  private @NotNull SubstrateRef getSubstrateRef() {
    return PsiVersionedField.getRequired(mySubstrateRef, this, myCreationVersion);
  }

  private @NotNull SubstrateRef getSubstrateRef(long version) {
    return PsiVersionedField.getRequired(mySubstrateRef, this, myCreationVersion, version);
  }

  /**
   * Ensures this element is AST-based. This is an expensive operation that might take significant time and allocate lots of objects,
   * so it should be to be avoided if possible.
   *
   * @return an AST node corresponding to this element. If the element is currently operating via stubs,
   * this causes AST to be loaded for the whole file and all stub-based PSI elements in this file (including the current one)
   * to be switched from stub to AST. So, after this call {@link #getStub()} will return null.
   */
  @Override
  public @NotNull ASTNode getNode() {
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    return getNode(getSubstrateRef(version), version);
  }

  private @NotNull ASTNode getNode(@NotNull SubstrateRef ref, long version) {
    if (SubstrateRef.isStubRef(ref)) {
      return getNodeFromStub();
    }
    return ref.getNode(version);
  }

  private @NotNull ASTNode getNodeFromStub() {
    ApplicationManager.getApplication().assertReadAccessAllowed();
    PsiFileImpl file = (PsiFileImpl)getContainingFile();
    if (!file.isValid()) throw new PsiInvalidElementAccessException(file);

    FileElement treeElement = file.getTreeElement();
    if (treeElement != null && SubstrateRef.isStubRef(getSubstrateRef())) {
      return notBoundInExistingAst(file, treeElement);
    }

    treeElement = file.calcTreeElement();
    SubstrateRef ref = getSubstrateRef();
    if (SubstrateRef.isStubRef(ref)) {
      return failedToBindStubToAst(file, treeElement);
    }
    return ref.getNode();
  }

  private ASTNode failedToBindStubToAst(@NotNull PsiFileImpl file, final @NotNull FileElement fileElement) {
    StubRecoveryService.scheduleReindexing(file, StubRecoveryExtraStep.DROP_PSI_CACHES,
                                          StubRecoveryExtraStep.SAVE_DOCUMENT, StubRecoveryExtraStep.REPARSE_FILE);
    VirtualFile vFile = file.getVirtualFile();
    StubTree stubTree = file.getStubTree();
    final String stubString = stubTree != null ? ((PsiFileStubImpl<?>)stubTree.getRoot()).printTree() : null;
    final String astString = RecursionManager.doPreventingRecursion("failedToBindStubToAst", true,
                                                                    () -> DebugUtil.treeToString(fileElement, false));

    final @NonNls String message = "Failed to bind stub to AST for element " + getClass() + " in " +
                                   (vFile == null ? "<unknown file>" : vFile.getPath()) +
                                   "\nFile:\n" + file + "@" + System.identityHashCode(file);

    final String creationTraces = ourTraceStubAstBinding ? dumpCreationTraces(fileElement) : null;

    List<Attachment> attachments = new ArrayList<>();
    if (stubString != null) {
      attachments.add(new Attachment("stubTree.txt", stubString));
    }
    if (astString != null) {
      attachments.add(new Attachment("ast.txt", astString));
    }
    if (creationTraces != null) {
      attachments.add(new Attachment("creationTraces.txt", creationTraces));
    }

    throw new RuntimeExceptionWithAttachments(message, attachments.toArray(Attachment.EMPTY_ARRAY));
  }

  private @NotNull String dumpCreationTraces(@NotNull FileElement fileElement) {
    @NonNls StringBuilder traces = new StringBuilder("\nNow " + Thread.currentThread() + "\n");
    traces.append("My creation trace:\n").append(getUserData(CREATION_TRACE));
    traces.append("AST creation traces:\n");
    fileElement.acceptTree(new RecursiveTreeElementWalkingVisitor(fileElement, false) {
      @Override
      public void visitComposite(CompositeElement composite) {
        PsiElement psi = composite.getPsi();
        if (psi != null) {
          traces.append(psi).append("@").append(System.identityHashCode(psi)).append("\n");
          String trace = psi.getUserData(CREATION_TRACE);
          if (trace != null) {
            traces.append(trace).append("\n");
          }
        }
        super.visitComposite(composite);
      }
    });
    return traces.toString();
  }

  @SuppressWarnings({"NonConstantStringShouldBeStringBuffer", "StringConcatenationInLoop"})
  private ASTNode notBoundInExistingAst(@NotNull PsiFileImpl file, @NotNull FileElement treeElement) {
    StubRecoveryService.scheduleReindexing(file, StubRecoveryExtraStep.DROP_PSI_CACHES,
                                          StubRecoveryExtraStep.SAVE_DOCUMENT, StubRecoveryExtraStep.REPARSE_FILE);
    @NonNls String message = "file=" + file + "; tree=" + treeElement;
    PsiElement each = this;
    while (each != null) {
      message += "\n each of class " + each.getClass() + "; valid=" + each.isValid();
      if (each instanceof StubBasedPsiElementBase) {
        message += "; ref=" + ((StubBasedPsiElementBase<?>)each).mySubstrateRef;
        each = ((StubBasedPsiElementBase<?>)each).getParentByStub();
      }
      else {
        if (each instanceof PsiFile) {
          message += "; same file=" + (each == file) + "; current tree= " + file.getTreeElement() + "; stubTree=" + file.getStubTree() + "; physical=" + file.isPhysical();
        }
        break;
      }
    }
    StubElement<?> eachStub = getStub();
    while (eachStub != null) {
      message += "\n each stub " + (eachStub instanceof PsiFileStubImpl ? ((PsiFileStubImpl<?>)eachStub).getDiagnostics() : eachStub);
      eachStub = eachStub.getParentStub();
    }

    if (ourTraceStubAstBinding) {
      message += dumpCreationTraces(treeElement);
    }
    throw new AssertionError(message);
  }

  /**
   * Don't invoke this method, it's public for implementation reasons.
   */
  @ApiStatus.Internal
  public final void setNode(@NotNull ASTNode node) {
    setSubstrateRef(SubstrateRef.createAstRef(node));
  }

  /**
   * Don't invoke this method, it's public for implementation reasons.
   */
  @ApiStatus.Internal
  public final void setSubstrateRef(@NotNull SubstrateRef substrateRef) {
    PsiVersionedField.set(SUBSTRATE_REF, this, myCreationVersion, substrateRef);
  }

  @Override
  @ApiStatus.Internal
  public void liveVersionChanged(long minVersion) {
    super.liveVersionChanged(minVersion);
    if (mySubstrateRef instanceof VersionedPayloadMap) {
      PsiVersionedField.cleanUp(SUBSTRATE_REF, this, myCreationVersion, minVersion);
    }
  }

  @Override
  public @NotNull Language getLanguage() {
    return myElementType.getLanguage();
  }

  @Override
  public @NotNull PsiFile getContainingFile() {
    try {
      return getSubstrateRef().getContainingFile();
    }
    catch (PsiInvalidElementAccessException e) {
      if (PsiInvalidElementAccessException.getInvalidationTrace(this) != null) {
        throw new PsiInvalidElementAccessException(this, e);
      }
      throw e;
    }
  }

  @Override
  public boolean isWritable() {
    return getContainingFile().isWritable();
  }

  @Override
  public boolean isValid() {
    ProgressManager.checkCanceled();
    return getSubstrateRef().isValid();
  }

  @Override
  public PsiManagerEx getManager() {
    Project project = ProjectCoreUtil.theOnlyOpenProject();
    if (project != null) {
      return PsiManagerEx.getInstanceEx(project);
    }
    return (PsiManagerEx)getContainingFile().getManager();
  }

  @Override
  public @NotNull Project getProject() {
    Project project = ProjectCoreUtil.theOnlyOpenProject();
    if (project != null) {
      return project;
    }
    return getContainingFile().getProject();
  }

  @Override
  public boolean isPhysical() {
    return getContainingFile().isPhysical();
  }

  @Override
  public PsiElement getContext() {
    T stub = getStub();
    if (stub != null) {
      if (!(stub instanceof PsiFileStub)) {
        return stub.getParentStub().getPsi();
      }
    }
    return super.getContext();
  }

  /**
   * Please consider using {@link #getParent()} instead, because this method can return different results before and after AST is loaded.
   * @return a PSI element taken from parent stub (if present) or parent AST node.
   */
  protected final PsiElement getParentByStub() {
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    final StubElement<?> stub = (StubElement<?>)ref.getStub();
    if (stub != null) {
      ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
      return stub.getParentStub().getPsi();
    }

    ASTNode node = getNode(ref, version);
    PsiElement parent = SharedImplUtil.getParent(node, version);
    if (parent == null || !(node instanceof TreeElement)) {
      ProgressIndicatorProvider.checkCanceled();
    }
    return parent;
  }

  /**
   * @return the parent of this element. Uses stub hierarchy if possible, but might cause an expensive switch to AST
   * if the parent stub doesn't correspond to the parent AST node.
   */
  @Override
  public PsiElement getParent() {
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null && !((ObjectStubBase<?>)stub).isDangling()) {
      ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
      return stub.getParentStub().getPsi();
    }

    ASTNode node = getNode(ref, version);
    if (node instanceof TreeElement) {
      TreeElement treeElement = (TreeElement)node;
      long treeVersion = treeElement.isVersioned() ? version : -1;
      CompositeElement parent = treeElement.getTreeParentVersioned(treeVersion);
      if (parent != null) {
        return parent.getPsiVersioned(version);
      }
      ProgressIndicatorProvider.checkCanceled();
      return null;
    }
    ProgressIndicatorProvider.checkCanceled();
    return SourceTreeToPsiMap.treeElementToPsi(node.getTreeParent());
  }

  /**
   * @deprecated implement and use {{@link com.intellij.psi.StubBasedPsiElement#getIElementType()}} instead.
   *             Use {@link #getElementTypeImpl)} to access {@link #myElementType}.
   *
   */
  @Deprecated
  public @NotNull IStubElementType getElementType() {
    if (!(myElementType instanceof IStubElementType)) {
      throw new ClassCastException("Don't use #getElementType method. It is deprecated.\n" +
                                   "Implement and use #getIElementType with the help of #getElementTypeImpl.\n" +
                                   "Not a stub type: " + myElementType + " in " + getClass());
    }
    return (IStubElementType<?, ?>)myElementType;
  }

  /**
   * Can't be renamed to `getIElementType`. It breaks compilation of this class's inheritors written in Kotlin.
   */
  @SuppressWarnings("unused")
  protected final @NotNull IElementType getElementTypeImpl() {
    return myElementType;
  }

  /**
   * Note: for most clients (where the logic doesn't crucially differ for stub and AST cases), {@link #getGreenStub()} should be preferred.
   * @return the stub that this element is built upon, or null if the element is currently AST-based. The latter can happen
   * if the file text was loaded from the very beginning, or if it was loaded via {@link #getNode()} on this or any other element
   * in the containing file.
   */
  public @Nullable T getStub() {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    //noinspection unchecked
    return (T)getSubstrateRef().getStub();
  }

  /**
   * Like {@link #getStub()}, but can return a non-null value after the element has been switched to AST. Can be used
   * to retrieve the information which is cheaper to get from a stub than by tree traversal.
   * <p>
   * Implementation note: green stub is erased in the files that are changed after they had been switched to AST mode.
   * So it is recommended to cache long computations performed in AST mode.
   *
   * @see PsiFileImpl#getGreenStub()
   */
  public final @Nullable T getGreenStub() {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    //noinspection unchecked
    return (T)getSubstrateRef().getGreenStub();
  }

  /**
   * @see #getRequiredStubOrPsiChild(IElementType, Class)
   * @see #getStubOrPsiChild(IElementType, Class)
   *
   * @return a child of the specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public final @Nullable PsiElement getStubOrPsiChild(@NotNull IElementType elementType) {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null) {
      StubElement<?> element = stub.findChildStubByElementType(elementType);
      if (element != null) {
        return element.getPsi();
      }
    }
    else {
      ASTNode childNode = getNode(ref, version).findChildByType(elementType);
      if (childNode != null) {
        return childNode.getPsi();
      }
    }
    return null;
  }

  /**
   * @return a not-null child of the specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public final @NotNull PsiElement getRequiredStubOrPsiChild(@NotNull IElementType elementType) {
    PsiElement child = getStubOrPsiChild(elementType);
    if (child == null) {
      throw new IllegalStateException("Cannot find child of " + elementType + " in " + this);
    }
    return child;
  }

  /**
   * @return a not-null child of the specified type and class, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public final <Psi extends PsiElement> @Nullable Psi getStubOrPsiChild(@NotNull IElementType elementType, @NotNull Class<Psi> psiClass) {
    PsiElement child = getStubOrPsiChild(elementType);
    return psiClass.cast(child);
  }

  public final <Psi extends PsiElement> @NotNull Psi getRequiredStubOrPsiChild(@NotNull IElementType elementType,
                                                                               @NotNull Class<Psi> psiClass) {
    PsiElement child = getRequiredStubOrPsiChild(elementType);
    return psiClass.cast(child);
  }

  /**
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public final <Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull IElementType elementType, @NotNull ArrayFactory<? extends Psi> f) {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null) {
      //noinspection unchecked
      return (Psi[])stub.getChildrenByType(elementType, f);
    }
    else {
      final ASTNode[] nodes = SharedImplUtil.getChildrenOfType(getNode(ref, version), elementType);
      Psi[] psiElements = f.create(nodes.length);
      for (int i = 0; i < nodes.length; i++) {
        //noinspection unchecked
        psiElements[i] = (Psi)nodes[i].getPsi();
      }
      return psiElements;
    }
  }

  /**
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public final <Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull IElementType elementType, Psi @NotNull [] array) {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null) {
      //noinspection unchecked
      return (Psi[])stub.getChildrenByType(elementType, array);
    }
    else {
      final ASTNode[] nodes = SharedImplUtil.getChildrenOfType(getNode(ref, version), elementType);
      Psi[] psiElements = ArrayUtil.newArray(ArrayUtil.getComponentType(array), nodes.length);
      for (int i = 0; i < nodes.length; i++) {
        //noinspection unchecked
        psiElements[i] = (Psi)nodes[i].getPsi();
      }
      return psiElements;
    }
  }

  /**
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public <Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull TokenSet filter, Psi @NotNull [] array) {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null) {
      //noinspection unchecked
      return (Psi[])stub.getChildrenByType(filter, array);
    }
    else {
      final ASTNode[] nodes = getNode(ref, version).getChildren(filter);
      Psi[] psiElements = ArrayUtil.newArray(ArrayUtil.getComponentType(array), nodes.length);
      for (int i = 0; i < nodes.length; i++) {
        //noinspection unchecked
        psiElements[i] = (Psi)nodes[i].getPsi();
      }
      return psiElements;
    }
  }

  /**
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  public <Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull TokenSet filter, @NotNull ArrayFactory<? extends Psi> f) {
    ProgressIndicatorProvider.checkCanceled(); // Hope, this is called often
    long version = InternalPsiVersioning.getCurrentPsiVersion();
    SubstrateRef ref = getSubstrateRef(version);
    //noinspection unchecked
    T stub = (T)ref.getGreenStub();
    if (stub != null) {
      //noinspection unchecked
      return (Psi[])stub.getChildrenByType(filter, f);
    }
    else {
      final ASTNode[] nodes = getNode(ref, version).getChildren(filter);
      Psi[] psiElements = f.create(nodes.length);
      for (int i = 0; i < nodes.length; i++) {
        //noinspection unchecked
        psiElements[i] = (Psi)nodes[i].getPsi();
      }
      return psiElements;
    }
  }

  /**
   * @return a first ancestor of specified type, in stub hierarchy (if this element is currently stub-based) or AST hierarchy (otherwise).
   */
  protected @Nullable <E extends PsiElement> E getStubOrPsiParentOfType(@NotNull Class<E> parentClass) {
    T stub = getStub();
    if (stub != null) {
      //noinspection unchecked
      return (E)stub.getParentStubOfType(parentClass);
    }
    return PsiTreeUtil.getParentOfType(this, parentClass);
  }

  @Override
  protected Object clone() {
    final StubBasedPsiElementBase<?> copy = (StubBasedPsiElementBase<?>)super.clone();
    ASTNode node = getNode();
    copy.myCreationVersion = InternalPsiVersioning.getCurrentPsiVersion();
    copy.mySubstrateRef = SubstrateRef.createAstRef(node);
    return copy;
  }

  /**
   * @return a child of the specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   * @deprecated use {@link #getStubOrPsiChild(IElementType)} instead
   */
  @Deprecated
  public @Nullable <Psi extends PsiElement> Psi getStubOrPsiChild(@NotNull IStubElementType<? extends StubElement, Psi> elementType) {
    //noinspection unchecked
    return (Psi)getStubOrPsiChild((IElementType)elementType);
  }

  /**
   * @return a not-null child of the specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   * @deprecated Use {@link #getRequiredStubOrPsiChild(IElementType)} or {@link #getRequiredStubOrPsiChild(IElementType, Class)}
   */
  @Deprecated
  public final @NotNull <S extends StubElement<?>, Psi extends PsiElement> Psi getRequiredStubOrPsiChild(@NotNull IStubElementType<S, Psi> elementType) {
    return (Psi)getRequiredStubOrPsiChild((IElementType)elementType);
  }

  /**
   * @deprecated use {@link #getStubOrPsiChildren(IElementType, ArrayFactory)} instead
   *
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   */
  @Deprecated
  public final <S extends StubElement<?>, Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull IStubElementType<S, ? extends Psi> elementType, @NotNull ArrayFactory<? extends Psi> f) {
    return getStubOrPsiChildren((IElementType)elementType, f);
  }

  /**
   * @return children of specified type, taken from stubs (if this element is currently stub-based) or AST (otherwise).
   * @deprecated use {@link #getStubOrPsiChildren(IElementType, PsiElement[])}
   */
  @Deprecated
  public final <S extends StubElement<?>, Psi extends PsiElement> Psi @NotNull [] getStubOrPsiChildren(@NotNull IStubElementType<S, ? extends Psi> elementType, Psi @NotNull [] array) {
    return getStubOrPsiChildren((IElementType)elementType, array);
  }
}
