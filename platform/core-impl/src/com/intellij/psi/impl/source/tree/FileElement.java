// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.psi.impl.source.tree;

import com.intellij.lang.ASTNode;
import com.intellij.lang.FCTSBackedLighterAST;
import com.intellij.lang.FileASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.LighterAST;
import com.intellij.lang.LighterASTNode;
import com.intellij.lang.TreeBackedLighterAST;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.util.StackOverflowPreventedException;
import com.intellij.psi.AbstractFileViewProvider;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.StubBuilder;
import com.intellij.psi.impl.PsiManagerEx;
import com.intellij.psi.impl.source.CharTableImpl;
import com.intellij.psi.impl.source.PsiFileImpl;
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning;
import com.intellij.psi.impl.source.tree.mvcc.PsiVersionedField;
import com.intellij.psi.stubs.LanguageStubDefinition;
import com.intellij.psi.stubs.LanguageStubDescriptor;
import com.intellij.psi.stubs.LightLanguageStubDefinition;
import com.intellij.psi.stubs.StubElementFactory;
import com.intellij.psi.stubs.StubElementRegistryService;
import com.intellij.psi.tree.IElementType;
import com.intellij.util.CharTable;
import com.intellij.util.containers.VarHandleWrapper;
import com.intellij.util.diff.FlyweightCapableTreeStructure;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

public class FileElement extends LazyParseableElement implements FileASTNode {
  public static final FileElement[] EMPTY_ARRAY = new FileElement[0];
  private static final Logger LOG = Logger.getInstance(FileElement.class);
  private static final VarHandleWrapper myStubbedSpineAccessor = VarHandleWrapper.getFactory().create(FileElement.class, "myStubbedSpine", Object.class);
  private volatile CharTable myCharTable = new CharTableImpl();
  private volatile boolean myDetached;
  /**
   * A versioned reference to {@link AstSpine}.
   * @see #doSetMyStubbedSpine
   * @see #doGetMyStubbedSpine
   */
  private volatile @Nullable Object myStubbedSpine = null;

  @Override
  protected PsiElement createPsiNoLock() {
    return myDetached ? null : super.createPsiNoLock();
  }

  /**
   * Reports an error when {@code file} is not the PSI file of this file element in the current PSI version.
   * <p>
   * A reader in {@code freezePsiVersion} at version V cannot see the PSI file that a reader at a newer version stored.
   * So the frozen reader can create a second PSI file.
   * Code must not use that PSI file at a newer version, because the readers of that version get the other PSI file.
   * <p>
   * The method checks the PSI of this file element and the root of the view provider.
   * A second root of a view provider has its own file element, so the check of the file element alone does not find it.
   * The roots of a view provider are versioned also when this file element is not.
   * <p>
   * The check reads the PSI version several times.
   * So do not call it on a path that runs for each PSI element, for example the resolution of a spine ref.
   */
  @ApiStatus.Internal
  public void assertPsiIdentity(@NotNull PsiFile file) {
    if (!InternalPsiVersioning.isVersionedSyntaxTreeEnabled()) {
      return;
    }
    if (isVersioned()) {
      PsiElement cached = getCachedPsi();
      if (cached != null && cached != file) {
        LOG.error(new IllegalStateException(
          "Another PSI file wraps " + this + " in the PSI version " + InternalPsiVersioning.getCurrentPsiVersion() +
          ": used " + file + "@" + System.identityHashCode(file) + ", cached " + cached + "@" + System.identityHashCode(cached) +
          ". A PSI file from a frozen PSI version is used at a newer version."));
      }
    }
    FileViewProvider viewProvider = file.getViewProvider();
    if (!(viewProvider instanceof AbstractFileViewProvider)) {
      return;
    }
    PsiFile root = ((AbstractFileViewProvider)viewProvider).getCachedPsi(file.getLanguage());
    if (root != null && root != file) {
      LOG.error(new IllegalStateException(
        "The view provider has another root for " + file.getLanguage() + ": used " + file + "@" + System.identityHashCode(file) +
        ", cached " + root + "@" + System.identityHashCode(root) +
        ". A PSI file from a frozen PSI version is used at a newer version."));
    }
  }

  public void detachFromFile() {
    myDetached = true;
    clearPsi();
  }

  @Override
  public @NotNull CharTable getCharTable() {
    return myCharTable;
  }

  @Override
  public @NotNull LighterAST getLighterAST() {
    if (!isParsed()) {
      LightLanguageStubDefinition lightStubFactory = getLightStubFactory();
      if (lightStubFactory != null) {
        FlyweightCapableTreeStructure<@NotNull LighterASTNode> structure = lightStubFactory.parseContentsLight(this);
        return new FCTSBackedLighterAST(getCharTable(), structure);
      }
    }
    return new TreeBackedLighterAST(this);
  }

  private @Nullable LightLanguageStubDefinition getLightStubFactory() {
    Language language = getElementType().getLanguage();
    LanguageStubDescriptor stubDescriptor = StubElementRegistryService.getInstance().getStubDescriptor(language);
    if (stubDescriptor == null) {
      return null;
    }

    LanguageStubDefinition stubDefinition = stubDescriptor.getStubDefinition();
    if (!(stubDefinition instanceof LightLanguageStubDefinition)) {
      return null;
    }

    return (LightLanguageStubDefinition)stubDefinition;
  }

  public FileElement(@NotNull IElementType type, CharSequence text) {
    super(type, text);
  }

  @Override
  public PsiManagerEx getManager() {
    CompositeElement treeParent = getTreeParent();
    if (treeParent != null) return treeParent.getManager();
    PsiElement psi = getPsi();
    if (psi == null) throw PsiInvalidElementAccessException.createByNode(this, null);
    return (PsiManagerEx)psi.getManager();
  }

  @Override
  public ASTNode copyElement() {
    PsiFileImpl psiElement = (PsiFileImpl)getPsi();
    PsiFileImpl psiElementCopy = (PsiFileImpl)psiElement.copy();
    return psiElementCopy.getTreeElement();
  }

  public void setCharTable(@NotNull CharTable table) {
    myCharTable = table;
  }

  @Override
  @ApiStatus.Internal
  protected void postClone(@NotNull CompositeElement origin) {
    super.postClone(origin);
    myStubbedSpineAccessor.setVolatile(this, null);
  }

  private void doSetMyStubbedSpine(long version, @Nullable AstSpine spine) {
    if (version == -1) {
      this.myStubbedSpine = spine;
    }
    else {
      PsiVersionedField.set(myStubbedSpineAccessor, this, creationVersion, version, spine);
    }
  }

  private @Nullable AstSpine doGetMyStubbedSpine(long version) {
    if (version == -1) {
      return (AstSpine)this.myStubbedSpine;
    }
    else {
      return (AstSpine)getVersionedField(this.myStubbedSpine, version);
    }
  }

  @Override
  @ApiStatus.Internal
  public void liveVersionChanged(long minVersion) {
    super.liveVersionChanged(minVersion);
    cleanUpVersionedField(myStubbedSpineAccessor, myStubbedSpine, minVersion);
  }

  @Override
  public void clearCaches() {
    super.clearCaches();
    doSetMyStubbedSpine(getVersionForReading(), null);
  }

  @ApiStatus.Internal
  public final @NotNull AstSpine getStubbedSpine() {
    return getOrCalcStubbedSpine(getVersionForReading());
  }

  /**
   * Does the same as {@link #getStubbedSpine()}, but does not read the current PSI version again.
   *
   * @param psiVersion the current PSI version, which the caller has already read
   */
  @ApiStatus.Internal
  public final @NotNull AstSpine getStubbedSpine(long psiVersion) {
    return getOrCalcStubbedSpine(isVersioned() ? psiVersion : -1);
  }

  private @NotNull AstSpine getOrCalcStubbedSpine(long version) {
    AstSpine result = doGetMyStubbedSpine(version);
    if (result == null) {
      PsiFileImpl file = (PsiFileImpl)getPsi();
      LanguageStubDescriptor descriptor = file.getStubDescriptor();
      if (descriptor == null) return AstSpine.EMPTY_SPINE;

      result = RecursionManager.doPreventingRecursion(file, false, () -> {
        return new AstSpine(calcStubbedDescendants(descriptor.getStubDefinition().getBuilder()));
      });

      if (result == null) {
        throw new StackOverflowPreventedException("Endless recursion prevented");
      }
      doSetMyStubbedSpine(version, result);
    }
    return result;
  }

  private List<CompositeElement> calcStubbedDescendants(StubBuilder builder) {
    List<CompositeElement> result = new ArrayList<>();
    result.add(this);

    acceptTree(new RecursiveTreeElementWalkingVisitor(this) {
      @Override
      public void visitComposite(CompositeElement node) {
        CompositeElement parent = node.getTreeParent();
        if (parent != null && builder.skipChildProcessingWhenBuildingStubs(parent, node)) {
          return;
        }

        IElementType type = node.getElementType();
        StubElementFactory<?, ?> factory = StubElementRegistryService.getInstance().getStubFactory(type);
        if (factory != null && factory.shouldCreateStub(node)) {
          result.add(node);
        }

        super.visitNode(node);
      }
    });
    return result;
  }

}
