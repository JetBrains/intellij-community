// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.psi.impl.statements.typedef;

import com.intellij.lang.ASTNode;
import com.intellij.psi.PsiElement;
import com.intellij.psi.stubs.IStubElementType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.lang.lexer.GroovyTokenTypes;
import org.jetbrains.plugins.groovy.lang.parser.GroovyStubElementTypes;
import org.jetbrains.plugins.groovy.lang.psi.GroovyElementVisitor;
import org.jetbrains.plugins.groovy.lang.psi.api.statements.typedef.GrInterfaceDefinition;
import org.jetbrains.plugins.groovy.lang.psi.stubs.GrTypeDefinitionStub;

/**
 * @author Dmitry.Krasilschikov
 */
public class GrInterfaceDefinitionImpl extends GrTypeDefinitionImpl implements GrInterfaceDefinition {

  GrInterfaceDefinitionImpl(GrTypeDefinitionStub stub, IStubElementType nodeType) {
    super(stub, nodeType);
  }

  public GrInterfaceDefinitionImpl(GrTypeDefinitionStub stub) {
    super(stub, GroovyStubElementTypes.INTERFACE_TYPE_DEFINITION);
  }

  public GrInterfaceDefinitionImpl(@NotNull ASTNode node) {
    super(node);
  }

  @Override
  public String toString() {
    return "Interface definition";
  }

  @Override
  public boolean isInterface() {
    return true;
  }

  @Override
  public @NotNull PsiElement getNameIdentifierGroovy() {
    return getNameIdentifierAfter(GroovyTokenTypes.kINTERFACE);
  }

  @Override
  public void accept(@NotNull GroovyElementVisitor visitor) {
    visitor.visitInterfaceDefinition(this);
  }
}
