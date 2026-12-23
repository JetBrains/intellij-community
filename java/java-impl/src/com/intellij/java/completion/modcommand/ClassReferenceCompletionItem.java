// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand;

import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.ModNavigatorTailType;
import com.intellij.codeInsight.completion.AllClassesGetter;
import com.intellij.codeInsight.completion.JavaCompletionUtil;
import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.PsiUpdateCompletionItem;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Iconable;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiImportStatementBase;
import com.intellij.psi.PsiImportStaticStatement;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.psi.impl.source.codeStyle.ImportHelper;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocTag;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtilCore;
import com.siyeh.ig.psiutils.JavaDeprecationUtils;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Set;

@NotNullByDefault
public final class ClassReferenceCompletionItem extends PsiUpdateCompletionItem<PsiClass> implements JavaTypeCompletionItem {
  private final @Nullable String myQualifiedName;
  private final @Nullable String myForcedPresentableName;
  @NlsSafe private final String myPackageDisplayName;
  private final PsiSubstitutor mySubstitutor;
  private final double myPriority;
  private final boolean myIndicateAnonymous;
  private final AutoCompletionPolicy myPolicy;
  private final ModNavigatorTailType myTail;
  private volatile @Nullable Boolean myDeprecated;

  private ClassReferenceCompletionItem(PsiClass psiClass, PsiSubstitutor substitutor, @Nullable String forcedPresentableName,
                                       AutoCompletionPolicy policy, ModNavigatorTailType tail, double priority,
                                       boolean indicateAnonymous) {
    super(Objects.requireNonNullElseGet(forcedPresentableName, () -> Objects.requireNonNull(psiClass.getName())), psiClass);
    myQualifiedName = psiClass.getQualifiedName();
    myForcedPresentableName = forcedPresentableName;
    myPackageDisplayName = PsiFormatUtil.getPackageDisplayName(psiClass);
    mySubstitutor = substitutor;
    myPriority = priority;
    myIndicateAnonymous = indicateAnonymous;
    myPolicy = policy;
    myTail = tail;
  }
  
  public ClassReferenceCompletionItem(PsiClass psiClass) {
    this(psiClass, PsiSubstitutor.EMPTY, null, AutoCompletionPolicy.SETTINGS_DEPENDENT, ModNavigatorTailType.noneType(), 0, false);
  }

  @Override
  public Set<@NlsSafe String> additionalLookupStrings() {
    return myForcedPresentableName == null ? Set.of() : Set.of(myForcedPresentableName);
  }

  @Override
  public ClassReferenceCompletionItem withPresentableName(@Nullable String forcedPresentableName) {
    return new ClassReferenceCompletionItem(contextObject(), mySubstitutor, forcedPresentableName, myPolicy, myTail, myPriority, myIndicateAnonymous);
  }
  
  public ClassReferenceCompletionItem withSubstitutor(PsiSubstitutor substitutor) {
    return new ClassReferenceCompletionItem(contextObject(), substitutor, myForcedPresentableName, myPolicy, myTail, myPriority, myIndicateAnonymous);
  }

  @Override
  public ClassReferenceCompletionItem withPriority(double priority) {
    return new ClassReferenceCompletionItem(contextObject(), mySubstitutor, myForcedPresentableName, myPolicy, myTail, priority,
                                            myIndicateAnonymous);
  }

  @Override
  public ClassReferenceCompletionItem indicateAnonymous() {
    return new ClassReferenceCompletionItem(contextObject(), mySubstitutor, myForcedPresentableName, myPolicy, myTail, myPriority, true);
  }

  @Override
  public PsiType getType() {
    return JavaPsiFacade.getElementFactory(contextObject().getProject()).createType(contextObject(), mySubstitutor);
  }

  @Override
  public double priority() {
    return myPriority;
  }

  public PsiSubstitutor getSubstitutor() {
    return mySubstitutor;
  }

  @Override
  public AutoCompletionPolicy autoCompletionPolicy() {
    return myPolicy;
  }

  public ClassReferenceCompletionItem withAutoCompletionPolicy(AutoCompletionPolicy policy) {
    return new ClassReferenceCompletionItem(contextObject(), mySubstitutor, myForcedPresentableName, policy, myTail, myPriority,
                                            myIndicateAnonymous);
  }

  public ClassReferenceCompletionItem withTail(ModNavigatorTailType tail) {
    return new ClassReferenceCompletionItem(contextObject(), mySubstitutor, myForcedPresentableName, myPolicy, tail, myPriority,
                                            myIndicateAnonymous);
  }

  @Override
  public void update(ActionContext actionContext, InsertionContext insertionContext, ModPsiUpdater updater) {
    if (!contextObject().isValid()) return;
    PsiDocumentManager manager = PsiDocumentManager.getInstance(updater.getProject());
    Document document = updater.getDocument();
    manager.commitDocument(document);
    if (!processInImport(updater) && !processJavaDoc(actionContext.selection().getStartOffset(), updater)) {
      AllClassesGetter.tryShorten(updater.getPsiFile(), updater, contextObject());
    }
    if (myTail.isApplicableForCompletionCharacter(insertionContext.insertionCharacter())) {
      manager.commitDocument(document);
      manager.doPostponedOperationsAndUnblockDocument(document);
      myTail.processTail(updater, updater.getCaretOffset());
    }
  }

  private boolean processJavaDoc(int startOffset, ModPsiUpdater updater) {
    PsiFile file = updater.getPsiFile();
    int offset = updater.getCaretOffset();
    PsiElement position = file.findElementAt(offset - 1);
    PsiJavaCodeReferenceElement ref = position != null && position.getParent() instanceof PsiJavaCodeReferenceElement codeRef ?
                                      codeRef : null;
    String qname = myQualifiedName;
    if (qname != null && PsiTreeUtil.getParentOfType(position, PsiDocComment.class, false) != null &&
        (ref == null || !ref.isQualified()) &&
        shouldInsertFqnInJavadoc(file)) {
      updater.getDocument().replaceString(startOffset, offset, qname);
      return true;
    }

    return ref != null && PsiTreeUtil.getParentOfType(position, PsiDocTag.class) != null && ref.isReferenceTo(contextObject());
  }

  private boolean shouldInsertFqnInJavadoc(PsiFile file) {
    return switch (JavaCodeStyleSettings.getInstance(file).CLASS_NAMES_IN_JAVADOC) {
      case JavaCodeStyleSettings.FULLY_QUALIFY_NAMES_ALWAYS -> true;
      case JavaCodeStyleSettings.FULLY_QUALIFY_NAMES_IF_NOT_IMPORTED -> file instanceof PsiJavaFile javaFile && myQualifiedName != null &&
                                                                        !ImportHelper.isAlreadyImported(javaFile, myQualifiedName);
      default -> false;
    };
  }

  private boolean processInImport(ModPsiUpdater updater) {
    int offset = updater.getCaretOffset();
    PsiFile file = updater.getPsiFile();
    PsiImportStatementBase importStatement = PsiTreeUtil.findElementOfClassAtOffset(file, offset - 1, PsiImportStatementBase.class, false);
    if (importStatement == null) return false;
    PsiJavaCodeReferenceElement ref = PsiTreeUtil.findElementOfClassAtOffset(file, offset - 1, PsiJavaCodeReferenceElement.class, false);
    Document document = updater.getDocument();
    if (myQualifiedName != null && (ref == null || !myQualifiedName.equals(ref.getCanonicalText()))) {
      int start = JavaCompletionUtil.findQualifiedNameStart(offset, document);
      document.replaceString(start, offset, myQualifiedName);
    }
    if (importStatement instanceof PsiImportStaticStatement) {
      //context.setAddCompletionChar(false);
      document.insertString(offset, ".");
      updater.moveCaretTo(offset + 1);
    }
    return true;
  }

  @Override
  public ModCompletionItemPresentation presentation() {
    String name = getName();
    PsiClass psiClass = contextObject();
    String tailText = (myIndicateAnonymous && psiClass.hasModifierProperty(PsiModifier.ABSTRACT) ? "{...}" : "") + " " + myPackageDisplayName;
    if (mySubstitutor == PsiSubstitutor.EMPTY && psiClass.getTypeParameters().length > 0) {
      String separator = "," + (showSpaceAfterComma(psiClass) ? " " : "");
      tailText = "<" + StringUtil.join(psiClass.getTypeParameters(), PsiTypeParameter::getName, separator) + ">" + tailText;
    }
    MarkupText mainText = MarkupText.builder()
      .append(name, isDeprecated() ? MarkupText.Kind.STRIKEOUT : MarkupText.Kind.NORMAL)
      .append(tailText, MarkupText.Kind.GRAYED).build();
    return new ModCompletionItemPresentation(mainText)
      .withMainIcon(() -> psiClass.getIcon(Registry.is("ide.completion.show.visibility.icon") ? Iconable.ICON_FLAG_VISIBILITY : 0));
  }

  /**
   * The item looks for the deprecation of the class at the first call and keeps the answer.
   * The sort of the items asks for the presentation of an item in each comparison, and the lookup reads annotations.
   * The item takes no lock. A thread that waits for a lock cannot see a cancellation, and it keeps its read access.
   * Two threads can thus make the first lookup at the same time. They get the same answer.
   */
  private boolean isDeprecated() {
    Boolean deprecated = myDeprecated;
    if (deprecated == null) {
      deprecated = JavaDeprecationUtils.isDeprecated(contextObject(), null);
      myDeprecated = deprecated;
    }
    return deprecated;
  }

  @NlsSafe
  private String getName() {
    if (myForcedPresentableName != null) {
      return myForcedPresentableName;
    }

    PsiClass psiClass = contextObject();
    String name = PsiUtilCore.getName(psiClass);

    if (mySubstitutor != PsiSubstitutor.EMPTY) {
      final PsiTypeParameter[] params = psiClass.getTypeParameters();
      if (params.length > 0) {
        return name + formatTypeParameters(mySubstitutor, params);
      }
    }

    return StringUtil.notNullize(name);
  }

  @Nullable String getForcedPresentableName() {
    return myForcedPresentableName;
  }

  private static String formatTypeParameters(final PsiSubstitutor substitutor, final PsiTypeParameter[] params) {
    final boolean space = showSpaceAfterComma(params[0]);
    StringBuilder buffer = new StringBuilder();
    buffer.append("<");
    for(int i = 0; i < params.length; i++){
      final PsiTypeParameter param = params[i];
      final PsiType type = substitutor.substitute(param);
      if(type == null){
        return "";
      }
      if (type instanceof PsiClassType classType && classType.getParameters().length > 0) {
        buffer.append(classType.rawType().getPresentableText()).append("<...>");
      } else {
        buffer.append(type.getPresentableText());
      }

      if(i < params.length - 1) {
        buffer.append(",");
        if (space) {
          buffer.append(" ");
        }
      }
    }
    buffer.append(">");
    return buffer.toString();
  }

  private static boolean showSpaceAfterComma(PsiClass element) {
    return CodeStyle.getLanguageSettings(element.getContainingFile(), JavaLanguage.INSTANCE).SPACE_AFTER_COMMA;
  }

  @Override
  public boolean equals(@Nullable final Object o) {
    if (this == o) return true;
    if (!(o instanceof ClassReferenceCompletionItem that)) return false;
    if (myQualifiedName != null) {
      return myQualifiedName.equals(that.myQualifiedName);
    }
    return Comparing.equal(contextObject(), that.contextObject());
  }

  public @Nullable String getQualifiedName() {
    return myQualifiedName;
  }

  @Override
  public int hashCode() {
    final String s = myQualifiedName;
    return s == null ? 239 : s.hashCode();
  }

}
