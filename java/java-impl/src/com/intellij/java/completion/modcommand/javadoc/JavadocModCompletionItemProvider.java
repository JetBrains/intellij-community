// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.completion.modcommand.javadoc;

import com.intellij.codeInsight.ModNavigatorTailType;
import com.intellij.codeInsight.completion.AllClassesGetter;
import com.intellij.codeInsight.completion.CompletionUtil;
import com.intellij.codeInsight.completion.CompletionUtilCore;
import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.completion.scope.JavaCompletionProcessor;
import com.intellij.codeInsight.editorActions.wordSelection.DocTagSelectioner;
import com.intellij.codeInsight.javadoc.JavaDocFragmentAnchorCacheKt;
import com.intellij.codeInsight.javadoc.JavaDocFragmentData;
import com.intellij.codeInsight.javadoc.SnippetMarkup;
import com.intellij.codeInsight.lookup.AutoCompletionPolicy;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInspection.InspectionProfile;
import com.intellij.codeInspection.SuppressionUtilCore;
import com.intellij.codeInspection.javaDoc.JavadocDeclarationInspection;
import com.intellij.codeInspection.javaDoc.MissingJavadocInspection;
import com.intellij.icons.AllIcons;
import com.intellij.java.completion.modcommand.ClassReferenceCompletionItem;
import com.intellij.java.syntax.parser.JavaKeywords;
import com.intellij.lang.ASTNode;
import com.intellij.lang.Language;
import com.intellij.modcommand.ModPsiUpdater;
import com.intellij.modcompletion.CommonCompletionItem;
import com.intellij.modcompletion.ModCompletionItem;
import com.intellij.modcompletion.ModCompletionItemPresentation;
import com.intellij.modcompletion.ModCompletionItemProvider;
import com.intellij.modcompletion.ModCompletionResult;
import com.intellij.modcompletion.PsiUpdateCompletionItem;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Conditions;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.MarkupText;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.patterns.PsiElementPattern;
import com.intellij.patterns.PsiJavaPatterns;
import com.intellij.pom.java.JavaFeature;
import com.intellij.profile.codeInspection.InspectionProjectProfileManager;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaDocTokenType;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiJavaDocumentedElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaReference;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.TokenType;
import com.intellij.psi.filters.TrueFilter;
import com.intellij.psi.impl.JavaConstantExpressionEvaluator;
import com.intellij.psi.impl.source.javadoc.PsiDocParamRef;
import com.intellij.psi.javadoc.JavadocManager;
import com.intellij.psi.javadoc.JavadocTagInfo;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocFragmentName;
import com.intellij.psi.javadoc.PsiDocTag;
import com.intellij.psi.javadoc.PsiDocToken;
import com.intellij.psi.javadoc.PsiInlineDocTag;
import com.intellij.psi.javadoc.PsiSnippetAttribute;
import com.intellij.psi.javadoc.PsiSnippetAttributeList;
import com.intellij.psi.javadoc.PsiSnippetAttributeValue;
import com.intellij.psi.javadoc.PsiSnippetDocTagValue;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.util.InheritanceUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.util.SystemProperties;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.StringTokenizer;

import static com.intellij.patterns.PlatformPatterns.psiElement;
import static com.intellij.patterns.StandardPatterns.string;

@NotNullByDefault
public final class JavadocModCompletionItemProvider implements ModCompletionItemProvider, DumbAware {

  private static final @NlsSafe String[] SNIPPET_ATTRIBUTES =
    {PsiSnippetAttribute.CLASS_ATTRIBUTE, PsiSnippetAttribute.FILE_ATTRIBUTE, PsiSnippetAttribute.LANG_ATTRIBUTE,
      PsiSnippetAttribute.REGION_ATTRIBUTE, PsiSnippetAttribute.ID_ATTRIBUTE};
  private static final @NonNls String VALUE_TAG = "value";
  public static final PsiElementPattern.Capture<PsiElement> THROWS_TAG_EXCEPTION =
    psiElement().inside(psiElement(PsiDocTag.class).withName(string().oneOf(JavaKeywords.THROWS, "exception")));

  private static final CommonCompletionItem.InsertionAwareUpdateHandler PARAM_DESCRIPTION_INSERT_HANDLER =
    (completionStart, updater, context) -> {
      if (context.insertionCharacter() != Lookup.REPLACE_SELECT_CHAR) return;

      PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());
      PsiDocTag docTag = PsiTreeUtil.findElementOfClassAtOffset(updater.getPsiFile(), completionStart, PsiDocTag.class, false);
      if (docTag != null) {
        Document document = updater.getDocument();
        int tagEnd = DocTagSelectioner.getDocTagRange(docTag, document.getCharsSequence(), 0).getEndOffset();
        int tail = updater.getCaretOffset();
        if (tail < tagEnd) {
          document.deleteString(tail, tagEnd);
        }
      }
    };

  private static final PsiElementPattern<?, ?> SNIPPET_ATTRIBUTE_NAME =
    psiElement(PsiDocToken.class).withElementType(JavaDocTokenType.DOC_TAG_ATTRIBUTE_NAME).inside(psiElement(PsiSnippetAttribute.class));

  private static final PsiElementPattern<?, ?> SNIPPET_ATTRIBUTE_VALUE = psiElement(PsiSnippetAttributeValue.class);

  @Override
  public void provideItems(CompletionContext context, ModCompletionResult sink) {
    if (context.isBasic()) {
      if (completeTagsName(context, sink)) return;
      if (completeDocComment(context, sink)) return;
      completeSnippetAttributesName(context, sink);
      completeSnippetAttributesValue(context, sink);
      completeCommentData(context, sink);
    }
    if (context.isSmart()) {
      completeExceptions(context, sink);
    }
  }

  private static void completeExceptions(CompletionContext context, ModCompletionResult sink) {
    if (!(THROWS_TAG_EXCEPTION.accepts(context.element()))) return;

    final PsiElement element = context.getPosition();
    final PsiMethod method = PsiTreeUtil.getContextOfType(element, PsiMethod.class, true);
    if (method != null) {
      final Set<PsiClass> throwsSet = new HashSet<>();
      for (PsiClassType ref : method.getThrowsList().getReferencedTypes()) {
        final PsiClass exception = ref.resolve();
        if (exception != null && throwsSet.add(exception)) {

          sink.accept(new ClassReferenceCompletionItem(exception).withTail(ModNavigatorTailType.humbleSpaceBeforeWordType()));
        }
      }
    }
  }

  /// @return Whether to stop completing
  private static boolean completeDocComment(CompletionContext context, ModCompletionResult sink) {
    if (!(PsiJavaPatterns.psiElement().inside(PsiDocComment.class).accepts(context.element()))) return false;

    final PsiElement position = context.getPosition();

    if (isStartOfMarkdownComment(position)) {
      PsiJavaDocumentedElement owner = ((PsiDocComment)position.getParent()).getOwner();
      if (owner != null) {
        JavadocMarkdownTemplateCompletionItem documentationElement = new JavadocMarkdownTemplateCompletionItem(owner);
        if (documentationElement.isAvailable()) {
          sink.accept(documentationElement);
          // Unusual early return, but only the template should be shown
          return false;
        }
      }
    }

    boolean isArg = PsiJavaPatterns.psiElement().afterLeaf("(").accepts(position);
    PsiDocTag tag = PsiTreeUtil.getParentOfType(position, PsiDocTag.class);
    boolean shouldStop = false;

    final PsiReference ref = position.getContainingFile().findReferenceAt(context.getOffset() - context.prefix().length());
    PsiElement refElement = ref == null ? null : ref.getElement();
    if (refElement instanceof PsiDocParamRef) {
      PrefixMatcher matcher = context.matcher()
        .cloneWithPrefix(refElement.getText().substring(0, context.getOffset() - refElement.getTextRange().getStartOffset()));
      for (PsiNamedElement param : getParametersToSuggest(PsiTreeUtil.getParentOfType(position, PsiDocComment.class))) {
        if (matcher.prefixMatches(nameForParamTag(param))) {
          sink.accept(
            new CommonCompletionItem(nameForParamTag(param)).withObject(param).withPriority(param instanceof PsiTypeParameter ? 0 : 1));
        }
      }
    }
    else if (ref instanceof PsiJavaReference reference) {
      shouldStop = true;

      boolean onlyConstants = !isArg && tag != null && tag.getName().equals(VALUE_TAG);
      for (PsiUpdateCompletionItem<?> item : completeJavadocReference(position, reference)) {
        if (onlyConstants) {
          if (!(item.contextObject() instanceof PsiField field)) continue;
          if (!(field.hasModifierProperty(PsiModifier.STATIC) && field.getInitializer() != null &&
                JavaConstantExpressionEvaluator.computeConstantExpression(field.getInitializer(), false) != null)) {
            continue;
          }
        }
        if (isArg) {
          if (item instanceof CommonCompletionItem commonCompletionItem) {
            item = commonCompletionItem.withAutoCompletionPolicy(AutoCompletionPolicy.NEVER_AUTOCOMPLETE);
          }
          else if (item instanceof ClassReferenceCompletionItem classReferenceCompletionItem) {
            item = classReferenceCompletionItem.withAutoCompletionPolicy(AutoCompletionPolicy.NEVER_AUTOCOMPLETE);
          }
        }
        sink.accept(item);
      }
    }
    else if (position.getParent() instanceof PsiDocFragmentName docFragmentName) {
      final PsiElement scope = docFragmentName.getScope();
      if (scope != null) {
        for (JavaDocFragmentData anchor : JavaDocFragmentAnchorCacheKt.getJavaDocFragments(position.getProject(), scope)) {
          sink.accept(new CommonCompletionItem(anchor.getName()).withPresentation(
            new ModCompletionItemPresentation(MarkupText.plainText(anchor.getName())).withMainIcon(() -> AllIcons.Nodes.Related)));
        }
      }
    }
    if (tag != null && "author".equals(tag.getName())) {
      sink.accept(new CommonCompletionItem(SystemProperties.getUserName()));
    }
    return shouldStop;
  }

  /// Auto-completes code tags, parameter descriptions and Markdown template
  private static void completeCommentData(CompletionContext context, ModCompletionResult sink) {
    if (!(psiElement(JavaDocTokenType.DOC_COMMENT_DATA).accepts(context.element()))) return;

    PsiElement position = context.getPosition();
    if (isStartOfMarkdownComment(position)) return;

    final PsiParameter param = getDocTagParam(position.getParent());
    if (param != null) {
      suggestSimilarParameterDescriptions(context, sink, param);
    }

    if (!(position.getParent() instanceof PsiInlineDocTag)) {
      suggestLinkWrappingVariants(context, sink);
    }

    suggestCodeLiterals(context, sink);
    
    boolean forceInlineTags = position.getParent() instanceof PsiDocTag &&
                              !(position.getPrevSibling() instanceof PsiDocToken token &&
                                token.getTokenType() == JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS);

    suggestTags(context, sink, forceInlineTags);
  }

  /// Auto-completes snippet attribute values, such as "java" in the `lang` attribute.
  private static void completeSnippetAttributesValue(CompletionContext context, ModCompletionResult sink) {
    if (!(SNIPPET_ATTRIBUTE_VALUE.accepts(context.element()))) return;
    PsiSnippetAttributeValue value = (PsiSnippetAttributeValue)context.getPosition();
    if (!(value.getParent() instanceof PsiSnippetAttribute attribute)) return;
    if (!(attribute.getParent() instanceof PsiSnippetAttributeList list)) return;
    if (!(list.getParent() instanceof PsiSnippetDocTagValue snippet)) return;

    boolean alreadyQuoted = value.getText().startsWith("\"");
    switch (attribute.getName()) {
      case PsiSnippetAttribute.REGION_ATTRIBUTE -> {
        SnippetMarkup markup = SnippetMarkup.fromSnippet(snippet);
        if (markup != null) {
          for (String region : markup.getRegions()) {
            getAttributeValue(sink, region, alreadyQuoted);
          }
        }
      }
      case PsiSnippetAttribute.LANG_ATTRIBUTE -> {
        for (Language language : Language.getRegisteredLanguages()) {
          String id = language.getID();
          if (id.equals("JAVA")) id = "java";
          getAttributeValue(sink, id, alreadyQuoted);
        }
      }
    }
  }

  private static void getAttributeValue(ModCompletionResult sink, String id, boolean alreadyQuoted) {
    sink.accept(makeCaseInsensitive((!alreadyQuoted && !StringUtil.isJavaIdentifier(id))
                                    ? new CommonCompletionItem('"' + id + '"').addLookupString(id)
                                    : new CommonCompletionItem(id)));
  }

  /// @return An approximation of a case-insensitive completion item
  private static CommonCompletionItem makeCaseInsensitive(CommonCompletionItem item) {
    return item.addLookupString(item.mainLookupString().toLowerCase(Locale.ROOT))
      .addLookupString(item.mainLookupString().toUpperCase(Locale.ROOT));
  }

  /// Auto-completes snippet attribute names like `lang` and `region`
  private static void completeSnippetAttributesName(CompletionContext context, ModCompletionResult sink) {
    if (!((context.element().getParent().getParent() instanceof PsiSnippetAttributeList list) &&
          SNIPPET_ATTRIBUTE_NAME.accepts(context.element()))) {
      return;
    }

    for (@NlsSafe String attribute : SNIPPET_ATTRIBUTES) {
      if (list.getAttribute(attribute) == null) {
        sink.accept(new CommonCompletionItem(attribute).withTail(ModNavigatorTailType.equalsType())
                      .withPresentation(MarkupText.plainText(attribute).concat("=", MarkupText.Kind.GRAYED)));
      }
    }
  }

  /// Autocomplete javadoc tag names
  ///
  /// @return `true` if the completion should stop here
  private static boolean completeTagsName(CompletionContext context, ModCompletionResult sink) {
    if (!(PsiJavaPatterns.psiElement(JavaDocTokenType.DOC_TAG_NAME).accepts(context.element()))) return false;

    final PsiElement position = context.getPosition();
    final boolean isInline = position.getContext() instanceof PsiInlineDocTag;
    final List<String> ret = getTags(position, isInline);

    for (String s : ret) {
      sink.accept(isInline
                  ? new CommonCompletionItem(s).withAdditionalUpdater(new InlineInsert())
                  : new CommonCompletionItem(s).withTail(ModNavigatorTailType.insertSpaceType()));
    }

    return true;
  }

  private static List<String> getTags(PsiElement position, boolean isInline) {
    final PsiDocComment comment = PsiTreeUtil.getParentOfType(position, PsiDocComment.class);
    assert comment != null;
    JavadocTagInfo[] infos = getTagInfos(position, comment);
    final List<String> ret = new ArrayList<>();
    for (JavadocTagInfo info : infos) {
      String tagName = info.getName();
      if (tagName.equals(SuppressionUtilCore.SUPPRESS_INSPECTIONS_TAG_NAME)) continue;
      if (isInline != info.isInline() &&
          !(PsiUtil.isAvailable(JavaFeature.JAVADOC_INLINE_RETURN_TAG, comment) && tagName.equals("return"))) {
        continue;
      }
      if (addSpecialTags(ret, comment, tagName)) {
        ret.add(tagName);
      }
    }

    InspectionProfile inspectionProfile = InspectionProjectProfileManager.getInstance(position.getProject()).getCurrentProfile();
    JavadocDeclarationInspection inspection =
      (JavadocDeclarationInspection)inspectionProfile.getUnwrappedTool(JavadocDeclarationInspection.SHORT_NAME, position);
    if (inspection != null) {
      final StringTokenizer tokenizer = new StringTokenizer(inspection.ADDITIONAL_TAGS, ", ");
      while (tokenizer.hasMoreTokens()) {
        ret.add(tokenizer.nextToken());
      }
    }
    return ret;
  }

  private static void suggestTags(CompletionContext context, ModCompletionResult sink, boolean forceInlineTag) {
    PsiElement position = context.element();
    TextRange rangeBefore = new TextRange(position.getTextRange().getStartOffset(), context.getOffset());
    boolean hasOpeningBrace = rangeBefore.isEmpty() && position.getPrevSibling() != null && position.getPrevSibling().textMatches("{");

    boolean isInline =
      hasOpeningBrace || forceInlineTag || !context.element().getContainingFile().getFileDocument().getText(rangeBefore).isBlank();
    List<String> tags = getTags(position, isInline);
    for (String tag : tags) {
      sink.accept(isInline
                  ? new CommonCompletionItem((hasOpeningBrace ? "@" + tag : "{@" + tag + "}")).withAdditionalUpdater(new InlineInsert())
                  : new CommonCompletionItem("@" + tag).withTail(ModNavigatorTailType.insertSpaceType()));
    }
  }

  private static void suggestLinkWrappingVariants(CompletionContext context, ModCompletionResult sink) {
    PsiElement position = context.element();
    PrefixMatcher matcher =
      context.matcher().cloneWithPrefix(CompletionUtil.findJavaIdentifierPrefix(context.getPosition(), context.getOffset()));

    int prefixStart = context.getOffset() - matcher.getPrefix().length() - position.getTextRange().getStartOffset();
    String text = position.getText();
    LinkFormat linkFormat = linkFormatFor(position);

    String completionPrefix = CompletionUtil.findJavaIdentifierPrefix(position, context.getOffset());
    String prefix = StringUtil.trimEnd(context.prefix(), completionPrefix);
    
    if (prefixStart > 0 && text.charAt(prefixStart - 1) == '#') {
      int classNameStart = findClassNameStart(text, prefixStart - 1);
      String mockCommentPrefix = "/** {@link ";
      String mockText = mockCommentPrefix + text.substring(classNameStart) + "}*/";
      PsiDocComment mockComment = JavaPsiFacade.getElementFactory(position.getProject()).createDocCommentFromText(mockText, position);
      PsiJavaReference ref = (PsiJavaReference)mockComment.findReferenceAt(mockCommentPrefix.length() + prefixStart - classNameStart);
      assert ref != null : mockText;

      for (PsiUpdateCompletionItem<?> item : completeJavadocReference(ref.getElement(), ref)) {
        sink.accept(new JavadocLinkCompletionItem<>(item, linkFormat, prefix));
      }
    }
    else if (!matcher.getPrefix().isEmpty()) {
      AllClassesGetter.processJavaClasses(
        context, context.matcher().cloneWithPrefix(completionPrefix), context.getInvocationCount() == 1,
        aClass -> sink.accept(new JavadocLinkCompletionItem<>(new ClassReferenceCompletionItem(aClass), linkFormat, prefix)));
    }
  }

  private static List<PsiUpdateCompletionItem<?>> completeJavadocReference(PsiElement position, PsiJavaReference ref) {
    JavaCompletionProcessor
      processor =
      new JavaCompletionProcessor(position, TrueFilter.INSTANCE, JavaCompletionProcessor.Options.CHECK_NOTHING, Conditions.alwaysTrue());
    ref.processVariants(processor);
    return ContainerUtil.map(processor.getResults(), (completionResult) -> {
      PsiUpdateCompletionItem<?> item = createReferenceCompletionItem(completionResult.getElement());
      return item;
    });
  }

  private static PsiUpdateCompletionItem<?> createReferenceCompletionItem(Object element) {
    return switch (element) {
      case PsiMethod method -> JavadocCompletionUtil.createMethodItem(method);
      case PsiField field -> JavadocCompletionUtil.createFieldItem(field);
      case PsiClass psiClass -> new ClassReferenceCompletionItem(psiClass);
      // In practice, not sure what element falls here
      default -> new CommonCompletionItem(element.toString());
    };
  }

  // TODO (mbo) should I create a mk variant of this method ?
  private static void suggestCodeLiterals(CompletionContext context, ModCompletionResult sink) {
    PsiElement parent = context.element().getParent();
    if ((parent instanceof PsiInlineDocTag tag && !"code".equals(tag.getName())) || context.matcher().getPrefix().isEmpty()) {
      return;
    }

    for (String keyword : ContainerUtil.ar("null", "true", "false")) {
      @NlsSafe String tagText = "{@code " + keyword + "}";
      sink.accept(parent instanceof PsiInlineDocTag
                  ? new CommonCompletionItem(keyword)
                  : new CommonCompletionItem(keyword).withPresentation(MarkupText.plainText(tagText))
                    .withAdditionalUpdater((completionStart, updater, _) -> updater.getDocument()
                      .replaceString(completionStart, updater.getCaretOffset(), tagText)));
    }
  }

  private static JavadocTagInfo[] getTagInfos(PsiElement position, PsiDocComment comment) {
    PsiElement parent = comment.getContext();
    if (parent instanceof PsiJavaFile file && PsiPackage.PACKAGE_INFO_FILE.equals(file.getName())) {
      final String packageName = file.getPackageName();
      parent = JavaPsiFacade.getInstance(position.getProject()).findPackage(packageName);
    }
    return JavadocManager.getInstance(position.getProject()).getTagInfos(parent);
  }

  /// @return true if simple tag (without parameter) should be added as well
  private static boolean addSpecialTags(List<? super String> result, PsiDocComment comment, String tagName) {
    if ("author".equals(tagName)) {
      result.add(tagName + " " + SystemProperties.getUserName());
      return true;
    }

    if ("param".equals(tagName)) {
      List<PsiNamedElement> parameters = getParametersToSuggest(comment);
      for (PsiNamedElement parameter : parameters) {
        result.add(tagName + " " + nameForParamTag(parameter));
      }
      return !parameters.isEmpty();
    }

    if ("see".equals(tagName)) {
      PsiMember member = PsiTreeUtil.getParentOfType(comment, PsiMember.class);
      if (member instanceof PsiClass aClass) {
        InheritanceUtil.processSupers(aClass, false, psiClass -> {
          String name = psiClass.getQualifiedName();
          if (StringUtil.isNotEmpty(name) && !CommonClassNames.JAVA_LANG_OBJECT.equals(name)) {
            result.add("see " + name);
          }
          return true;
        });
      }
    }
    return true;
  }

  /// {@return parameters without an associated `@param` tag}
  private static @Unmodifiable List<PsiNamedElement> getParametersToSuggest(PsiDocComment comment) {
    List<PsiNamedElement> allParams = PsiDocParamRef.getAllParameters(comment);
    PsiDocTag[] tags = comment.getTags();
    return ContainerUtil.filter(allParams, param -> !MissingJavadocInspection.hasTagForParameter(tags, param));
  }

  private static String nameForParamTag(PsiNamedElement param) {
    String name = param.getName();
    return param instanceof PsiTypeParameter ? "<" + name + ">" : name;
  }

  private static boolean isStartOfMarkdownComment(PsiElement element) {
    return isStartOfMarkdownComment(element, true);
  }

  /// Returns `true` if the element *(considered to be the element at the caret position)*
  /// is at the start of the Markdown comment.
  ///
  /// An element can be considered at the start of a Markdown comment if:
  /// - The comment is empty (or just spaces)
  /// - The element is part of the children from the comment
  ///
  /// @param element The target element
  /// @param usePreviousNode Whether the tests should be executed on `element` or the node. 
  ///                        Useful for testing against the last bit of text 
  @ApiStatus.Internal
  public static boolean isStartOfMarkdownComment(PsiElement element, boolean usePreviousNode) {
    PsiElement prev = usePreviousNode ? element.getPrevSibling() : element;
    if (prev == null) return false;
    ASTNode prevNode = prev.getNode();
    IElementType prevType = prevNode.getElementType();

    if (!(prev.getParent() instanceof PsiDocComment comment)) return false;
    if (!comment.isMarkdownComment()) return false;
    PsiElement[] children = comment.getChildren();
    if (children.length > 3) return false;
    if (children.length == 1) return true; // There can only be "/{3,+}"

    // The identifier gets merged into the existing comment data (if it exists)
    String elementText = element.getText();
    if (elementText.indexOf(CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED) != 0) return false;
    if (elementText.length() > CompletionUtilCore.DUMMY_IDENTIFIER.length()) return false;

    if (prevType == TokenType.WHITE_SPACE) return true;
    if (prev == comment.getFirstChild()) return true;
    return false;
  }

  /// {@return The `PsiParameter` associated to a `@param` doc tag}
  private static @Nullable PsiParameter getDocTagParam(PsiElement tag) {
    if (tag instanceof PsiDocTag docTag && "param".equals(docTag.getName()) && docTag.getValueElement() instanceof PsiDocParamRef ref) {
      final PsiReference psiReference = ref.getReference();
      PsiElement target = psiReference != null ? psiReference.resolve() : null;
      if (target instanceof PsiParameter parameter) {
        return parameter;
      }
    }
    return null;
  }

  /// {@return the descriptions from documented parameters with the same name and type}
  private static void suggestSimilarParameterDescriptions(CompletionContext context, ModCompletionResult sink, PsiParameter param) {
    final Set<String> descriptions = new HashSet<>();
    context.element().getContainingFile().accept(new PsiRecursiveElementWalkingVisitor() {
      @Override
      public void visitElement(PsiElement element) {
        PsiParameter param1 = getDocTagParam(element);
        if (param1 != null &&
            param1 != param &&
            Objects.equals(param1.getName(), param.getName()) &&
            Comparing.equal(param1.getType(), param.getType())) {
          StringBuilder sb = new StringBuilder();
          for (PsiElement psiElement : ((PsiDocTag)element).getDataElements()) {
            if (psiElement != ((PsiDocTag)element).getValueElement()) {
              sb.append(psiElement.getText());
            }
          }
          String text = sb.toString().trim();
          if (text.contains(" ")) {
            descriptions.add(text);
          }
        }

        super.visitElement(element);
      }
    });
    for (String description : descriptions) {
      sink.accept(new CommonCompletionItem(description).withPriority(1.0).withAdditionalUpdater(PARAM_DESCRIPTION_INSERT_HANDLER));
    }
  }

  public static int findClassNameStart(CharSequence text, int sharpOffset) {
    int offset = sharpOffset;
    while (offset > 0 && isQualifiedNamePart(text.charAt(offset - 1))) {
      offset--;
    }
    return offset;
  }

  private static boolean isQualifiedNamePart(char c) {
    return c == '.' || Character.isJavaIdentifierPart(c);
  }

  /// The delimiters a completed javadoc reference has to be wrapped into: `prefix + reference + suffix`.
  public record LinkFormat(String prefix, String suffix) {
  }

  /// Returns the link syntax the comment enclosing `element` supports: a `[reference]` reference link
  /// in Markdown comments (see JEP 467), the `{@link reference}` inline tag in traditional ones.
  private static LinkFormat linkFormatFor(PsiElement element) {
    PsiDocComment comment = PsiTreeUtil.getParentOfType(element, PsiDocComment.class, false);
    return comment != null && comment.isMarkdownComment() ? new LinkFormat("[", "]") : new LinkFormat("{@link ", "}");
  }

  /// Inline insertion of javadoc tags.
  private static class InlineInsert implements CommonCompletionItem.InsertionAwareUpdateHandler {
    private static final Set<String> INLINE_TAGS_WITH_PARAMETER =
      Set.of("link", "linkplain", "code", "return", "literal", "value", "index", "summary");
    private static final @NonNls String LINK_TAG = "link";

    @Override
    public void update(int completionStart, ModPsiUpdater updater, ModCompletionItem.InsertionContext context) {
      String inserted = updater.getDocument().getCharsSequence().subSequence(completionStart, updater.getCaretOffset()).toString();
      PsiElement completionElement = updater.getPsiFile().findElementAt(completionStart);
      PsiDocTag completionTag = PsiTreeUtil.getParentOfType(completionElement, PsiDocTag.class);

      assert completionTag != null;
      String tagName = completionTag.getName();

      boolean hasParameter = INLINE_TAGS_WITH_PARAMETER.contains(tagName);
      if (hasParameter) {
        int offset = updater.getCaretOffset();
        if (inserted.endsWith("}")) {
          offset--;
        }
        if (context.insertionCharacter() != ' ') {
          updater.getDocument().insertString(offset, " ");
          updater.moveCaretTo(offset + 1);
        }
      }

      if (context.insertionCharacter() == Lookup.REPLACE_SELECT_CHAR) {
        PsiDocumentManager.getInstance(updater.getProject()).commitDocument(updater.getDocument());

        final int offset = updater.getCaretOffset();
        final PsiElement element = updater.getPsiFile().findElementAt(offset - 1);
        PsiDocTag tag = PsiTreeUtil.getParentOfType(element, PsiDocTag.class);
        assert tag != null;

        for (PsiElement child = tag.getFirstChild(); child != null; child = child.getNextSibling()) {
          if (PsiDocToken.isDocToken(child, JavaDocTokenType.DOC_INLINE_TAG_END)) return;
        }

        final String name = tag.getName();

        final CharSequence chars = updater.getDocument().getCharsSequence();
        final int currentOffset = updater.getCaretOffset();
        if (chars.charAt(currentOffset) == '}') {
          updater.moveCaretTo(offset + 1);
        }
        else if (chars.charAt(currentOffset + 1) == '}' && chars.charAt(currentOffset) == ' ') {
          updater.moveCaretTo(offset + 2);
        }
        else if (name.equals(LINK_TAG)) {
          updater.getDocument().insertString(offset, " }");
          updater.moveCaretTo(offset + 1);
        }
        else {
          updater.getDocument().insertString(offset, "}");
          updater.moveCaretTo(offset + 1);
        }
      }
    }
  }

  @Override
  public boolean isEnabled() {
    return true;
  }

}
