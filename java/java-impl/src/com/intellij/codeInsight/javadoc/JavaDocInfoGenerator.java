// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.javadoc;

import com.intellij.CommonBundle;
import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.AnnotationUtil;
import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.documentation.DocumentationManagerProtocol;
import com.intellij.ide.BrowserUtil;
import com.intellij.java.JavaBundle;
import com.intellij.java.syntax.parser.JavaKeywords;
import com.intellij.javadoc.JavadocGeneratorRunProfile;
import com.intellij.lang.ASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.documentation.DefinitionLines;
import com.intellij.lang.documentation.DocumentationMarkup;
import com.intellij.lang.documentation.DocumentationProvider.DocumentationParts;
import com.intellij.lang.documentation.DocumentationSettings.InlineCodeHighlightingMode;
import com.intellij.lang.documentation.QuickDocHighlightingHelper;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.lang.java.JavaDocumentationProvider;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors;
import com.intellij.openapi.editor.HighlighterColors;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsScheme;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkVersion;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.text.Strings;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.JavaFeature;
import com.intellij.psi.CommonClassNames;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.JavaDocTokenType;
import com.intellij.psi.JavaElementVisitor;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiAnnotationOwner;
import com.intellij.psi.PsiAnonymousClass;
import com.intellij.psi.PsiArrayInitializerExpression;
import com.intellij.psi.PsiArrayType;
import com.intellij.psi.PsiCapturedWildcardType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiCompiledFile;
import com.intellij.psi.PsiConstantEvaluationHelper;
import com.intellij.psi.PsiDeconstructionList;
import com.intellij.psi.PsiDeconstructionPattern;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiDisjunctionType;
import com.intellij.psi.PsiDocCommentOwner;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiEllipsisType;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileSystemItem;
import com.intellij.psi.PsiIdentifier;
import com.intellij.psi.PsiIntersectionType;
import com.intellij.psi.PsiJavaCodeReferenceElement;
import com.intellij.psi.PsiJavaDocumentedElement;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaModule;
import com.intellij.psi.PsiJavaModuleReference;
import com.intellij.psi.PsiJavaModuleReferenceElement;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiKeyword;
import com.intellij.psi.PsiLambdaExpression;
import com.intellij.psi.PsiLiteralExpression;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiModifierList;
import com.intellij.psi.PsiModifierListOwner;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiNewExpression;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.PsiPackageStatement;
import com.intellij.psi.PsiParameter;
import com.intellij.psi.PsiParameterList;
import com.intellij.psi.PsiPattern;
import com.intellij.psi.PsiPatternVariable;
import com.intellij.psi.PsiPrefixExpression;
import com.intellij.psi.PsiPrimitiveType;
import com.intellij.psi.PsiRecordComponent;
import com.intellij.psi.PsiRecordHeader;
import com.intellij.psi.PsiRecursiveElementWalkingVisitor;
import com.intellij.psi.PsiReference;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.PsiTypeParameter;
import com.intellij.psi.PsiTypeParameterListOwner;
import com.intellij.psi.PsiVariable;
import com.intellij.psi.PsiWhiteSpace;
import com.intellij.psi.PsiWildcardType;
import com.intellij.psi.SyntaxTraverser;
import com.intellij.psi.impl.JavaConstantExpressionEvaluator;
import com.intellij.psi.impl.source.javadoc.PsiDocFormatString;
import com.intellij.psi.impl.source.javadoc.PsiDocMethodOrFieldRef;
import com.intellij.psi.impl.source.javadoc.PsiSnippetDocTagImpl;
import com.intellij.psi.impl.source.tree.ElementType;
import com.intellij.psi.impl.source.tree.JavaDocElementType;
import com.intellij.psi.impl.source.tree.JavaElementType;
import com.intellij.psi.impl.source.tree.LeafPsiElement;
import com.intellij.psi.impl.source.tree.TreeElement;
import com.intellij.psi.javadoc.PsiDocComment;
import com.intellij.psi.javadoc.PsiDocFragmentRef;
import com.intellij.psi.javadoc.PsiDocTag;
import com.intellij.psi.javadoc.PsiDocTagValue;
import com.intellij.psi.javadoc.PsiDocToken;
import com.intellij.psi.javadoc.PsiInlineDocTag;
import com.intellij.psi.javadoc.PsiMarkdownCodeBlock;
import com.intellij.psi.javadoc.PsiMarkdownLink;
import com.intellij.psi.javadoc.PsiMarkdownReferenceLabel;
import com.intellij.psi.javadoc.PsiMarkdownReferenceLink;
import com.intellij.psi.javadoc.PsiSnippetAttribute;
import com.intellij.psi.javadoc.PsiSnippetAttributeList;
import com.intellij.psi.javadoc.PsiSnippetAttributeValue;
import com.intellij.psi.javadoc.PsiSnippetDocTagBody;
import com.intellij.psi.javadoc.PsiSnippetDocTagValue;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.TokenSet;
import com.intellij.psi.util.PropertyUtil;
import com.intellij.psi.util.PsiFormatUtil;
import com.intellij.psi.util.PsiFormatUtilBase;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.containers.ContainerUtil;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import static com.intellij.codeInsight.javadoc.SnippetMarkup.ErrorMarkup;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.Highlight;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.Link;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.LinkType;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.LocationMarkupNode;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.PlainText;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.SnippetVisitor;
import static com.intellij.codeInsight.javadoc.SnippetMarkup.fromElement;

public class JavaDocInfoGenerator {
  private static final Logger LOG = Logger.getInstance(JavaDocInfoGenerator.class);

  @ApiStatus.Internal
  public record InheritDocContext<T>(@Nullable T element, @Nullable InheritDocProvider<T> provider) {}

  @ApiStatus.Internal
  public interface InheritDocProvider<T> {
    @Nullable
    InheritDocContext<T> getInheritDoc(@Nullable PsiDocTagValue target);

    @Nullable
    PsiClass getElement();
  }

  @FunctionalInterface
  @ApiStatus.Internal
  public interface DocTagLocator<T> {
    T find(PsiDocCommentOwner owner, PsiDocComment comment);
  }

  private static final String LINK_TAG = "link";
  private static final String LITERAL_TAG = "literal";
  private static final String CODE_TAG = "code";
  private static final String SYSTEM_PROPERTY_TAG = "systemProperty";
  private static final String LINKPLAIN_TAG = "linkplain";
  private static final String INHERIT_DOC_TAG = "inheritDoc";
  private static final String DOC_ROOT_TAG = "docRoot";
  private static final String VALUE_TAG = "value";
  private static final String INDEX_TAG = "index";
  private static final String SUMMARY_TAG = "summary";
  private static final String SNIPPET_TAG = "snippet";
  private static final String RETURN_TAG = "return";

  static final String BLOCKQUOTE_PRE_PREFIX = "<blockquote><pre>";
  static final String BLOCKQUOTE_PRE_SUFFIX = "</pre></blockquote>";
  private static final String PRE_CODE_PREFIX = "<pre><code>";
  private static final String PRE_CODE_SUFFIX = "</code></pre>";

  private static final @NotNull TokenSet INLINE_TAG_TOKENS = TokenSet.create(JavaDocTokenType.DOC_INLINE_TAG_END,
                                                                             JavaDocTokenType.DOC_INLINE_TAG_START,
                                                                             JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS);

  /**
   * Tags that we know how to render.
   */
  private static final Set<String> ourKnownTags = ContainerUtil.newHashSet(
    "author",
    "version",
    "param",
    "return",
    "deprecated",
    "since",
    "throws",
    "exception",
    "see",
    "serial",
    "serialField",
    "serialData",
    "apiNote",
    "implNote",
    "implSpec"
  );

  private static final Pattern ourWhitespaces = Pattern.compile("[ \\n\\r\\t]+");

  private static final InheritDocProvider<PsiDocTag> ourEmptyProvider = new InheritDocProvider<>() {
    @Override
    public @Nullable InheritDocContext<PsiDocTag> getInheritDoc(@Nullable PsiDocTagValue target) {
      return null;
    }

    @Override
    public @Nullable PsiClass getElement() {
      return null;
    }
  };

  private static final InheritDocProvider<PsiElement[]> ourEmptyElementsProvider = mapProvider(ourEmptyProvider, false);

  private final @NotNull Project myProject;
  private final @Nullable PsiElement myElement;
  private final @NotNull JavaDocHighlightingManager myHighlightingManager;
  private final @Nullable JavaSdkVersion mySdkVersion;

  private final boolean myIsRendered;
  private final boolean myDoHighlightSignatures;
  private final boolean myDoHighlightCodeBlocks;
  private final boolean myDoSemanticHighlightingOfLinks;
  private final float myHighlightingSaturation;

  private boolean myIsSignatureGenerationInProgress;
  private final @NotNull JavaDocInfoPrinter myPrinter;

  private @Nullable List<@Nls String> myDefinitionAnnotations;
  private @Nullable @Nls String myDefinitionDetails;

  public JavaDocInfoGenerator(@NotNull Project project, @Nullable PsiElement element) {
    this(
      project,
      element,
      new JavaDocHighlightingManagerImpl(),
      false,
      true,
      true,
      InlineCodeHighlightingMode.AS_DEFAULT_CODE,
      false,
      1.0F,
      new JavaDocInfoHtmlPrinter());
  }

  public JavaDocInfoGenerator(
    @NotNull Project project,
    @Nullable PsiElement element,
    @NotNull JavaDocHighlightingManager highlightingManager,
    boolean isGenerationForRenderedDoc,
    boolean doHighlightSignatures,
    boolean doHighlightCodeBlocks,
    @NotNull InlineCodeHighlightingMode ignoredInlineCodeBlocksHighlightingMode,
    boolean doSemanticHighlightingOfLinks,
    float highlightingSaturationFactor
  ) {
    this(
      project,
      element,
      highlightingManager,
      isGenerationForRenderedDoc,
      doHighlightSignatures,
      doHighlightCodeBlocks,
      ignoredInlineCodeBlocksHighlightingMode,
      doSemanticHighlightingOfLinks,
      highlightingSaturationFactor,
      new JavaDocInfoHtmlPrinter());
  }

  public JavaDocInfoGenerator(
    @NotNull Project project,
    @Nullable PsiElement element,
    @NotNull JavaDocHighlightingManager highlightingManager,
    boolean isGenerationForRenderedDoc,
    boolean doHighlightSignatures,
    boolean doHighlightCodeBlocks,
    @NotNull InlineCodeHighlightingMode ignoredInlineCodeBlocksHighlightingMode,
    boolean doSemanticHighlightingOfLinks,
    float highlightingSaturationFactor,
    @NotNull JavaDocInfoPrinter printer
  ) {
    myProject = project;
    myElement = element;
    myIsRendered = isGenerationForRenderedDoc;
    myHighlightingManager = highlightingManager;
    myDoHighlightSignatures = doHighlightSignatures;
    myDoHighlightCodeBlocks = doHighlightCodeBlocks;
    myDoSemanticHighlightingOfLinks = doSemanticHighlightingOfLinks;
    myHighlightingSaturation = highlightingSaturationFactor;
    myPrinter = printer;

    Sdk jdk = JavadocGeneratorRunProfile.getSdk(myProject);
    mySdkVersion = jdk == null ? null : JavaSdk.getInstance().getVersion(jdk);
  }

  public boolean isRendered() {
    return myIsRendered;
  }

  public boolean doHighlightSignatures() {
    return myDoHighlightSignatures;
  }

  public boolean doHighlightCodeBlocks() {
    return myDoHighlightCodeBlocks;
  }

  public boolean doSemanticHighlightingOfLinks() {
    return myDoSemanticHighlightingOfLinks;
  }

  public float getHighlightingSaturation() {
    return myHighlightingSaturation;
  }

  public @NotNull JavaDocHighlightingManager getHighlightingManager() {
    return myHighlightingManager;
  }

  protected @NotNull StringBuilder appendStyledSpan(
    boolean doHighlighting,
    @NotNull StringBuilder buffer,
    @NotNull TextAttributes attributes,
    @Nullable String value
  ) {
    return myPrinter.printStylizedText(buffer, doHighlighting, attributes, value, getHighlightingSaturation());
  }

  protected @NotNull StringBuilder appendStyledSpan(
    @NotNull StringBuilder buffer,
    @NotNull TextAttributes attributes,
    @Nullable String value
  ) {
    return appendStyledSpan(doHighlightSignatures(), buffer, attributes, value);
  }

  protected @NotNull String getStyledSpan(boolean doHighlighting, @NotNull TextAttributes attributes, @Nullable String value) {
    return appendStyledSpan(doHighlighting, new StringBuilder(), attributes, value).toString();
  }

  public @NotNull String getHighlightedByLexerAndEncodedAsHtmlCodeSnippet(
    @NotNull Project project,
    @NotNull Language language,
    @Nullable String codeSnippet
  ) {
    return myPrinter.printHighlightedText(new StringBuilder(), true, project, language, codeSnippet, getHighlightingSaturation())
      .toString();
  }

  private static InheritDocProvider<PsiElement[]> mapProvider(InheritDocProvider<PsiDocTag> i, boolean dropFirst) {
    return new InheritDocProvider<>() {
      @Override
      public @Nullable InheritDocContext<PsiElement[]> getInheritDoc(@Nullable PsiDocTagValue target) {
        InheritDocContext<PsiDocTag> inheritDocContext = i.getInheritDoc(target);
        if (inheritDocContext == null || inheritDocContext.element == null) return null;

        PsiElement[] elements;
        PsiElement[] rawElements = inheritDocContext.element.getDataElements();
        if (dropFirst && rawElements.length > 0) {
          elements = new PsiElement[rawElements.length - 1];
          System.arraycopy(rawElements, 1, elements, 0, elements.length);
        }
        else {
          elements = rawElements;
        }

        return new InheritDocContext<>(elements, mapProvider(inheritDocContext.provider, dropFirst));
      }

      @Override
      public @Nullable PsiClass getElement() {
        return i.getElement();
      }
    };
  }

  private static DocTagLocator<PsiDocTag> parameterLocator(int parameterIndex) {
    return (owner, comment) -> {
      if (parameterIndex < 0 || comment == null || !(owner instanceof PsiMethod)) return null;

      PsiParameter[] parameters = ((PsiMethod)owner).getParameterList().getParameters();
      if (parameterIndex >= parameters.length) return null;

      String name = parameters[parameterIndex].getName();
      return getParamTagByName(comment, name);
    };
  }

  private static DocTagLocator<PsiDocTag> typeParameterLocator(int parameterIndex) {
    return (owner, comment) -> {
      if (parameterIndex < 0 || comment == null || !(owner instanceof PsiTypeParameterListOwner)) return null;

      PsiTypeParameter[] parameters = ((PsiTypeParameterListOwner)owner).getTypeParameters();
      if (parameterIndex >= parameters.length) return null;

      String rawName = parameters[parameterIndex].getName();
      if (rawName == null) return null;
      String name = '<' + rawName + '>';
      return getParamTagByName(comment, name);
    };
  }

  private static PsiDocTag getParamTagByName(@NotNull PsiDocComment comment, String name) {
    return getTagByName(comment.findTagsByName("param"), name);
  }

  private static PsiDocTag getTagByName(PsiDocTag @NotNull [] tags, String name) {
    for (PsiDocTag tag : tags) {
      PsiDocTagValue value = tag.getValueElement();
      if (value != null) {
        String text = value.getText();
        if (text != null && text.equals(name)) {
          return tag;
        }
      }
    }

    return null;
  }

  private static DocTagLocator<PsiDocTag> exceptionLocator(@NotNull String name) {
    return (owner, comment) -> {
      if (comment == null) return null;

      for (PsiDocTag tag : getThrowsTags(comment)) {
        PsiDocTagValue value = tag.getValueElement();
        if (value != null) {
          String text = value.getText();
          if (text != null && areWeakEqual(text, name)) {
            return tag;
          }
        }
      }

      return null;
    };
  }


  /// Returns [PsiElement] and string fragment pair for the given relative link, or `null` if it cannot be resolved.
  ///
  /// @see #createReferenceForRelativeLink
  static @Nullable Pair<PsiElement, @Nullable String> getElementForRelativeLink(@NotNull String relativeLink,
                                                                                @NotNull PsiElement contextElement) {
    String fragment = null;
    int hashPosition = relativeLink.indexOf('#');
    if (hashPosition >= 0) {
      fragment = relativeLink.substring(hashPosition + 1);
      relativeLink = relativeLink.substring(0, hashPosition);
    }

    PsiElement targetElement;
    if (relativeLink.isEmpty()) {
      targetElement = contextElement instanceof PsiField || contextElement instanceof PsiMethod ?
                      ((PsiMember)contextElement).getContainingClass() : contextElement;
    }
    else {
      if (!(StringUtil.endsWithIgnoreCase(relativeLink, ".htm") || StringUtil.endsWithIgnoreCase(relativeLink, ".html"))) {
        return null;
      }
      relativeLink = relativeLink.substring(0, relativeLink.lastIndexOf('.'));

      String packageName = getPackageName(contextElement);
      if (packageName == null) return null;

      Couple<String> pathWithPackage = removeParentReferences(relativeLink, packageName);
      if (pathWithPackage == null) return null;
      relativeLink = pathWithPackage.first;
      packageName = pathWithPackage.second;

      relativeLink = relativeLink.replace('/', '.');

      String qualifiedTargetName = packageName.isEmpty() ? relativeLink : packageName + '.' + relativeLink;
      JavaPsiFacade javaPsiFacade = JavaPsiFacade.getInstance(contextElement.getProject());
      targetElement = "package-summary".equals(StringUtil.getShortName(qualifiedTargetName))
                      ? javaPsiFacade.findPackage(StringUtil.getPackageName(qualifiedTargetName))
                      : javaPsiFacade.findClass(qualifiedTargetName, contextElement.getResolveScope());
    }
    if (targetElement == null) return null;

    if (fragment != null && targetElement instanceof PsiClass) {
      if (fragment.indexOf('-') >= 0 || fragment.indexOf('(') >= 0) {
        for (PsiMethod method : ((PsiClass)targetElement).getMethods()) {
          Set<String> signatures = JavaDocumentationProvider.getHtmlMethodSignatures(method, null);
          if (signatures.contains(fragment)) {
            targetElement = method;
            fragment = null;
            break;
          }
        }
      }
      else {
        for (PsiField field : ((PsiClass)targetElement).getFields()) {
          if (fragment.equals(field.getName())) {
            targetElement = field;
            fragment = null;
            break;
          }
        }
      }
    }
    return Pair.create(targetElement, fragment);
  }
  
  
  /**
   * Converts a relative link into {@link DocumentationManagerProtocol#PSI_ELEMENT_PROTOCOL PSI_ELEMENT_PROTOCOL}-type link if possible.
   */
  public static @Nullable String createReferenceForRelativeLink(@NotNull String relativeLink, @NotNull PsiElement contextElement) {
    Pair<PsiElement, @Nullable String> pair = getElementForRelativeLink(relativeLink, contextElement);
    if (pair == null) return null;

    StringBuilder builder = new StringBuilder();
    builder.append(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL);
    builder.append(JavaDocUtil.getReferenceText(pair.first.getProject(), pair.first));
    if (pair.second != null) {
      builder.append(DocumentationManagerProtocol.PSI_ELEMENT_PROTOCOL_REF_SEPARATOR).append(pair.second);
    }
    return builder.toString();
  }

  static @Nullable String resolveRelativeFileLink(@NotNull String relativeLink, @Nullable URL baseUrl) {
    if (baseUrl == null || relativeLink.isEmpty() || relativeLink.startsWith("#") || BrowserUtil.isAbsoluteURL(relativeLink)) {
      return null;
    }
    try {
      //noinspection deprecation
      return new URL(baseUrl, relativeLink).toExternalForm();
    }
    catch (MalformedURLException e) {
      LOG.debug(e);
      return null;
    }
  }

  /**
   * Takes a pair of strings representing a relative path and a package name, and returns corresponding pair, where path is stripped of
   * leading ../ elements, and package name adjusted correspondingly. Returns {@code null} if there are more ../ elements than package
   * components.
   */
  private static @Nullable Couple<String> removeParentReferences(String path, String packageName) {
    while (path.startsWith("../")) {
      if (packageName.isEmpty()) return null;
      int dotPos = packageName.lastIndexOf('.');
      packageName = dotPos < 0 ? "" : packageName.substring(0, dotPos);
      path = path.substring(3);
    }
    return Couple.of(path, packageName);
  }

  private static String getPackageName(PsiElement element) {
    String packageName = null;
    if (element instanceof PsiPackage pkg) {
      packageName = pkg.getQualifiedName();
    }
    else {
      PsiFile file = element.getContainingFile();
      if (file instanceof PsiClassOwner classOwner) {
        packageName = classOwner.getPackageName();
      }
    }
    return packageName;
  }

  public boolean generateDocInfoCore(StringBuilder buffer, boolean generatePrologue) {
    if (myElement instanceof PsiTypeParameter parameter) {
      generateTypeParameterJavaDoc(buffer, parameter, generatePrologue);
    }
    else if (myElement instanceof PsiClass cls) {
      generateClassJavaDoc(buffer, cls, generatePrologue);
    }
    else if (myElement instanceof PsiMethod method) {
      generateMethodJavaDoc(buffer, method, generatePrologue);
    }
    else if (myElement instanceof PsiPatternVariable var) {
      generatePatternVariableJavaDoc(buffer, generatePrologue, var);
    }
    else if (myElement instanceof PsiParameter parameter) {
      generateMethodParameterJavaDoc(buffer, parameter, generatePrologue);
    }
    else if (myElement instanceof PsiField field) {
      generateFieldJavaDoc(buffer, field, generatePrologue);
    }
    else if (myElement instanceof PsiRecordComponent component) {
      generateRecordComponentJavaDoc(buffer, generatePrologue, component);
    }
    else if (myElement instanceof PsiVariable var) {
      generateVariableJavaDoc(buffer, var, generatePrologue);
    }
    else if (myElement instanceof PsiDirectory dir) {
      PsiPackage aPackage = JavaDirectoryService.getInstance().getPackage(dir);
      if (aPackage == null) return false;
      generatePackageJavaDoc(buffer, aPackage, generatePrologue);
    }
    else if (myElement instanceof PsiPackage pkg) {
      generatePackageJavaDoc(buffer, pkg, generatePrologue);
    }
    else if (myElement instanceof PsiPackageStatement psiPackage) {
      PsiPackage aPackage = JavaPsiFacade.getInstance(myProject).findPackage(psiPackage.getPackageName());
      if (aPackage == null) return false;
      generatePackageJavaDoc(buffer, aPackage, generatePrologue);
    }
    else if (myElement instanceof PsiJavaModule module) {
      generateModuleJavaDoc(buffer, module, generatePrologue);
    }
    else {
      return false;
    }

    return true;
  }

  private void generateRecordComponentJavaDoc(StringBuilder buffer, boolean generatePrologue, @NotNull PsiRecordComponent recordComponent) {
    if (generatePrologue) generatePrologue(buffer);
    generateVariableDefinition(buffer, recordComponent, true);

    if (!(recordComponent.getParent() instanceof PsiRecordHeader recordHeader)) return;
    int recordIndex = ArrayUtil.indexOf(recordHeader.getRecordComponents(), recordComponent);
    PsiClass recordClass = recordComponent.getContainingClass();
    if (recordClass == null) return;
    String recordComponentJavadoc = getRecordComponentJavadocFromParameterTag(recordIndex, recordClass);
    if (recordComponentJavadoc != null) {
      myPrinter.printContentStart(buffer).append(recordComponentJavadoc);
      myPrinter.printContentEnd(buffer);
    }
  }

  private void generatePatternVariableJavaDoc(StringBuilder buffer, boolean generatePrologue, @NotNull PsiPatternVariable variable) {
    if (generatePrologue) generatePrologue(buffer);
    generateVariableDefinition(buffer, variable, true);

    String docForPattern = getDocForPattern(variable);
    if (docForPattern != null) {
      myPrinter.printContentStart(buffer).append(docForPattern);
      myPrinter.printContentEnd(buffer);
    }
  }

  private @Nullable String getDocForPattern(@NotNull PsiPatternVariable variable) {
    PsiPattern pattern = variable.getPattern();
    PsiElement parent = pattern.getParent();
    if (!(parent instanceof PsiDeconstructionList deconstructionList)) return null;
    PsiPattern[] components = deconstructionList.getDeconstructionComponents();
    int index = ArrayUtil.indexOf(components, pattern);
    PsiDeconstructionPattern deconstructionPattern = (PsiDeconstructionPattern)parent.getParent();
    PsiTypeElement typeElement = deconstructionPattern.getTypeElement();
    PsiType deconstructionType = typeElement.getType();
    PsiClass recordClass = PsiUtil.resolveClassInClassTypeOnly(deconstructionType);
    if (recordClass == null) return null;
    return getRecordComponentJavadocFromParameterTag(index, recordClass);
  }

  private @Nullable String getRecordComponentJavadocFromParameterTag(int recordComponentIndex, @NotNull PsiClass recordClass) {
    PsiRecordComponent[] recordComponents = recordClass.getRecordComponents();
    if (recordComponents.length <= recordComponentIndex) return null;
    PsiRecordComponent recordComponent = recordComponents[recordComponentIndex];
    PsiDocComment classComment = preProcessDocComment(recordClass.getDocComment());
    String recordComponentName = recordComponent.getName();
    if (classComment == null) return null;
    PsiDocTag tag = getParamTagByName(classComment, recordComponentName);
    if (tag == null) return null;
    PsiElement[] elements = dataElementWithSpaces(tag);
    if (elements.length == 0) return null;
    String text = elements[0].getText();
    StringBuilder buffer = new StringBuilder();
    generateValue(buffer, new ParamInfo(recordComponentName, tag, ourEmptyProvider), elements, text);
    return buffer.toString();
  }

  public @NlsSafe String generateSignature(PsiElement element) {
    StringBuilder buf = new StringBuilder();
    if (element instanceof PsiClass cls) {
      if (generateClassSignature(buf, cls, SignaturePlace.ToolTip)) return null;
    }
    else if (element instanceof PsiField field) {
      generateFieldSignature(buf, field, SignaturePlace.ToolTip);
    }
    else if (element instanceof PsiMethod method) {
      generateMethodSignature(buf, method, SignaturePlace.ToolTip);
    }
    return buf.toString();
  }

  public @Nls @Nullable String generateDocInfo(List<@NlsSafe String> docURLs) {
    @Nls StringBuilder buffer = new StringBuilder();

    generatePrologue(buffer);

    String containerInfo = generateContainerInfo(myElement);
    if (containerInfo != null) {
      buffer.append(containerInfo);
    }

    if (!generateDocInfoCore(buffer, false)) {
      return null;
    }

    if (docURLs != null) {
      if (!buffer.isEmpty() && elementHasSourceCode()) {
        LOG.debug("Documentation for " + myElement + " was generated from source code, it wasn't found at following URLs: ", docURLs);
      }
      else {
        HtmlChunk urlList = DocumentationMarkup.GRAYED_ELEMENT
          .addText(JavaBundle.message("javadoc.documentation.url.checked", docURLs.size()))
          .children(ContainerUtil.map(docURLs, url -> new HtmlBuilder().br().nbsp().append(url).toFragment()));
        HtmlChunk settingsLink = HtmlChunk.link("open://Project Settings", JavaBundle.message("javadoc.edit.api.docs.paths"));
        buffer.append(DocumentationMarkup.CONTENT_ELEMENT.child(
          DocumentationMarkup.CENTERED_ELEMENT.children(urlList, HtmlChunk.br(), settingsLink)));
      }
    }

    return myPrinter.postProcess(buffer, myProject, myElement);
  }

  @ApiStatus.Internal
  public @Nullable DocumentationParts generateDocumentationParts(@Nullable List<@NlsSafe String> docURLs) {
    List<@Nls String> annotations = new ArrayList<>();
    myDefinitionAnnotations = annotations;
    myDefinitionDetails = null;
    try {
      @Nls String doc = generateDocInfo(docURLs);
      if (doc == null) return null;
      String html = DefinitionLines.joinDefinition(
        doc,
        annotations,
        myPrinter.getEscapableChar(' ') + "\n",
        myDefinitionDetails
      );
      return new DocumentationParts(html, myDefinitionDetails, annotations, doc);
    }
    finally {
      myDefinitionAnnotations = null;
      myDefinitionDetails = null;
    }
  }

  private int startDefinition(StringBuilder buffer) {
    myPrinter.printDefinitionStart(buffer);
    return buffer.length();
  }

  private void endDefinition(StringBuilder buffer, int definitionStart) {
    if (myDefinitionAnnotations != null) {
      var definition = DefinitionLines.splitDetails(buffer.substring(definitionStart), myDefinitionAnnotations.size());
      String details = definition.getSecond();
      if (details != null) {
        buffer.replace(definitionStart, buffer.length(), definition.getFirst());
        myDefinitionDetails = postProcessDefinitionPart(details);
      }
    }
    myPrinter.printDefinitionEnd(buffer);
  }

  private @Nls String postProcessDefinitionPart(@NlsSafe String html) {
    String processed = myPrinter.postProcess(new StringBuilder(html), myProject, myElement);
    return processed == null ? html : processed;
  }

  public @Nls @Nullable String generateRenderedDocInfo() {
    StringBuilder buffer = new StringBuilder();

    switch (myElement) {
      case PsiClass aClass -> generateClassJavaDoc(buffer, aClass, true);
      case PsiMethod method -> generateMethodJavaDoc(buffer, method, true);
      case PsiField field -> generateFieldJavaDoc(buffer, field, true);
      case PsiJavaModule module -> generateModuleJavaDoc(buffer, module, true);
      // package-info case
      case PsiDocComment comment -> generatePackageJavaDoc(buffer, comment, true);
      case PsiPackageStatement packageStatement -> {
        PsiDocComment docComment = packageStatement.getDocComment();
        if (docComment != null) generatePackageJavaDoc(buffer, docComment, true);
      }
      case null, default -> {
        return null;
      }
    }

    return myPrinter.postProcess(buffer, myProject, myElement);
  }

  private @Nullable String generateContainerInfo(@Nullable PsiElement element) {
    @NlsSafe String ownerLink = null;
    boolean ownerLinkIsCode = false;

    if (element instanceof PsiPackage pkg) {
      return myPrinter.printContainerInfo(new StringBuilder(), element, pkg.getQualifiedName(), true).toString();
    }
    else if (element instanceof PsiClass) {
      PsiFile file = element.getContainingFile();
      if (file instanceof PsiJavaFile javaFile) {
        String packageName = javaFile.getPackageName();
        if (!packageName.isEmpty()) {
          PsiPackage aPackage = JavaPsiFacade.getInstance(file.getProject()).findPackage(packageName);
          StringBuilder packageFqnBuilder = new StringBuilder();
          if (myDoSemanticHighlightingOfLinks) {
            appendStyledSpan(packageFqnBuilder, myHighlightingManager.getClassNameAttributes(), packageName);
          }
          else {
            packageFqnBuilder.append(packageName);
          }
          ownerLink = aPackage != null
                      ? generateLink(aPackage, packageFqnBuilder.toString())
                      : packageFqnBuilder.toString();
          ownerLinkIsCode = aPackage == null;
        }
      }
    }
    else if (element instanceof PsiMember member) {
      PsiClass parentClass = member.getContainingClass();
      if (parentClass != null && !PsiUtil.isArrayClass(parentClass)) {
        String qName = parentClass.getQualifiedName();
        if (qName != null) {
          StringBuilder classFqnBuilder = new StringBuilder();
          if (myDoSemanticHighlightingOfLinks) {
            appendStyledSpan(classFqnBuilder, myHighlightingManager.getClassNameAttributes(), qName);
          }
          else {
            classFqnBuilder.append(qName);
          }
          classFqnBuilder.append(generateTypeParameters(parentClass, false));
          ownerLink = generateLink(parentClass, classFqnBuilder.toString());
        }
      }
    }

    if (ownerLink != null) {
      return myPrinter.printContainerInfo(new StringBuilder(), element, ownerLink, ownerLinkIsCode).toString();
    }
    return null;
  }

  private boolean elementHasSourceCode() {
    PsiFileSystemItem[] items;
    if (myElement instanceof PsiDirectory) {
      final PsiPackage aPackage = JavaDirectoryService.getInstance().getPackage((PsiDirectory)myElement);
      if (aPackage == null) return false;
      items = aPackage.getDirectories(GlobalSearchScope.everythingScope(myProject));
    }
    else if (myElement instanceof PsiPackage pkg) {
      items = pkg.getDirectories(GlobalSearchScope.everythingScope(myProject));
    }
    else {
      if (myElement == null || myElement.getNavigationElement() == null) return false;
      PsiFile containingFile = myElement.getNavigationElement().getContainingFile();
      if (containingFile == null) return false;
      items = new PsiFileSystemItem[]{containingFile};
    }
    ProjectFileIndex projectFileIndex = ProjectFileIndex.getInstance(myProject);
    for (PsiFileSystemItem item : items) {
      VirtualFile file = item.getVirtualFile();
      if (file != null && projectFileIndex.isInSource(file)) return true;
    }
    return false;
  }

  private void generateClassJavaDoc(StringBuilder buffer, PsiClass aClass, boolean generatePrologue) {
    if (aClass instanceof PsiAnonymousClass) return;

    if (generatePrologue) generatePrologue(buffer);

    if (!isRendered()) {
      int definitionStart = startDefinition(buffer);
      myIsSignatureGenerationInProgress = true;
      if (generateClassSignature(buffer, aClass, SignaturePlace.Javadoc)) {
        myIsSignatureGenerationInProgress = false;
        return;
      }
      myIsSignatureGenerationInProgress = false;
      endDefinition(buffer, definitionStart);
    }

    PsiDocComment comment = preProcessDocComment(getDocComment(aClass));
    if (comment != null) {
      generateCommonSection(buffer, comment);
      generateAuthorAndVersionSections(buffer, comment);
      generateRecordParametersSection(buffer, aClass, comment);
      generateTypeParametersSection(buffer, aClass);
      generateUnknownTagsSections(buffer, comment);
    }
    else {
      myPrinter.printSectionsStart(buffer);
    }

    myPrinter.printSectionsEnd(buffer);
  }

  private void generateTypeParameterJavaDoc(StringBuilder buffer, PsiTypeParameter parameter, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    if (!isRendered()) {
      int definitionStart = startDefinition(buffer);
      generateTypeParameterSignature(buffer, parameter, SignaturePlace.Javadoc);
      endDefinition(buffer, definitionStart);
    }

    if (parameter.getOwner() instanceof PsiJavaDocumentedElement documentedElement) {
      final PsiDocComment docComment = preProcessDocComment(getDocComment(documentedElement));
      PsiDocTag[] localTags = docComment != null ? docComment.getTags() : PsiDocTag.EMPTY_ARRAY;
      PsiDocTag tag = getTagByName(localTags, "<" + parameter.getName() + ">");
      if (tag != null) {
        myPrinter.printParagraph(buffer);
        final PsiElement[] elements = Arrays.stream(tag.getChildren())
          .skip(1)
          .filter(e -> e.getNode().getElementType() != JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS &&
                       e.getNode().getElementType() != JavaDocElementType.DOC_PARAMETER_REF)
          .toArray(PsiElement[]::new);
        generateValue(buffer, elements, ourEmptyElementsProvider);
      }
    }
  }

  private void generateRecordParametersSection(StringBuilder buffer, PsiClass recordClass, PsiDocComment comment) {
    if (!recordClass.isRecord() || comment == null) return;
    PsiDocTag[] localTags = comment.findTagsByName("param");
    List<ParamInfo> collectedTags = new ArrayList<>();
    for (PsiRecordComponent component : recordClass.getRecordComponents()) {
      PsiDocTag localTag = getTagByName(localTags, component.getName());
      if (localTag != null) {
        collectedTags.add(new ParamInfo(generateOneParameterPresentableName(component), localTag, ourEmptyProvider));
      }
    }
    generateParametersSection(buffer, CodeInsightBundle.message("javadoc.parameters"), collectedTags);
  }

  private boolean generateClassSignature(StringBuilder buffer, PsiClass aClass, SignaturePlace place) {
    boolean generateLink = place == SignaturePlace.Javadoc;
    String classKeyword =
      aClass.isInterface() ? JavaKeywords.INTERFACE :
      aClass.isEnum() ? JavaKeywords.ENUM :
      aClass.isRecord() ? JavaKeywords.RECORD : JavaKeywords.CLASS;

    generateSignatureAnnotations(buffer, aClass, place);
    generateModifiers(buffer, aClass, false);
    if (aClass.isAnnotationType()) {
      buffer.append("@");
    }
    appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), classKeyword);
    buffer.append(' ');
    String refText = JavaDocUtil.getReferenceText(aClass.getProject(), aClass);
    if (refText == null) {
      buffer.setLength(0);
      return true;
    }
    String className = JavaDocUtil.getLabelText(aClass.getProject(), aClass.getManager(), refText, aClass);
    appendStyledSpan(buffer, getHighlightingManager().getClassDeclarationAttributes(aClass), className);

    buffer.append(generateTypeParameters(aClass, false));

    buffer.append('\n');

    PsiClassType[] refs = aClass.getExtendsListTypes();
    if (aClass.isEnum()) {
      refs = Arrays.stream(refs)
        .filter(it -> {
          PsiClass resolved = it.resolve();
          return resolved == null || !"java.lang.Enum".equals(resolved.getQualifiedName());
        })
        .toArray(PsiClassType[]::new);
    }
    if (refs.length > 0) {
      generateRefList(buffer, aClass, generateLink, refs, "extends");
      buffer.append('\n');
    }

    refs = aClass.getImplementsListTypes();
    if (refs.length > 0) {
      generateRefList(buffer, aClass, generateLink, refs, "implements");
      buffer.append('\n');
    }

    refs = getPermitsListTypesSafe(aClass);
    if (refs.length > 0) {
      generateRefList(buffer, aClass, generateLink, refs, "permits");
      buffer.append('\n');
    }

    if (buffer.charAt(buffer.length() - 1) == '\n') {
      buffer.setLength(buffer.length() - 1);
    }
    return false;
  }

  /// FIXME (mbo): Kotlin ULC should not throw an UnsupportedException
  ///
  /// @see <a href="https://youtrack.jetbrains.com/issue/KTIJ-34752/">KTIJ-34752</a>
  private static PsiClassType @NotNull [] getPermitsListTypesSafe(PsiClass aClass) {
    try {
      return aClass.getPermitsListTypes();
    }
    catch (UnsupportedOperationException e) {
      return PsiClassType.EMPTY_ARRAY;
    }
  }

  private void generateTypeParameterSignature(StringBuilder buffer, PsiTypeParameter parameter, SignaturePlace place) {
    appendPlainText(buffer, generateOneTypeParameterPresentableName(parameter));
    buffer.append('\n');

    PsiClassType[] refs = parameter.getExtendsListTypes();
    if (refs.length > 0) {
      boolean generateLink = place == SignaturePlace.Javadoc;
      generateRefList(buffer, parameter, generateLink, refs, "extends");
    }
  }

  private void generateRefList(StringBuilder buffer, PsiClass aClass, boolean generateLink, PsiClassType[] refs, String keyword) {
    appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), keyword);
    buffer.append(" ");
    for (int i = 0; i < refs.length; i++) {
      generateType(buffer, refs[i], aClass, generateLink);
      if (i < refs.length - 1) {
        appendStyledSpan(buffer, getHighlightingManager().getCommaAttributes(), ",");
        if (refs.length <= 3) {
          myPrinter.printEscapableChar(buffer, ' ');
        }
        else {
          buffer.append('\n');
          for (int j = 0; j < keyword.length() + 1; j++) {
            myPrinter.printEscapableChar(buffer, ' ');
          }
        }
      }
    }
  }

  private void generateTypeParametersSection(StringBuilder buffer, PsiClass aClass) {
    List<ParamInfo> result = new ArrayList<>();
    PsiTypeParameter[] typeParameters = aClass.getTypeParameters();
    for (int i = 0; i < typeParameters.length; i++) {
      String presentableParamName = generateOneTypeParameterPresentableName(typeParameters[i]);
      DocTagLocator<PsiDocTag> locator = typeParameterLocator(i);
      final InheritDocContext<PsiDocTag> inClassComment = findInClassComment(aClass, locator);
      if (inClassComment != null) {
        result.add(new ParamInfo(presentableParamName, inClassComment));
      }
      else if (!isRendered()) {
        final InheritDocContext<PsiDocTag> inHierarchy = findInHierarchy(aClass, locator);
        if (inHierarchy != null) {
          result.add(new ParamInfo(presentableParamName, inHierarchy));
        }
      }
    }
    generateParametersSection(buffer, JavaBundle.message("javadoc.type.parameters"), result);
  }

  private @NotNull String generateOneParameterPresentableName(PsiNamedElement parameter) {
    String value = Objects.requireNonNullElse(parameter.getName(), CommonBundle.getErrorTitle());
    if (isRendered()) {
      return value;
    }
    StringBuilder paramName = new StringBuilder();
    appendStyledSpan(paramName, getHighlightingManager().getParameterAttributes(), value);
    return paramName.toString();
  }

  private @NotNull String generateOneTypeParameterPresentableName(PsiTypeParameter typeParameter) {
    StringBuilder paramName = new StringBuilder();
    myPrinter.printEscapableChar(paramName, '<');
    appendStyledSpan(
      paramName,
      getHighlightingManager().getTypeParameterNameAttributes(),
      Objects.requireNonNullElse(typeParameter.getName(), CommonBundle.getErrorTitle()));
    myPrinter.printEscapableChar(paramName, '>');
    return paramName.toString();
  }

  private @Nullable InheritDocContext<PsiDocTag> findInHierarchy(PsiClass psiClass, DocTagLocator<PsiDocTag> locator) {
    for (PsiClass superClass : psiClass.getSupers()) {
      final InheritDocContext<PsiDocTag> docInfo = findInClassComment(superClass, locator);
      if (docInfo != null) return docInfo;
    }
    for (PsiClass superInterface : psiClass.getInterfaces()) {
      final InheritDocContext<PsiDocTag> docInfo = findInClassComment(superInterface, locator);
      if (docInfo != null) return docInfo;
    }
    return null;
  }

  private @Nullable InheritDocContext<PsiDocTag> findInClassComment(PsiClass psiClass, DocTagLocator<PsiDocTag> locator) {
    PsiDocTag tag = locator.find(psiClass, preProcessDocComment(getDocComment(psiClass)));
    if (tag != null) {
      return new InheritDocContext<>(tag, new InheritDocProvider<>() {
        @Override
        public @Nullable InheritDocContext<PsiDocTag> getInheritDoc(@Nullable PsiDocTagValue target) {
          return findInHierarchy(psiClass, locator);
        }

        @Override
        public @NotNull PsiClass getElement() {
          return psiClass;
        }
      });
    }
    return null;
  }

  private @Nullable PsiDocComment preProcessDocComment(@Nullable PsiDocComment comment) {
    return comment == null ? null : myPrinter.preProcess(comment);
  }

  public static @Nullable PsiDocComment getDocComment(PsiJavaDocumentedElement docOwner) {
    PsiElement navElement = docOwner.getNavigationElement();
    if (!(navElement instanceof PsiJavaDocumentedElement documented)) {
      LOG.info("Wrong navElement: " + navElement + "; original = " + docOwner + " of class " + docOwner.getClass());
      return null;
    }
    PsiDocComment comment = documented.getDocComment();
    if (comment == null) { //check for non-normalized fields
      PsiModifierList modifierList = docOwner instanceof PsiDocCommentOwner owner ? owner.getModifierList() : null;
      if (modifierList != null && docOwner.getNavigationElement() instanceof PsiDocCommentOwner owner) {
        return owner.getDocComment();
      }
    }
    return comment;
  }

  private void generateFieldJavaDoc(StringBuilder buffer, PsiField field, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    if (!isRendered()) {
      int definitionStart = startDefinition(buffer);
      myIsSignatureGenerationInProgress = true;
      generateFieldSignature(buffer, field, SignaturePlace.Javadoc);
      myIsSignatureGenerationInProgress = false;
      enumConstantOrdinal(buffer, field, field.getContainingClass(), "\n", myPrinter);
      endDefinition(buffer, definitionStart);
    }

    PsiDocComment comment = preProcessDocComment(getDocComment(field));
    if (comment != null) {
      generateCommonSection(buffer, comment);
      generateAuthorAndVersionSections(buffer, comment);
      generateUnknownTagsSections(buffer, comment);
    }
    else {
      myPrinter.printSectionsStart(buffer);
    }

    if (!isRendered()) {
      JavaDocColorUtil.appendColorPreview(field, buffer);
    }

    myPrinter.printSectionsEnd(buffer);
  }

  private void generateFieldSignature(StringBuilder buffer, PsiField field, SignaturePlace place) {
    StringBuilder signatureBuffer = new StringBuilder();
    generateSignatureAnnotations(signatureBuffer, field, place);
    generateModifiers(signatureBuffer, field, false);
    generateType(signatureBuffer, field.getType(), field, place == SignaturePlace.Javadoc);
    signatureBuffer.append(" ");
    appendStyledSpan(signatureBuffer, getHighlightingManager().getFieldDeclarationAttributes(field), field.getName());
    buffer.append(signatureBuffer);
    appendInitializer(buffer, field, StringUtil.removeHtmlTags(signatureBuffer.toString()).length());
  }

  public static void enumConstantOrdinal(@Nls StringBuilder buffer, PsiField field, PsiClass parentClass, String newLine) {
    enumConstantOrdinal(buffer, field, parentClass, newLine, new JavaDocInfoHtmlPrinter());
  }

  static void enumConstantOrdinal(@Nls StringBuilder buffer,
                                  PsiField field,
                                  PsiClass parentClass,
                                  String newLine,
                                  @NotNull JavaDocInfoPrinter printer) {
    if (parentClass != null && field instanceof PsiEnumConstant) {
      int idx = ArrayUtilRt.find(parentClass.getFields(), field);
      if (idx >= 0) {
        printer.printGrayedStart(buffer.append(newLine)).append("// ");
        buffer.append(JavaBundle.message("enum.constant.ordinal")).append(idx);
        printer.printGrayedEnd(buffer);
      }
    }
  }

  // not a javadoc in fact.
  private void generateVariableJavaDoc(StringBuilder buffer, PsiVariable variable, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    generateVariableDefinition(buffer, variable, false);

    myPrinter.printSectionsStart(buffer);
    JavaDocColorUtil.appendColorPreview(variable, buffer);
    myPrinter.printSectionsEnd(buffer);
  }

  private void generatePackageJavaDoc(StringBuilder buffer, PsiPackage psiPackage, boolean generatePrologue) {
    var documentation = JavaDocUtil.findPackageDocumentation(psiPackage);
    if (documentation instanceof PsiDocComment comment) {
      generatePackageJavaDoc(buffer, comment, generatePrologue);
    }
    else if (documentation instanceof PsiFile file) {
      generatePackageHtmlJavaDoc(buffer, file, generatePrologue);
    }
    else {
      generateDefaultPackageDoc(buffer, psiPackage, generatePrologue);
    }
  }

  private void generateDefaultPackageDoc(StringBuilder buffer, PsiPackage aPackage, boolean generatePrologue) {
    PsiClass[] classes = aPackage.getClasses();
    if (classes.length == 0) return;
    if (generatePrologue) generatePrologue(buffer);
    myPrinter.printPackageClassesStart(buffer, JavaBundle.message("package.classes"));
    Comparator<PsiClass> comparator = Comparator.comparing(PsiClass::getName, Comparator.nullsLast(Comparator.naturalOrder()));
    Set<String> links = new HashSet<>();
    Arrays.stream(classes).sorted(comparator).forEach(psiClass -> {
      String link = generateLink(psiClass, psiClass.getName());
      if (link != null && links.add(link)) {
        myPrinter.printPackageClass(buffer, psiClass, link);
      }
    });
    myPrinter.printSectionsEnd(buffer);
  }

  private void generatePackageJavaDoc(StringBuilder buffer, PsiDocComment comment, boolean generatePrologue) {
    comment = preProcessDocComment(comment);
    if (generatePrologue) generatePrologue(buffer);
    generateCommonSection(buffer, comment);
    myPrinter.printSectionsEnd(buffer);
  }

  private void generateModuleJavaDoc(StringBuilder buffer, PsiJavaModule module, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    if (!isRendered()) {
      int definitionStart = startDefinition(buffer);
      generateAnnotations(buffer, module, SignaturePlace.Javadoc, true, false, true);
      appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), "module ");
      appendStyledSpan(buffer, getHighlightingManager().getClassNameAttributes(), module.getName());
      endDefinition(buffer, definitionStart);
    }

    PsiDocComment comment = preProcessDocComment(getDocComment(module));
    if (comment != null) {
      generateCommonSection(buffer, comment);
      myPrinter.printSectionsEnd(buffer);
    }
  }

  public void generateCommonSection(StringBuilder buffer, PsiDocComment docComment) {
    if (!isEmptyDescription(docComment)) {
      myPrinter.printContentStart(buffer);
      generateDescription(buffer, docComment);
      myPrinter.printContentEnd(buffer);
    }

    myPrinter.printSectionsStart(buffer);
    myPrinter.printParagraph(buffer);
    generateApiSection(buffer, docComment);
    generateDeprecatedSection(buffer, docComment);
    generateSinceSection(buffer, docComment);
    generateSeeAlsoSection(buffer, docComment);
  }

  private void generateAuthorAndVersionSections(StringBuilder buffer, PsiDocComment docComment) {
    generateSingleTagSection(buffer, docComment, "version", JavaBundle.messagePointer("javadoc.version"));
    generateMultiTagSection(buffer, docComment, "author", JavaBundle.messagePointer("javadoc.author"));
  }

  private void generateApiSection(StringBuilder buffer, PsiDocComment comment) {
    generateSingleTagSection(buffer, comment, "apiNote", JavaBundle.messagePointer("javadoc.apiNote"));
    generateSingleTagSection(buffer, comment, "implSpec", JavaBundle.messagePointer("javadoc.implSpec"));
    generateSingleTagSection(buffer, comment, "implNote", JavaBundle.messagePointer("javadoc.implNote"));
  }

  private void generatePackageHtmlJavaDoc(StringBuilder buffer, PsiFile packageHtmlFile, boolean generatePrologue) {
    String htmlText = packageHtmlFile.getText();

    try {
      Element rootTag = JDOMUtil.load(htmlText);
      Element subTag = rootTag.getChild("body");
      if (subTag != null) {
        htmlText = subTag.getValue();
      }
    }
    catch (JDOMException | IOException ignore) {
    }

    htmlText = StringUtil.replace(htmlText, "*/", "&#42;&#47;");

    String fileText = "/** " + htmlText + " */";
    PsiElementFactory elementFactory = JavaPsiFacade.getElementFactory(packageHtmlFile.getProject());
    PsiDocComment docComment;
    try {
      docComment = elementFactory.createDocCommentFromText(fileText);
    }
    catch (IncorrectOperationException e) {
      LOG.error(e);
      return;
    }

    docComment = preProcessDocComment(docComment);
    if (generatePrologue) generatePrologue(buffer);
    generateCommonSection(buffer, docComment);
    myPrinter.printSectionsEnd(buffer);
  }

  public static @Nullable PsiExpression calcInitializerExpression(PsiVariable variable) {
    PsiExpression initializer = variable.getInitializer();
    if (initializer != null) {
      PsiModifierList modifierList = variable.getModifierList();
      if (modifierList != null &&
          modifierList.hasModifierProperty(PsiModifier.FINAL) &&
          !(initializer instanceof PsiLiteralExpression || initializer instanceof PsiPrefixExpression)) {
        JavaPsiFacade instance = JavaPsiFacade.getInstance(variable.getProject());
        Object o = instance.getConstantEvaluationHelper().computeConstantExpression(initializer);
        if (o != null) {
          String text = o.toString();
          PsiType type = variable.getType();
          if (type.equalsToText(CommonClassNames.JAVA_LANG_STRING)) {
            text = '"' + StringUtil.escapeStringCharacters(StringUtil.shortenPathWithEllipsis(text, 120)) + '"';
          }
          else if (type.equalsToText("char")) {
            text = '\'' + text + '\'';
          }
          try {
            return instance.getElementFactory().createExpressionFromText(text, variable);
          }
          catch (IncorrectOperationException ex) {
            LOG.info("type:" + type.getCanonicalText() + "; text: " + text, ex);
          }
        }
      }
    }
    return null;
  }

  public void appendExpressionValue(StringBuilder buffer, PsiExpression initializer) {
    appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), " = ");
    String text = initializer.getText().trim();
    int index = newLineIndex(text);
    boolean trunc = index < text.length();
    if (trunc) {
      text = text.substring(0, index);
    }

    myPrinter.printHighlightedText(buffer, doHighlightSignatures(), initializer.getProject(), initializer.getLanguage(), text,
                                   getHighlightingSaturation());
    if (trunc) {
      buffer.append("...");
    }
  }

  private void appendInitializer(StringBuilder buffer, PsiVariable variable, int variableSignatureLength) {
    PsiExpression initializer = variable.getInitializer();
    if (initializer != null) {
      String initializerText = initializer.getText().trim();
      if (variableSignatureLength + initializerText.length() < 80) {
        // initializer should be printed on the same line
        buffer.append(" ");
      }
      else {
        // initializer should be printed on the new line
        buffer.append('\n');
        for (int i = 0, indent = CodeStyle.getIndentSize(variable.getContainingFile()); i < indent; i++) {
          myPrinter.printEscapableChar(buffer, ' ');
        }
      }
      appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), "= ");

      int index = newLineIndex(initializerText);
      if (index < initializerText.length()) {
        buffer.append(myPrinter.escapeIfNeeded(initializerText.substring(0, index))).append("...");
      }
      else {
        generateExpressionText(initializer, buffer);
      }
      PsiExpression constantInitializer = calcInitializerExpression(variable);
      if (constantInitializer != null) {
        myPrinter.printGrayedStart(buffer);
        appendExpressionValue(buffer, constantInitializer);
        myPrinter.printGrayedEnd(buffer);
      }
    }
    else if (variable instanceof PsiEnumConstant constant) {
      PsiExpressionList list = constant.getArgumentList();
      if (canComputeArguments(list)) {
        generateExpressionText(list, buffer);
      }
    }
  }

  public static boolean canComputeArguments(@Nullable PsiExpressionList list) {
    if (list == null) return false;
    PsiConstantEvaluationHelper helper = JavaPsiFacade.getInstance(list.getProject()).getConstantEvaluationHelper();
    for (PsiExpression arg : list.getExpressions()) {
      if (helper.computeConstantExpression(arg) == null) return false;
    }
    return true;
  }

  public void generateExpressionText(PsiElement initializer, StringBuilder buffer) {
    initializer.accept(new MyVisitor(buffer));
  }

  private static int newLineIndex(String text) {
    int index1 = text.indexOf('\n');
    if (index1 < 0) index1 = text.length();
    int index2 = text.indexOf('\r');
    if (index2 < 0) index2 = text.length();
    return Math.min(index1, index2);
  }

  public int generateModifiers(StringBuilder buffer, PsiModifierListOwner owner, boolean nbsp) {
    String modifiers = PsiFormatUtil.formatModifiers(owner, PsiFormatUtilBase.JAVADOC_MODIFIERS_ONLY);
    if (!modifiers.isEmpty()) {
      appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), modifiers);
      if (nbsp) {
        myPrinter.printEscapableChar(buffer, ' ');
      }
      else {
        buffer.append(' ');
      }
    }
    return modifiers.length();
  }

  private int generateTypeAnnotations(
    StringBuilder buffer,
    PsiAnnotationOwner owner,
    PsiElement context,
    boolean generateLink,
    boolean leadingSpace
  ) {
    int len = 0;
    List<AnnotationDocGenerator> generators = AnnotationDocGenerator.getAnnotationsToShow(owner, context);
    if (leadingSpace && !generators.isEmpty()) {
      myPrinter.printEscapableChar(buffer, ' ');
      len++;
    }
    for (AnnotationDocGenerator anno : generators) {
      StringBuilder buf = new StringBuilder();
      anno.generateAnnotation(buf, AnnotationFormat.JavaDocShort, generateLink, isRendered(), doHighlightSignatures(), myPrinter);
      len += StringUtil.unescapeXmlEntities(StringUtil.stripHtml(buf.toString(), true)).length() + 1;
      buffer.append(buf);
      myPrinter.printEscapableChar(buffer, ' ');
    }
    return len;
  }

  /// Variant of [#generateAnnotations(StringBuilder, PsiModifierListOwner, SignaturePlace, boolean, boolean, boolean)] that takes into 
  /// account if a Nullability container annotation affects the `owner` of its components
  private void generateSignatureAnnotations(StringBuilder buffer, PsiModifierListOwner owner, SignaturePlace place) {
    var annotations = AnnotationDocGenerator.getAnnotationsToShow(owner);
    var containerAnnotation = JavaDocNullabilityUtil.findContainerAnnotation(owner, annotations);
    if (containerAnnotation != null) {
      annotations = ContainerUtil.append(annotations, containerAnnotation);
    }
    generateAnnotations(buffer, owner, annotations, place, true, false, true);
  }

  private void generateAnnotations(
    StringBuilder buffer,
    PsiModifierListOwner owner,
    SignaturePlace place,
    boolean splitAnnotations,
    boolean ignoreNonSourceAnnotations,
    boolean generateLink
  ) {
    generateAnnotations(buffer, owner, AnnotationDocGenerator.getAnnotationsToShow(owner),
                        place, splitAnnotations, ignoreNonSourceAnnotations, generateLink);
  }

  private void generateAnnotations(
    StringBuilder buffer,
    PsiModifierListOwner owner,
    List<AnnotationDocGenerator> annotations,
    SignaturePlace place,
    boolean splitAnnotations,
    boolean ignoreNonSourceAnnotations,
    boolean generateLink
  ) {
    AnnotationFormat format = place == SignaturePlace.Javadoc ? AnnotationFormat.JavaDocShort : AnnotationFormat.ToolTip;
    List<@Nls String> definitionAnnotations = splitAnnotations && place == SignaturePlace.Javadoc ? myDefinitionAnnotations : null;
    for (AnnotationDocGenerator anno : annotations) {
      if (ignoreNonSourceAnnotations && (anno.isInferred() || anno.isExternal())) continue;
      if (anno.isInferredTypeUseAnnotation() && AnnotationDocGenerator.getContextType(owner) instanceof PsiArrayType) continue;
      if (definitionAnnotations != null) {
        StringBuilder annotation = new StringBuilder();
        anno.generateAnnotation(annotation, format, generateLink, isRendered(), doHighlightSignatures(), myPrinter);
        definitionAnnotations.add(postProcessDefinitionPart(annotation.toString()));
      }
      else {
        anno.generateAnnotation(buffer, format, generateLink, isRendered(), doHighlightSignatures(), myPrinter);

        myPrinter.printEscapableChar(buffer, ' ');
        if (splitAnnotations) buffer.append('\n');
      }
    }
  }

  public static boolean isDocumentedAnnotationType(@NotNull PsiClass resolved) {
    return AnnotationUtil.isAnnotated(resolved, "java.lang.annotation.Documented", 0);
  }

  public static boolean isRepeatableAnnotationType(@Nullable PsiElement annotationType) {
    return annotationType instanceof PsiClass c && AnnotationUtil.isAnnotated(c, CommonClassNames.JAVA_LANG_ANNOTATION_REPEATABLE, 0);
  }

  private void generateVariableDefinition(StringBuilder buffer, PsiVariable variable, boolean annotations) {
    int definitionStart = startDefinition(buffer);

    StringBuilder signatureBuffer = new StringBuilder();
    generateModifiers(signatureBuffer, variable, false);
    if (annotations) {
      generateSignatureAnnotations(signatureBuffer, variable, SignaturePlace.Javadoc);
    }
    PsiType type = variable.getOriginalElement() instanceof PsiVariable original ? original.getType() : variable.getType();
    generateType(signatureBuffer, type, variable);
    signatureBuffer.append(" ");
    appendStyledSpan(signatureBuffer, getHighlightingManager().getLocalVariableAttributes(), variable.getName());

    buffer.append(signatureBuffer);

    appendInitializer(buffer, variable, StringUtil.removeHtmlTags(signatureBuffer.toString()).length());

    endDefinition(buffer, definitionStart);
  }

  private void generateMethodParameterJavaDoc(StringBuilder buffer, PsiParameter parameter, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    generateVariableDefinition(buffer, parameter, true);

    PsiElement method = PsiTreeUtil.getParentOfType(parameter, PsiMethod.class, PsiLambdaExpression.class);
    if (method instanceof PsiMethod psiMethod) {
      PsiParameterList parameterList = psiMethod.getParameterList();
      if (parameter.getParent() == parameterList) { // this can also be a parameter in foreach statement or in catch clause
        ParamInfo tagInfoProvider = findTagInfoProvider(parameter, psiMethod, parameterList);
        if (tagInfoProvider != null) {
          myPrinter.printContentStart(buffer);
          buffer.append(generateOneParameter(tagInfoProvider));
          myPrinter.printContentEnd(buffer);
        }
      }
    }
  }

  public String generateMethodParameterJavaDoc() {
    return generateMethodParameterJavaDoc(false);
  }

  /**
   * @param resolveLinks whether to resolve links in the parameter description.
   * @return the description of the parameter, from its {@code @param} text.
   */
  public @Nullable String generateMethodParameterJavaDoc(boolean resolveLinks) {
    if (myElement instanceof PsiParameter parameter) {
      PsiMethod method = PsiTreeUtil.getParentOfType(parameter, PsiMethod.class);
      if (method != null) {
        PsiParameterList parameterList = method.getParameterList();
        if (parameter.getParent() == parameterList) {
          ParamInfo tagInfoProvider = findTagInfoProvider(parameter, method, parameterList);
          if (tagInfoProvider != null) {
            PsiElement[] elements = dataElementWithSpaces(tagInfoProvider.docTag);
            if (elements.length == 0) return null;
            String text = elements[0].getText();
            StringBuilder buffer = new StringBuilder();
            if (resolveLinks) generatePrologue(buffer);
            generateValue(buffer, tagInfoProvider, elements, text);
            return resolveLinks ? myPrinter.postProcess(buffer, myProject, null) : buffer.toString();
          }
        }
      }
    }
    return null;
  }

  private ParamInfo findTagInfoProvider(PsiParameter parameter, PsiMethod method, PsiParameterList parameterList) {
    PsiDocComment docComment = preProcessDocComment(getDocComment(method));
    PsiDocTag[] localTags = docComment != null ? docComment.getTags() : PsiDocTag.EMPTY_ARRAY;
    int parameterIndex = parameterList.getParameterIndex(parameter);
    return findDocTag(localTags, parameter.getName(), generateOneParameterPresentableName(parameter),
                      method, parameterLocator(parameterIndex));
  }

  private void generateMethodJavaDoc(StringBuilder buffer, PsiMethod method, boolean generatePrologue) {
    if (generatePrologue) generatePrologue(buffer);

    if (!isRendered()) {
      int definitionStart = startDefinition(buffer);
      myIsSignatureGenerationInProgress = true;
      generateMethodSignature(buffer, method, SignaturePlace.Javadoc);
      myIsSignatureGenerationInProgress = false;
      endDefinition(buffer, definitionStart);
    }

    DocTagLocator<PsiElement[]> descriptionLocator =
      (owner, comment) -> comment != null && !isEmptyDescription(comment) ? comment.getDescriptionElements() : null;

    PsiDocComment comment = preProcessDocComment(getMethodDocComment(method));
    if (comment != null && !isEmptyDescription(comment)) {
      myPrinter.printContentStart(buffer);
      generateValue(buffer, comment.getDescriptionElements(), new InheritDocProvider<>() {
        @Override
        public @Nullable InheritDocContext<PsiElement[]> getInheritDoc(@Nullable PsiDocTagValue target) {
          return findInheritDocTag(method, descriptionLocator, target);
        }

        @Override
        public @Nullable PsiClass getElement() {
          return method.getContainingClass();
        }
      });
      myPrinter.printContentEnd(buffer);
      myPrinter.printSectionsStart(buffer);
    }
    else {
      myPrinter.printSectionsStart(buffer);

      if (!isRendered()) {
        myPrinter.printParagraph(buffer);
        final InheritDocContext<PsiElement[]> inheritDocContext = findInheritDocTag(method, descriptionLocator, null);
        if (inheritDocContext != null) {
          PsiElement[] elements = inheritDocContext.element;
          if (inheritDocContext.provider != null) {
            PsiClass aClass = inheritDocContext.provider.getElement();
            if (aClass != null) {
              startHeaderSection(buffer, JavaBundle.message(aClass.isInterface() ? "javadoc.description.copied.from.interface"
                                                                                 : "javadoc.description.copied.from.class"));
              myPrinter.printParagraph(buffer);
              String label = getStyledSpan(doSemanticHighlightingOfLinks(),
                                                         getHighlightingManager().getClassDeclarationAttributes(aClass),
                                           JavaDocUtil.getShortestClassName(aClass, method));
              myPrinter.printLink(buffer, aClass, label, false);
            }
            myPrinter.printLineBreak(buffer);
            generateValue(buffer, elements, inheritDocContext.provider);
            myPrinter.printSectionEnd(buffer);
          }
        }
        else {
          PsiField field = PropertyUtil.getFieldOfGetter(method);
          if (field == null) {
            field = PropertyUtil.getFieldOfSetter(method);
          }

          if (field != null) {
            PsiDocComment fieldDocComment = preProcessDocComment(field.getDocComment());
            if (fieldDocComment != null && !isEmptyDescription(fieldDocComment)) {
              startHeaderSection(buffer, JavaBundle.message("javadoc.description.copied.from.field"));
              myPrinter.printParagraph(buffer);
              String label = getStyledSpan(doSemanticHighlightingOfLinks(),
                                           getHighlightingManager().getFieldDeclarationAttributes(field), field.getName());
              myPrinter.printLink(buffer, field, label, false);
              myPrinter.printLineBreak(buffer);
              generateValue(buffer, fieldDocComment.getDescriptionElements(), ourEmptyElementsProvider);
              myPrinter.printSectionEnd(buffer);
            }
          }
        }
      }
    }

    if (!isRendered()) {
      generateSuperMethodsSection(buffer, method, false);
      generateSuperMethodsSection(buffer, method, true);
    }

    if (comment != null) {
      generateDeprecatedSection(buffer, comment);
    }

    generateParametersSection(buffer, method, comment);
    generateTypeParametersSection(buffer, method, comment);
    generateReturnsSection(buffer, method, comment);
    generateThrowsSection(buffer, method, comment);

    if (comment != null) {
      generateSinceSection(buffer, comment);
      generateAuthorAndVersionSections(buffer, comment);
      generateApiSection(buffer, comment);
      generateSeeAlsoSection(buffer, comment);
      generateUnknownTagsSections(buffer, comment);
    }

    myPrinter.printSectionsEnd(buffer);
  }

  private void generateUnknownTagsSections(StringBuilder buffer, PsiDocComment comment) {
    for (PsiDocTag tag : comment.getTags()) {
      if (tag instanceof PsiInlineDocTag) {
        continue; // groovy provides inline tags here as well
      }
      String tagName = tag.getName();
      if (!ourKnownTags.contains(tagName)) {
        generateSingleTagSection(buffer, () -> tagName, tag);
      }
    }
  }

  private StringBuilder startHeaderSection(StringBuilder buffer, String message) {
    myPrinter.printSectionHeaderStart(buffer).append(message);
    return myPrinter.printSectionSeparator(buffer);
  }

  private void generateMethodSignature(StringBuilder buffer, PsiMethod method, SignaturePlace place) {
    boolean isTooltip = place == SignaturePlace.ToolTip;
    boolean generateLink = place == SignaturePlace.Javadoc;

    generateSignatureAnnotations(buffer, method, place);

    if (!isTooltip) {
      generateModifiers(buffer, method, true);
    }

    String typeParamsString = generateTypeParameters(method, isTooltip);
    if (!typeParamsString.isEmpty()) {
      buffer.append(typeParamsString);
      myPrinter.printEscapableChar(buffer, ' ');
    }

    PsiType returnType = method.getOriginalElement() instanceof PsiMethod original ? original.getReturnType() : method.getReturnType();
    if (returnType != null) {
      generateType(buffer, returnType, method, generateLink, isTooltip);
      myPrinter.printEscapableChar(buffer, ' ');
    }
    String name = method.getName();
    appendStyledSpan(buffer, getHighlightingManager().getMethodDeclarationAttributes(method), name);

    appendStyledSpan(buffer, getHighlightingManager().getParenthesesAttributes(), "(");
    PsiParameter[] parameters = method.getParameterList().getParameters();
    PsiFile file = method.getContainingFile();
    int indent = getIndent(isTooltip, file);
    if (parameters.length > 0 && !isTooltip) {
      myPrinter.printLineBreak(buffer);
    }
    for (int i = 0; i < parameters.length; i++) {
      buffer.append(StringUtil.repeatSymbol(' ', indent));
      PsiParameter parm = parameters[i];
      generateAnnotations(buffer, parm, place, false, false, true);
      generateType(buffer, ((PsiParameter)parm.getOriginalElement()).getType(), parm, generateLink, isTooltip);
      if (!isTooltip) {
        myPrinter.printEscapableChar(buffer, ' ');
        appendStyledSpan(buffer, getHighlightingManager().getParameterAttributes(), parm.getName());
      }
      if (i < parameters.length - 1) {
        appendStyledSpan(buffer, getHighlightingManager().getCommaAttributes(), ",");
        buffer.append("\n");
      }
    }
    if (parameters.length > 0 && !isTooltip) {
      myPrinter.printLineBreak(buffer);
    }
    appendStyledSpan(buffer, getHighlightingManager().getParenthesesAttributes(), ")");

    PsiClassType[] refs = method.getThrowsList().getReferencedTypes();
    if (refs.length > 0) {
      buffer.append('\n');
      appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), "throws");
      myPrinter.printEscapableChar(buffer, ' ');
      for (int i = 0; i < refs.length; i++) {
        generateLink(buffer, isTooltip ? refs[i].getPresentableText() : refs[i].getCanonicalText(), null, method, false);
        if (i < refs.length - 1) {
          appendStyledSpan(buffer, getHighlightingManager().getCommaAttributes(), ",");
          myPrinter.printEscapableChar(buffer, ' ');
        }
      }
    }
  }

  private static int getIndent(boolean isTooltip, PsiFile file) {
    return isTooltip ? 0 : file != null && !(file instanceof PsiCompiledFile) ? CodeStyle.getIndentSize(file) : 4;
  }

  private PsiDocComment getMethodDocComment(PsiMethod method) {
    PsiClass parentClass = method.getContainingClass();
    if (parentClass != null && parentClass.isEnum()) {
      PsiParameterList parameterList = method.getParameterList();
      if (method.getName().equals("values") && parameterList.isEmpty()) {
        return loadSyntheticDocComment(method, "/javadoc/EnumValues.java.template");
      }
      if (method.getName().equals("valueOf") &&
          parameterList.getParametersCount() == 1 &&
          parameterList.getParameters()[0].getType().equalsToText(CommonClassNames.JAVA_LANG_STRING)) {
        return loadSyntheticDocComment(method, "/javadoc/EnumValueOf.java.template");
      }
    }
    return getDocComment(method);
  }

  private PsiDocComment loadSyntheticDocComment(PsiMethod method, String resourceName) {
    PsiClass containingClass = method.getContainingClass();
    assert containingClass != null : method;
    String containingClassName = containingClass.getName();
    assert containingClassName != null : containingClass;

    try {
      String text;
      try (InputStream commentStream = JavaDocInfoGenerator.class.getResourceAsStream(resourceName)) {
        if (commentStream == null) return null;
        byte[] bytes = FileUtil.loadBytes(commentStream);
        text = new String(bytes, StandardCharsets.UTF_8);
      }
      text = StringUtil.replace(text, "<ClassName>", containingClassName);
      return JavaPsiFacade.getElementFactory(myProject).createDocCommentFromText(text);
    }
    catch (IOException | IncorrectOperationException e) {
      LOG.info(e);
      return null;
    }
  }

  private void generatePrologue(StringBuilder buffer) {
    myPrinter.printPrologue(buffer, getBaseUrl());
  }

  private URL getBaseUrl() {
    var context = myElement;
    if (context instanceof PsiDirectory directory) {
      context = JavaDirectoryService.getInstance().getPackage(directory);
    }
    else if (context instanceof PsiPackageStatement statement && !isRendered()) {
      context = JavaPsiFacade.getInstance(myProject).findPackage(statement.getPackageName());
    }
    if (context instanceof PsiPackage psiPackage) {
      context = JavaDocUtil.findPackageDocumentation(psiPackage);
    }
    if (context != null) {
      PsiElement element = context.getNavigationElement();
      if (element != null) {
        PsiFile file = element.getContainingFile();
        if (file != null) {
          VirtualFile vFile = file.getVirtualFile();
          if (vFile != null) {
            return VfsUtilCore.convertToURL(vFile.getUrl());
          }
        }
      }
    }
    return null;
  }

  private void generateDescription(StringBuilder buffer, PsiDocComment comment) {
    generateValue(buffer, comment.getDescriptionElements(), ourEmptyElementsProvider);
  }

  private static boolean isEmptyDescription(PsiDocComment comment) {
    if (comment == null) return true;

    for (PsiElement description : comment.getDescriptionElements()) {
      String text = description.getText();
      if (text != null && !ourWhitespaces.matcher(text).replaceAll("").isEmpty()) {
        return false;
      }
    }

    return true;
  }

  private void generateValue(StringBuilder buffer, PsiElement[] elements, InheritDocProvider<PsiElement[]> provider) {
    generateValue(buffer, elements, 0, provider);
  }

  private String getDocRoot() {
    PsiClass aClass;
    if (myElement instanceof PsiClass c) {
      aClass = c;
    }
    else if (myElement instanceof PsiMember m) {
      aClass = m.getContainingClass();
    }
    else {
      aClass = PsiTreeUtil.getParentOfType(myElement, PsiClass.class);
    }

    if (aClass != null) {
      String qName = aClass.getQualifiedName();
      if (qName != null) {
        String path = StringUtil.repeat("../", StringUtil.countChars(qName, '.'));
        return path.isEmpty() ? "" : path.substring(0, path.length() - 1);
      }
    }

    return "";
  }

  private void generateValue(StringBuilder buffer, ParamInfo tag, PsiElement[] elements, String text) {
    int spaceIndex = text.indexOf(' ');
    if (spaceIndex >= 0) {
      buffer.append(text.substring(spaceIndex));
    }
    generateValue(buffer, elements, 1, mapProvider(tag.inheritDocTagProvider, true));
  }

  private void generateValue(StringBuilder buffer,
                             PsiElement[] elements,
                             int startIndex,
                             InheritDocProvider<PsiElement[]> provider) {
    int predictOffset = startIndex < elements.length ? elements[startIndex].getTextOffset() + elements[startIndex].getText().length() : 0;

    // Secondary buffer to flush at each switch between (non-)markdown content
    boolean isMarkdown = startIndex < elements.length && PsiUtil.isInMarkdownDocComment(elements[startIndex]);
    StringBuilder subBuffer = new StringBuilder();

    StringBuilder htmlCodeBlockContents = null;
    String codeBlockPrefix = null;
    String codeBlockSuffix = null;
    for (int i = startIndex; i < elements.length; i++) {
      if (elements[i].getTextOffset() > predictOffset) {
        if (htmlCodeBlockContents != null) {
          htmlCodeBlockContents.append(' ');
        }
        else if (!subBuffer.isEmpty() && !Strings.isWhiteSpace(subBuffer.charAt(subBuffer.length() - 1))) {
          subBuffer.append(' ');
        }
      }
      predictOffset = elements[i].getTextOffset() + elements[i].getText().length();
      PsiElement element = elements[i];
      if (element instanceof PsiInlineDocTag tag) {
        String tagName = tag.getName();
        if (htmlCodeBlockContents != null) {
          if (CODE_TAG.equals(tagName)) {
            StringBuilder value = new StringBuilder();
            generateLiteralValue(value, tag, false);
            int offset = !value.isEmpty() && value.charAt(0) == ' ' ? 1 : 0;
            String escapedValue = StringUtil.escapeXmlEntities(value.toString());
            htmlCodeBlockContents.append(escapedValue, offset, escapedValue.length());
            continue;
          }
          else {
            subBuffer.append(codeBlockPrefix);
            appendPlainText(subBuffer, htmlCodeBlockContents.toString());
            htmlCodeBlockContents = null;
            codeBlockPrefix = null;
            codeBlockSuffix = null;
          }
        }
        switch (tagName) {
          case LINK_TAG -> generateLinkValue(tag, subBuffer, false);
          case LITERAL_TAG -> generateLiteralValue(subBuffer, tag, true);
          case CODE_TAG, SYSTEM_PROPERTY_TAG -> generateCodeValue(tag, subBuffer);
          case LINKPLAIN_TAG -> generateLinkValue(tag, subBuffer, true);
          case INHERIT_DOC_TAG -> {
            if (provider == null) continue;
            InheritDocContext<PsiElement[]> inheritDocContext = provider.getInheritDoc(tag.getValueElement());
            if (inheritDocContext != null) {
              myPrinter.flushSubBuffer(buffer, subBuffer, isMarkdown);
              generateValue(buffer, inheritDocContext.element, inheritDocContext.provider);
            }
          }
          case DOC_ROOT_TAG -> subBuffer.append(getDocRoot());
          case VALUE_TAG -> generateValueValue(tag, subBuffer, element);
          case INDEX_TAG -> generateIndexValue(subBuffer, tag);
          case SUMMARY_TAG -> generateLiteralValue(subBuffer, tag, false);
          case SNIPPET_TAG -> generateSnippetValue(subBuffer, tag);
          case RETURN_TAG -> generateInlineReturnValue(subBuffer, tag, provider);
          default -> generateUnknownInlineTagValue(subBuffer, tag);
        }
      }
      else if (element instanceof PsiMarkdownCodeBlock markdownCodeBlock) {
        if (markdownCodeBlock.isInline()) {
          myPrinter.printInlineCode(subBuffer, element.getProject(), markdownCodeBlock.getLanguage(), markdownCodeBlock.getCodeText());
        } else {
          myPrinter.printCodeBlock(subBuffer, element.getProject(), markdownCodeBlock.getCodeLanguage(), markdownCodeBlock.getCodeText());
        }
      }
      else if (element instanceof PsiMarkdownReferenceLink link) {
        generateMarkdownLinkValue(link, subBuffer);
      }
      else if (element instanceof PsiMarkdownLink link) {
        collectElementText(subBuffer, link);
      }
      else {
        String text;
        if (element instanceof PsiWhiteSpace) {
          text = getWhitespacesBeforeLFWhenLeadingAsterisk(element);
        }
        else {
          text = element.getText();
        }
        if (element.getPrevSibling() instanceof PsiInlineDocTag tag && htmlCodeBlockContents == null && isCodeBlock(tag)) {
          // Remove following </pre> fragment and whitespaces
          text = StringUtil.trimStart(StringUtil.trimLeading(text), "</pre>");
        }
        if (htmlCodeBlockContents != null) {
          htmlCodeBlockContents = appendHtmlCodeBlockContents(text, subBuffer, htmlCodeBlockContents, codeBlockPrefix, codeBlockSuffix);
        }
        else {
          boolean preCode = false;
          int index = text.indexOf(BLOCKQUOTE_PRE_PREFIX);
          if (index < 0) {
            index = text.indexOf(PRE_CODE_PREFIX);
            preCode = true;
          }
          if (index >= 0) {
            if (preCode) {
              codeBlockPrefix = PRE_CODE_PREFIX;
              codeBlockSuffix = PRE_CODE_SUFFIX;
            }
            else {
              codeBlockPrefix = BLOCKQUOTE_PRE_PREFIX;
              codeBlockSuffix = BLOCKQUOTE_PRE_SUFFIX;
            }
            appendPlainText(subBuffer, text.substring(0, index));
            htmlCodeBlockContents = appendHtmlCodeBlockContents(
              text.substring(index + codeBlockPrefix.length()), subBuffer, new StringBuilder(), codeBlockPrefix, codeBlockSuffix);
          }
          else {
            appendPlainText(subBuffer, text);
          }
        }
      }
    }
    if (htmlCodeBlockContents != null) {
      subBuffer.append(codeBlockPrefix);
      appendPlainText(subBuffer, htmlCodeBlockContents.toString());
    }

    myPrinter.flushSubBuffer(buffer, subBuffer, isMarkdown);
  }

  private @Nullable StringBuilder appendHtmlCodeBlockContents(@NotNull String text, @NotNull StringBuilder buffer,
                                                              @NotNull StringBuilder htmlCodeBlockContents,
                                                              @NotNull String prefix, @NotNull String suffix) {
    int suffixIndex = text.indexOf(suffix);
    if (suffixIndex >= 0) {
      htmlCodeBlockContents.append(text, 0, suffixIndex);

      String contentString = htmlCodeBlockContents.toString();
      if (contentString.indexOf('<') >= 0 && BLOCKQUOTE_PRE_PREFIX.equals(prefix)) {
        buffer.append(prefix);
        appendPlainText(buffer, contentString);
        buffer.append(suffix);
      } 
      else {
        JavaDocInfoPrinter.CodeBlockType type = BLOCKQUOTE_PRE_PREFIX.equals(prefix)
                                                ? JavaDocInfoPrinter.CodeBlockType.BLOCKQUOTE_PRE
                                                : JavaDocInfoPrinter.CodeBlockType.PRE_CODE;
        myPrinter.printCodeBlockStart(buffer, null, JavaLanguage.INSTANCE, type);
        myPrinter.printHighlightedText(buffer, doHighlightCodeBlocks(), myProject, JavaLanguage.INSTANCE,
                                       StringUtil.unescapeXmlEntities(StringUtil.replaceUnicodeEscapeSequences(contentString))
                                         .replace("&nbsp;", " ")
                                         .replace("&#64;", "@"), getHighlightingSaturation());
        myPrinter.printCodeBlockEnd(buffer, type);
      }
      return null;
    }
    else {
      return htmlCodeBlockContents.append(text);
    }
  }

  private static void generateUnknownInlineTagValue(StringBuilder buffer, PsiInlineDocTag tag) {
    for (PsiElement child : tag.getChildren()) {
      if (PsiDocToken.isDocToken(child, INLINE_TAG_TOKENS)) continue;
      appendPlainText(buffer, child.getText());
    }
  }

  @Contract(mutates = "param1")
  private void generateSnippetValue(@NotNull StringBuilder buffer, @NotNull PsiInlineDocTag tag) {
    if (!(tag instanceof PsiSnippetDocTagImpl snippetTag)) {
      LOG.error("Snippet tag must have type PsiSnippetDocTag, but was" + tag.getClass(), tag.getText());
      return;
    }

    PsiSnippetDocTagValue value = snippetTag.getValueElement();
    if (value == null) {
      appendPlainText(buffer, snippetTag.getText());
      return;
    }
    PsiSnippetDocTagBody body = value.getBody();
    PsiSnippetAttributeList list = value.getAttributeList();
    PsiSnippetAttribute regionAttribute = list.getAttribute(PsiSnippetAttribute.REGION_ATTRIBUTE);
    String region = (regionAttribute == null || regionAttribute.getValue() == null) ? null : regionAttribute.getValue().getValue();
    PsiSnippetAttribute idAttr = list.getAttribute(PsiSnippetAttribute.ID_ATTRIBUTE);
    String id = idAttr == null || idAttr.getValue() == null ? null : idAttr.getValue().getValue();
    if (body != null) {
      List<Pair<PsiElement, TextRange>> files =
        InjectedLanguageManager.getInstance(snippetTag.getProject()).getInjectedPsiFiles(snippetTag);
      PsiElement element = files != null ? files.getFirst().first : null;
      myPrinter.printCodeBlockStart(buffer, id, getSnippetLanguage(list));
      generateSnippetBody(buffer, element != null ? element : body, region);
      myPrinter.printCodeBlockEnd(buffer);
    }
    else {
      PsiSnippetAttribute refAttribute = list.getAttribute(PsiSnippetAttribute.CLASS_ATTRIBUTE);
      if (refAttribute == null) {
        refAttribute = list.getAttribute(PsiSnippetAttribute.FILE_ATTRIBUTE);
      }
      if (refAttribute != null) {
        PsiSnippetAttributeValue attrValue = refAttribute.getValue();
        if (attrValue != null) {
          PsiReference ref = attrValue.getReference();
          PsiElement resolved = ref == null ? null : ref.resolve();
          if (resolved instanceof PsiFile file) {
            myPrinter.printCodeBlockStart(buffer, id, getSnippetLanguage(list));
            generateSnippetBody(buffer, file, region);
            myPrinter.printCodeBlockEnd(buffer);
          }
          else {
            String message = JavaBundle.message("javadoc.snippet.not.found", attrValue.getValue());
            myPrinter.printUnresolvedLink(buffer, message);
          }
        }
      }
    }
  }

  private static Language getSnippetLanguage(PsiSnippetAttributeList list) {
    PsiSnippetAttribute langAttr = list.getAttribute(PsiSnippetAttribute.LANG_ATTRIBUTE);
    if (langAttr == null) {
      return JavaLanguage.INSTANCE;
    }
    PsiSnippetAttributeValue attributeValue = langAttr.getValue();
    if (attributeValue == null) {
      return JavaLanguage.INSTANCE;
    }
    Language language = Language.findLanguageByID(langAttr.getValue().getValue());

    return language != null ? language : JavaLanguage.INSTANCE;
  }

  private void generateSnippetBody(@NotNull StringBuilder buffer, @NotNull PsiElement fileOrBody, @Nullable String region) {
    SnippetMarkup markup = fromElement(fileOrBody);
    if (!markup.hasMarkup(region)) {
      TextRange range = markup.getRegionRange(region);
      if (range == null) {
        myPrinter.printUnresolvedLink(buffer, JavaBundle.message("javadoc.snippet.region.not.found", region));
      }
      else if (fileOrBody instanceof PsiJavaFile) {
        // Normal Java highlighting is only for regions without markup
        generateJavaSnippetBody(buffer, fileOrBody,
                                e -> {
                                  TextRange textRange = e.getTextRange();
                                  return range.intersects(textRange) && markup.isTextPart(textRange);
                                });
      }
      else {
        buffer.append(markup.getTextWithoutMarkup(region));
      }
      return;
    }
    markup.visitSnippet(region, true, new SnippetVisitor() {
      @Override
      public void visitPlainText(@NotNull PlainText plainText,
                                 @NotNull List<@NotNull LocationMarkupNode> activeNodes) {
        String content = plainText.content();
        for (LocationMarkupNode node : activeNodes) {
          UnaryOperator<String> replacement;
          if (node instanceof Highlight highlight) {
            replacement = switch (highlight.type()) {
              case BOLD -> orig -> myPrinter.printBoldText(new StringBuilder(), orig).toString();
              case ITALIC -> orig -> myPrinter.printItalicText(new StringBuilder(), orig).toString();
              case HIGHLIGHTED -> {
                TextAttributes attributes =
                  QuickDocHighlightingHelper.getAttributes(EditorColors.TEXT_SEARCH_RESULT_ATTRIBUTES);
                yield orig -> getStyledSpan(true, attributes, orig);
              }
            };
          }
          else if (node instanceof Link link) {
            replacement = orig -> {
              return myPrinter.printLink(new StringBuilder(), link.target(), orig, link.linkType() == LinkType.LINKPLAIN).toString();
            };
          }
          else {
            throw new AssertionError(node.toString());
          }
          int pos = 0;
          StringBuilder sb = new StringBuilder();
          for (TextRange range : node.selector().ranges(content)) {
            sb.append(content, pos, range.getStartOffset());
            sb.append(replacement.apply(range.substring(content)));
            pos = range.getEndOffset();
          }
          sb.append(content, pos, content.length());
          content = sb.toString();
        }
        buffer.append(content);
      }

      @Override
      public void visitError(@NotNull ErrorMarkup errorMarkup) {
        myPrinter.printUnresolvedLink(buffer, "[" + errorMarkup.message() + "]").append('\n');
      }
    });
  }

  private void generateJavaSnippetBody(@NotNull StringBuilder buffer, @NotNull PsiElement element, @NotNull Predicate<PsiElement> filter) {
    PsiFile containingFile = element.getContainingFile();
    SyntaxTraverser.psiTraverser(containingFile)
      .filter(e -> e.getFirstChild() == null)
      .filter(e -> e.getTextLength() > 0)
      .filter(filter::test)
      .forEach(e -> {
        String text = e.getText();
        JavaDocHighlightingManager manager = getHighlightingManager();
        if (e instanceof PsiIdentifier) {
          PsiElement parent = e.getParent();
          if (parent instanceof PsiJavaCodeReferenceElement) {
            PsiElement resolve = ((PsiJavaCodeReferenceElement)parent).resolve();

            if (resolve instanceof PsiMember) {
              String label;
              boolean externalTarget = resolve.getContainingFile() != containingFile;
              if (doSemanticHighlightingOfLinks() || doHighlightCodeBlocks() && !externalTarget) {
                TextAttributes attributes = switch (resolve) {
                  case PsiClass ignored -> manager.getClassNameAttributes();
                  case PsiMethod ignored -> manager.getMethodCallAttributes();
                  case PsiField field -> externalTarget
                                         ? manager.getFieldDeclarationAttributes(field)
                                         : manager.getLocalVariableAttributes();
                  default -> null;
                };
                label = attributes != null ? getStyledSpan(true, attributes, text) : text;
              }
              else {
                label = text;
              }
              buffer.append(externalTarget ? generateLink(resolve, label) : label);
              return;
            }
          }
        }
        TextAttributes attributes = null;
        if (doHighlightCodeBlocks()) {
          if (e instanceof PsiKeyword) {
            attributes = manager.getKeywordAttributes();
          }
          else if (e instanceof PsiIdentifier) {
            attributes = switch (e.getParent()) {
              case PsiField ignored -> manager.getLocalVariableAttributes();
              case PsiParameter ignored -> manager.getParameterAttributes();
              case PsiTypeParameter ignored -> manager.getTypeParameterNameAttributes();
              case null, default -> null;
            };
          }
          else if (e instanceof PsiJavaToken) {
            IElementType tokenType = ((PsiJavaToken)e).getTokenType();
            if (tokenType == JavaTokenType.LBRACKET || tokenType == JavaTokenType.RBRACKET) {
              attributes = manager.getBracketsAttributes();
            }
            else if (tokenType == JavaTokenType.LBRACE || tokenType == JavaTokenType.RBRACE) {
              attributes = manager.getParenthesesAttributes();
            }
            else if (tokenType == JavaTokenType.COMMA) {
              attributes = manager.getCommaAttributes();
            }
            else if (tokenType == JavaTokenType.DOT) {
              attributes = manager.getDotAttributes();
            }
            else if (tokenType == JavaTokenType.NULL_KEYWORD ||
                     tokenType == JavaTokenType.TRUE_KEYWORD ||
                     tokenType == JavaTokenType.FALSE_KEYWORD) {
              attributes = manager.getKeywordAttributes();
            }
            else if (ElementType.OPERATION_BIT_SET.contains(tokenType)) {
              attributes = manager.getOperationSignAttributes();
            }
          }
        }
        buffer.append(attributes != null ? getStyledSpan(true, attributes, text) : StringUtil.escapeXmlEntities(text));
      });
  }

  @Contract(mutates = "param1")
  private void generateInlineReturnValue(@NotNull StringBuilder buffer,
                                         @NotNull PsiInlineDocTag tag,
                                         InheritDocProvider<PsiElement[]> provider) {
    // According to the spec (https://docs.oracle.com/en/java/javase/16/docs/specs/javadoc/doc-comment-spec.html#return), the format is "Returns <description>."
    buffer.append("Returns ");
    final var elements = Arrays.stream(tag.getDataElements())
      .dropWhile(e -> e instanceof PsiWhiteSpace)
      .toArray(PsiElement[]::new);
    generateValue(buffer, elements, 0, provider);
    buffer.append(".");
  }

  @Contract(pure = true)
  private static String getWhitespacesBeforeLFWhenLeadingAsterisk(PsiElement element) {
    final PsiElement sibling = element.getNextSibling();
    if (sibling == null || !PsiDocToken.isDocToken(sibling, JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS)) {
      return element.getText();
    }

    final int lf = element.getText().lastIndexOf('\n');
    return lf == -1 ? element.getText() : element.getText().substring(0, lf + 1);
  }

  @Contract(mutates = "param1")
  private static void generateIndexValue(@NotNull StringBuilder buffer, @NotNull PsiInlineDocTag tag) {
    final PsiDocTagValue indexTagValue = PsiTreeUtil.findChildOfType(tag, PsiDocTagValue.class);
    if (indexTagValue != null) {
      buffer.append(indexTagValue.getText());
      return;
    }

    // probably the index value is inside double quotes, so let's extract it
    final PsiElement[] elements = tag.getDataElements();
    final int first = getFirstIndexOfElementWithQuote(elements);
    if (first == -1) return;

    final PsiElement indexValueStart = elements[first];
    final String indexValueText = indexValueStart.getText();
    final int quoteBeginIdx = indexValueText.indexOf('"');
    final int quoteEndIdx = indexValueText.lastIndexOf('"');
    if (quoteBeginIdx != quoteEndIdx) {
      buffer.append(indexValueText, quoteBeginIdx + 1, quoteEndIdx);
      return;
    }

    buffer.append(indexValueText, quoteBeginIdx + 1, indexValueText.length());

    for (int i = first + 1, length = elements.length; i < length; i++) {
      final PsiElement element = elements[i];
      if (element instanceof PsiWhiteSpace || PsiDocToken.isDocToken(element, JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS)) continue;

      buffer.append(' ');
      final String text = element.getText();
      final int indexOfQuote = text.indexOf('"');
      final int until = indexOfQuote == -1 ? text.length() : indexOfQuote;
      buffer.append(text, 0, until);

      if (indexOfQuote != -1) {
        return;
      }
    }
  }

  @Contract(pure = true)
  private static int getFirstIndexOfElementWithQuote(PsiElement[] elements) {
    for (int i = 0, length = elements.length; i < length; i++) {
      final PsiElement e = elements[i];
      if (e instanceof PsiWhiteSpace || PsiDocToken.isDocToken(e, JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS)) continue;

      if (e.textContains('"')) {
        return i;
      }
    }
    return -1;
  }

  /// @return Whether the tag should be represented as a colored code block
  private static boolean isCodeBlock(PsiInlineDocTag tag) {
    return CODE_TAG.equals(tag.getName()) && isInPre(tag, true);
  }

  private void generateCodeValue(PsiInlineDocTag tag, StringBuilder buffer) {
    StringBuilder codeSnippetBuilder = new StringBuilder();
    generateLiteralValue(codeSnippetBuilder, tag, false);

    if (isCodeBlock(tag)) {
      // remove excess whitespaces between tags e.g. in `<pre>  {@code`
      int lastNonWhite = buffer.length() - 1;
      while (Character.isWhitespace(buffer.charAt(lastNonWhite))) lastNonWhite--;
      buffer.setLength(lastNonWhite + 1);
      // Remove preceding <pre> fragment
      StringUtil.trimEnd(buffer, "<pre>");
      myPrinter.printCodeBlock(buffer, tag.getProject(), tag.getLanguage(), codeSnippetBuilder.toString());
    } else {
      String codeSnippet = codeSnippetBuilder.toString().replace("\n", "").trim();
      myPrinter.printInlineCode(buffer, tag.getProject(), tag.getLanguage(), codeSnippet);
    }
  }

  private void generateLiteralValue(StringBuilder buffer, PsiDocTag tag, boolean doEscaping) {
    StringBuilder tmpBuffer = new StringBuilder();
    PsiElement[] children = tag.getChildren();
    int start = 2; // process all children except tag opening/closing elements
    for (int i = start; i < children.length - 1; i++) {
      PsiElement child = children[i];
      if (isLeadingAsterisks(child)) continue;
      String elementText = child.getText();
      if (child instanceof PsiWhiteSpace) {
        if (i == start && elementText.charAt(0) == ' ') {
          // remove the first space between the tag name and the intended content
          elementText = elementText.substring(1);
        }
        int pos = elementText.lastIndexOf('\n');
        if (pos >= 0) elementText = elementText.substring(0, pos + 1); // skip whitespace before leading asterisk
      }
      appendPlainText(tmpBuffer, doEscaping ? StringUtil.escapeXmlEntities(elementText) : elementText);
    }
    if ((mySdkVersion == null || mySdkVersion.isAtLeast(JavaSdkVersion.JDK_1_8)) && isInPre(tag, false)) {
      buffer.append(tmpBuffer);
    }
    else {
      buffer.append(StringUtil.trimLeading(tmpBuffer));
    }
  }

  private static boolean isInPre(@NotNull PsiElement element, boolean strict) {
    return JavaDocUtil.isInHtmlTag(element, "pre", strict);
  }

  private static void appendPlainText(StringBuilder buffer, String text) {
    buffer.append(StringUtil.replaceUnicodeEscapeSequences(text));
  }

  protected boolean isLeadingAsterisks(@Nullable PsiElement element) {
    return PsiDocToken.isDocToken(element, JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS);
  }

  private void generateLinkValue(PsiInlineDocTag tag, StringBuilder buffer, boolean plainLink) {
    PsiElement[] tagElements = tag.getDataElements();
    PsiElement ref = getRefElement(tagElements);
    String label = getLinkLabel(tagElements, ref);
    StringBuilder b = new StringBuilder();
    if (ref != null) {
      collectElementText(b, ref);
    }
    else {
      collectElementText(b, tag, false);
    }
    PsiElement context = myElement != null ? myElement : tag;
    if (ref instanceof PsiDocFragmentRef) context = ref;
    generateLink(buffer, b.toString(), label, context, plainLink, !hasLinkLabel(tagElements, ref));
  }

  private void generateMarkdownLinkValue(PsiMarkdownReferenceLink referenceLink, StringBuilder buffer) {
    PsiElement reference = referenceLink.getLinkElement();
    PsiElement label = referenceLink.getLabel();

    String referenceText = reference != null ? reference.getText() : "";
    String labelText = label instanceof PsiMarkdownReferenceLabel referenceLabel ? referenceLabel.getLabelText() : null;

    // JEP 467 requires reference brackets to be escaped, remove the escape to match the reference
    referenceText = referenceText.replace("\\[", "[").replace("\\]", "]");
    generateLink(buffer, referenceText, labelText, myElement != null ? myElement : referenceLink.getChildren()[0],
                 !referenceLink.isShortLink());
  }

  private void generateValueValue(PsiInlineDocTag tag, StringBuilder buffer, PsiElement element) {
    String text = getRefText(tag.getDataElements());
    PsiDocFormatString formatString = PsiTreeUtil.findChildOfType(element, PsiDocFormatString.class);
    PsiField valueField = null;
    if (text.isEmpty()) {
      if (myElement instanceof PsiField) valueField = (PsiField)myElement;
    }
    else {
      if (text.indexOf('#') == -1) {
        text = '#' + text;
      }
      PsiElement target = null;
      try {
        target = JavaDocUtil.findReferenceTarget(PsiManager.getInstance(myProject), text, myElement);
      }
      catch (IndexNotReadyException e) {
        LOG.debug(e);
      }
      if (target instanceof PsiField) {
        valueField = (PsiField)target;
      }
    }

    Object value = null;
    if (valueField != null) {
      PsiExpression initializer = valueField.getInitializer();
      value = DumbService.isDumb(myProject) ? null : JavaConstantExpressionEvaluator.computeConstantExpression(initializer, false);
      if (formatString != null) {
        value = String.format(formatString.getText(), value);
      }
      else if (value instanceof String) {
        value = '"' + value.toString() + '"';
      }
    }

    if (value != null) {
      String valueText = StringUtil.escapeXmlEntities(value.toString());
      if (valueField.equals(myElement)) {
        buffer.append(valueText); // don't generate link to itself
      }
      else {
        myPrinter.printLink(buffer, valueField, valueText, true);
      }
    }
    else {
      buffer.append(element.getText());
    }
  }

  protected String getLinkLabel(PsiElement[] tagElements, @Nullable PsiElement ref) {
    if (!hasLinkLabel(tagElements, ref)) return null;

    StringBuilder buffer = new StringBuilder();
    Arrays.stream(tagElements)
      .skip(ref == null ? 0 : ContainerUtil.indexOf(tagElements, e -> e == ref) + 1)
      .forEach(element -> collectElementText(buffer, element));
    return buffer.toString().trim();
  }

  private String getRefText(PsiElement[] tagElements) {
    StringBuilder buffer = new StringBuilder();
    PsiElement ref =  getRefElement(tagElements);
    if (ref != null) collectElementText(buffer, ref);
    return buffer.toString().trim();
  }

  private @Nullable PsiElement getRefElement(PsiElement[] tagElements) {
    for (PsiElement element : tagElements) {
      if (element instanceof PsiWhiteSpace) { continue; }
      if (element instanceof PsiDocToken && element.getText().isBlank())  { continue; }
      if (isRefElement(element)) return element;
      break;
    }
    return null;
  }

  /**
   * @return true if {@code element} is the reference from a link. E.g. {@code String} in {@code {@link String myLink}}.
   */
  protected boolean isRefElement(PsiElement element) {
    return switch (element) {
      case PsiDocMethodOrFieldRef ignored -> true;
      case PsiDocFragmentRef ignored -> true;
      case TreeElement treeElement when treeElement.getTokenType() == JavaDocElementType.DOC_REFERENCE_HOLDER -> true;
      case PsiDocTagValue docTagValue -> {
        PsiElement firstChild = docTagValue.getFirstChild();
        yield firstChild instanceof PsiJavaModuleReferenceElement || firstChild instanceof PsiJavaModuleReference;
      }
      default -> false;
    };
  }

  /**
   * Returns true if the link has a custom label.
   */
  private static boolean hasLinkLabel(PsiElement[] tagElements, PsiElement ref) {
    return !(ContainerUtil.and(tagElements, element -> element == ref || element.getText().isBlank()));
  }

  protected void collectElementText(StringBuilder buffer, PsiElement element) {
    collectElementText(buffer, element, true);
  }

  protected void collectElementText(StringBuilder buffer, PsiElement element, boolean visitTag) {
    element.accept(new PsiRecursiveElementWalkingVisitor() {
      @Override
      public void visitElement(@NotNull PsiElement subElement) {
        if (subElement instanceof PsiInlineDocTag inlineDocTag && ((element != subElement) || visitTag)) {
          generateValue(buffer, new PsiElement[] {inlineDocTag}, ourEmptyElementsProvider);
          return;
        }

        super.visitElement(subElement);
        if (subElement instanceof PsiWhiteSpace ||
            subElement instanceof PsiJavaToken ||
            subElement instanceof PsiDocToken &&
            ((PsiDocToken)subElement).getTokenType() != JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS) {
          buffer.append(subElement.getText());
        }
      }
    });
  }

  private void generateDeprecatedSection(StringBuilder buffer, PsiDocComment comment) {
    if (comment.isMarkdownComment() &&
        comment.getOwner() instanceof PsiModifierListOwner owner &&
        !owner.hasAnnotation(CommonClassNames.JAVA_LANG_DEPRECATED)) {
      return;
    }
    generateSingleTagSection(buffer, comment, "deprecated", JavaBundle.messagePointer("javadoc.deprecated"));
  }

  private void generateSingleTagSection(StringBuilder buffer,
                                        PsiDocComment comment,
                                        String tagName,
                                        Supplier<String> computePresentableName) {
    generateSingleTagSection(buffer, computePresentableName, comment.findTagByName(tagName));
  }

  private void generateSingleTagSection(StringBuilder buffer, Supplier<String> computePresentableName, PsiDocTag tag) {
    if (tag != null) {
      startHeaderSection(buffer, computePresentableName.get());
      myPrinter.printParagraph(buffer);
      final PsiElement[] elements = Arrays.stream(tag.getChildren())
        .skip(1)
        .filter(e -> e.getNode().getElementType() != JavaDocTokenType.DOC_COMMENT_LEADING_ASTERISKS)
        .toArray(PsiElement[]::new);

      generateValue(buffer, elements, ourEmptyElementsProvider);
      myPrinter.printSectionEnd(buffer);
    }
  }

  /// Variant of [#generateSingleTagSection(StringBuilder, PsiDocComment, String, Supplier)] that accounts for multiple instance of the same tag
  private void generateMultiTagSection(StringBuilder buffer,
                                       PsiDocComment comment,
                                       String tagName,
                                       Supplier<String> computePresentableName) {
    PsiDocTag[] tags = comment.findTagsByName(tagName);
    if (tags.length > 0) {
      startHeaderSection(buffer, computePresentableName.get());
      myPrinter.printParagraph(buffer);
      for (int i = 0; i < tags.length; i++) {
        StringBuilder tmp = new StringBuilder();
        generateValue(tmp, tags[i].getDataElements(), ourEmptyElementsProvider);
        buffer.append(tmp.toString().trim());
        if (i < tags.length - 1) {
          buffer.append(", ");
        }
      }
      myPrinter.printSectionEnd(buffer);
    }
  }

  private void generateSinceSection(StringBuilder buffer, PsiDocComment comment) {
    generateMultiTagSection(buffer, comment, "since", JavaBundle.messagePointer("javadoc.since"));
  }

  protected void generateSeeAlsoSection(StringBuilder buffer, PsiDocComment comment) {
    PsiDocTag[] tags = comment.findTagsByName("see");
    if (tags.length > 0) {
      startHeaderSection(buffer, JavaBundle.message("javadoc.see.also"));
      myPrinter.printParagraph(buffer);
      StringBuilder subBuffer = new StringBuilder();
      for (int i = 0; i < tags.length; i++) {
        PsiDocTag tag = tags[i];
        PsiElement[] elements = dataElementWithSpaces(tag);
        if (elements.length > 0) {
          PsiElement ref = getRefElement(elements);
          String linkLabel = getLinkLabel(elements, ref);
          if (StringUtil.startsWithChar(linkLabel, '<')) {
            subBuffer.append(linkLabel);
          }
          else if (StringUtil.startsWithChar(linkLabel, '"')) {
            appendPlainText(buffer, linkLabel);
          }
          else {
            boolean plain = hasLinkLabel(elements, ref);
            generateLink(subBuffer, ref != null ? ref.getText() : tag.getText(), plain ? linkLabel : null,
                         myElement != null ? myElement : tag, plain);
          }
        }
        myPrinter.flushSubBuffer(buffer, subBuffer, comment.isMarkdownComment());
        if (i < tags.length - 1) {
          buffer.append(",");
          myPrinter.printLineBreak(buffer);
        }
      }
      myPrinter.printSectionEnd(buffer);
    }
  }

  private void generateParametersSection(StringBuilder buffer, PsiMethod method, PsiDocComment comment) {
    PsiParameter[] params = method.getParameterList().getParameters();
    PsiDocTag[] localTags = comment != null ? comment.findTagsByName("param") : PsiDocTag.EMPTY_ARRAY;
    List<ParamInfo> collectedTags = new ArrayList<>();
    for (int i = 0; i < params.length; i++) {
      PsiParameter param = params[i];
      String presentableName = generateOneParameterPresentableName(param);
      DocTagLocator<PsiDocTag> tagLocator = parameterLocator(i);
      ParamInfo parmTag = findDocTag(localTags, param.getName(), presentableName, method, tagLocator);
      if (parmTag != null) {
        collectedTags.add(parmTag);
      }
    }
    generateParametersSection(buffer, CodeInsightBundle.message("javadoc.parameters"), collectedTags);
  }

  private void generateTypeParametersSection(StringBuilder buffer, PsiMethod method, PsiDocComment comment) {
    PsiDocTag[] localTags = comment == null ? PsiDocTag.EMPTY_ARRAY : comment.findTagsByName("param");
    PsiTypeParameter[] typeParameters = method.getTypeParameters();
    List<ParamInfo> collectedTags = new ArrayList<>();
    for (int i = 0; i < typeParameters.length; i++) {
      PsiTypeParameter typeParameter = typeParameters[i];
      String presentableName = generateOneTypeParameterPresentableName(typeParameter);
      DocTagLocator<PsiDocTag> tagLocator = typeParameterLocator(i);
      ParamInfo parmTag = findDocTag(localTags, "<" + typeParameter.getName() + ">", presentableName, method, tagLocator);
      if (parmTag != null) {
        collectedTags.add(parmTag);
      }
    }
    generateParametersSection(buffer, JavaBundle.message("javadoc.type.parameters"), collectedTags);
  }

  private void generateParametersSection(StringBuilder buffer, String titleMessage, List<ParamInfo> collectedTags) {
    if (!collectedTags.isEmpty()) {
      startHeaderSection(buffer, titleMessage);
      for (int i = 0; i < collectedTags.size(); i++) {
        if (i > 0) myPrinter.printLineBreak(buffer);
        buffer.append(generateOneParameter(collectedTags.get(i)));
      }
      myPrinter.printSectionEnd(buffer);
    }
  }

  private @Nullable ParamInfo findDocTag(PsiDocTag[] localTags,
                                         String paramName,
                                         String presentableName,
                                         PsiMethod method,
                                         DocTagLocator<PsiDocTag> tagLocator) {
    PsiDocTag localTag = getTagByName(localTags, paramName);
    if (localTag != null) {
      return new ParamInfo(presentableName, localTag, new InheritDocProvider<>() {
        @Override
        public @Nullable InheritDocContext<PsiDocTag> getInheritDoc(@Nullable PsiDocTagValue target) {
          return findInheritDocTag(method, tagLocator, target);
        }

        @Override
        public @Nullable PsiClass getElement() {
          return method.getContainingClass();
        }
      });
    }
    if (isRendered()) return null;
    InheritDocContext<PsiDocTag> docInfo = findInheritDocTag(method, tagLocator, null);
    return docInfo == null ? null : new ParamInfo(presentableName, docInfo);
  }

  private String generateOneParameter(ParamInfo tag) {
    PsiElement[] elements = dataElementWithSpaces(tag.docTag);
    if (elements.length == 0) return "";
    String text = elements[0].getText();
    StringBuilder buffer = new StringBuilder();
    myPrinter.printParameterName(buffer, tag.presentableName);
    StringBuilder descriptionBuffer = new StringBuilder();
    generateValue(descriptionBuffer, tag, elements, text);
    if (!StringUtil.isEmptyOrSpaces(descriptionBuffer)) {
      buffer.append(" &ndash; ").append(descriptionBuffer);
    }
    return buffer.toString();
  }

  private void generateReturnsSection(StringBuilder buffer, PsiMethod method, PsiDocComment comment) {
    PsiDocTag tag = comment == null ? null : new ReturnTagLocator().find(method, comment);
    InheritDocContext<PsiDocTag> docInfo = tag == null ? null : new InheritDocContext<>(tag, new InheritDocProvider<>() {
      @Override
      public @Nullable InheritDocContext<PsiDocTag> getInheritDoc(@Nullable PsiDocTagValue target) {
        return findInheritDocTag(method, new ReturnTagLocator(), target);
      }

      @Override
      public @Nullable PsiClass getElement() {
        return method.getContainingClass();
      }
    });

    if (!isRendered() && docInfo == null && myElement instanceof PsiMethod) {
      docInfo = findInheritDocTag((PsiMethod)myElement, new ReturnTagLocator(), null);
    }

    if (docInfo != null && docInfo.element != null) {
      startHeaderSection(buffer, CodeInsightBundle.message("javadoc.returns"));
      myPrinter.printParagraph(buffer);
      generateValue(buffer, dataElementWithSpaces(docInfo.element), mapProvider(docInfo.provider, false));
      myPrinter.printSectionEnd(buffer);
    }
  }

  private static PsiDocTag[] getThrowsTags(PsiDocComment comment) {
    if (comment == null) return PsiDocTag.EMPTY_ARRAY;
    PsiDocTag[] tags1 = comment.findTagsByName("throws");
    PsiDocTag[] tags2 = comment.findTagsByName("exception");
    return ArrayUtil.mergeArrays(tags1, tags2);
  }

  private static boolean areWeakEqual(String one, String two) {
    return one.equals(two) || one.endsWith('.' + two) || two.endsWith('.' + one);
  }

  private void generateThrowsSection(StringBuilder buffer, PsiMethod method, PsiDocComment comment) {
    final PsiDocTag[] throwsJavadocTags = getThrowsTags(comment);
    final PsiJavaCodeReferenceElement[] methodThrows = isRendered()
                                                       ? PsiJavaCodeReferenceElement.EMPTY_ARRAY
                                                       : method.getThrowsList().getReferenceElements();
    if (throwsJavadocTags.length + methodThrows.length == 0) return;

    startHeaderSection(buffer, CodeInsightBundle.message("javadoc.throws"));
    Set<String> documentedExceptions = new HashSet<>(throwsJavadocTags.length);
    for (PsiDocTag tag : throwsJavadocTags) {
      myPrinter.printParagraph(buffer);
      PsiElement[] dataElements = dataElementWithSpaces(tag);
      if (dataElements.length == 0) continue;
      PsiElement child = dataElements[0].getFirstChild();
      if (child == null) continue;
      PsiElement grandChild = child.getFirstChild();
      if (!(grandChild instanceof PsiJavaCodeReferenceElement reference)) continue;
      if (reference.resolve() instanceof PsiClass target) {
        generateLink(buffer, target);
      }
      else {
        generateLink(buffer, dataElements[0].getText(), null, method, false);
      }
      documentedExceptions.add(reference.getQualifiedName());
      if (dataElements.length < 2) continue;

      buffer.append(" &ndash; ");
      final PsiInlineDocTag inheritDocTag = (PsiInlineDocTag) ContainerUtil.find(tag.getChildren(), childTag -> {
        return childTag instanceof PsiInlineDocTag inlineDocTag && inlineDocTag.getName().equals(INHERIT_DOC_TAG);
      });
      final InheritDocContext<PsiDocTag> tagToInheritDocProvider =
        findInheritDocTag(method, exceptionLocator(reference.getQualifiedName()), inheritDocTag != null ? inheritDocTag.getValueElement() : null);

      generateValue(buffer, dataElements, 1, tagToInheritDocProvider == null ? null : new InheritDocProvider<>() {
        @Override
        public @NotNull InheritDocContext<PsiElement[]> getInheritDoc(@Nullable PsiDocTagValue target) {
          if (tagToInheritDocProvider.element == null) {
            return new InheritDocContext<>(null, null);
          }
          final PsiElement[] result = Arrays.stream(tagToInheritDocProvider.element.getDataElements())
            .skip(1)
            .toArray(PsiElement[]::new);

          return new InheritDocContext<>(result, null);
        }

        @Override
        public @Nullable PsiClass getElement() {
          if (tagToInheritDocProvider.provider == null) {
            return null;
          }
          return tagToInheritDocProvider.provider.getElement();
        }
      });
    }
    for (PsiJavaCodeReferenceElement exception : methodThrows) {
      if (documentedExceptions.contains(exception.getQualifiedName())) continue;
      myPrinter.printParagraph(buffer);
      if (exception.resolve() instanceof PsiClass target) generateLink(buffer, target);
      else generateLink(buffer, exception.getText(), null, method, false);
    }
    myPrinter.printSectionEnd(buffer);
  }

  @Contract(mutates = "param1")
  private void generateLink(@NotNull StringBuilder buffer, @NotNull PsiClass target) {
    final String label = JavaDocUtil.getLabelText(target.getProject(), target.getManager(), target.getName(), target);
    appendMaybeUnresolvedLink(buffer, target, label, target.getProject(), false);
  }

  private @Nullable @NlsSafe String generateLink(@NotNull PsiElement element, String label) {
    StringBuilder linkBuilder = new StringBuilder();
    myPrinter.printLink(linkBuilder, element, label, false);
    return linkBuilder.isEmpty() ? null : linkBuilder.toString();
  }

  private void generateSuperMethodsSection(StringBuilder buffer, PsiMethod method, boolean overrides) {
    PsiClass parentClass = method.getContainingClass();
    if (parentClass == null) return;
    if (parentClass.isInterface() && !overrides) return;
    PsiMethod[] supers = method.findSuperMethods();
    Arrays.sort(supers, Comparator.comparing(m -> {
      PsiClass aClass = m.getContainingClass();
      return aClass == null ? null : aClass.getName();
    }));
    if (supers.length == 0) return;
    boolean headerGenerated = false;
    for (PsiMethod superMethod : supers) {
      boolean isAbstract = superMethod.hasModifierProperty(PsiModifier.ABSTRACT);
      if (overrides) {
        if (parentClass.isInterface() != isAbstract) continue;
      }
      else {
        if (!isAbstract) continue;
      }
      PsiClass superClass = superMethod.getContainingClass();
      if (superClass == null) continue;
      if (!headerGenerated) {
        startHeaderSection(buffer, JavaBundle.message(overrides ? "javadoc.method.overrides" : "javadoc.method.specified.by"));
        myPrinter.printParagraph(buffer);
        headerGenerated = true;
      }
      else {
        myPrinter.printLineBreak(buffer);
      }

      StringBuilder methodBuffer = new StringBuilder();
      String label1 = getStyledSpan(doSemanticHighlightingOfLinks(),
                                    getHighlightingManager().getMethodDeclarationAttributes(superMethod), superMethod.getName());
      myPrinter.printLink(methodBuffer, superMethod, label1, false);
      StringBuilder classBuffer = new StringBuilder();
      String label = getStyledSpan(doSemanticHighlightingOfLinks(),
                                   getHighlightingManager().getClassDeclarationAttributes(superClass), superClass.getName());
      myPrinter.printLink(classBuffer, superClass, label, false);
      if (superClass.isInterface()) {
        buffer.append(JavaBundle.message("javadoc.method.in.interface", methodBuffer.toString(), classBuffer.toString()));
      }
      else {
        buffer.append(JavaBundle.message("javadoc.method.in.class", methodBuffer.toString(), classBuffer.toString()));
      }
    }
    if (headerGenerated) {
      myPrinter.printSectionEnd(buffer);
    }
  }

  /**
   * @param refText The text of the target element.
   * @param label   An optional user-defined label. When not null, it will always be used as the link text.
   * @return Length of the generated label.
   */
  int generateLink(StringBuilder buffer, String refText, String label, @NotNull PsiElement context, boolean plainLink) {
    return generateLink(buffer, refText, label, /* myElement != null ? myElement :*/ context, plainLink, !plainLink);
  }

  /**
   * @param refText             The text of the target element.
   * @param label               An optional user-defined label. When not null, it will always be used as the link text.
   * @param shouldHighlightLabel True if syntax highlighting should be applied to the link (package, class, …).
   * @return Length of the generated label.
   */
  int generateLink(StringBuilder buffer, String refText, String label, @NotNull PsiElement context, boolean plainLink, boolean shouldHighlightLabel) {
    // Resolve link target
    LOG.assertTrue(refText != null, "refText appears to be null.");
    PsiElement target = null;
    try {
      target = JavaDocUtil.findReferenceTarget(context.getManager(), refText, context, false);
    }
    catch (IndexNotReadyException e) {
      LOG.debug(e);
    }

    // Resolve link text
    String linkLabel = label;
    if (label == null) {
      PsiManager manager = context.getManager();
      linkLabel = JavaDocUtil.getLabelText(manager.getProject(), manager, refText, context);
    }

    appendMaybeUnresolvedLink(buffer, target, linkLabel, context.getProject(), plainLink, shouldHighlightLabel);
    return StringUtil.stripHtml(linkLabel, true).length();
  }

  public void appendMaybeUnresolvedLink(
    StringBuilder buffer,
    @Nullable PsiElement target,
    String label,
    @NotNull Project project,
    boolean plainLink
  ) {
    appendMaybeUnresolvedLink(buffer, target, label, project, plainLink, true);
  }

  /**
   * @param canHighlightLink false if the link should not receive syntax highlighting (e.g., it has a custom label)
   */
  public void appendMaybeUnresolvedLink(
    StringBuilder buffer,
    @Nullable PsiElement target,
    String label,
    @NotNull Project project,
    boolean plainLink,
    boolean canHighlightLink
  ) {
    if (target == null && DumbService.isDumb(project)) {
      buffer.append(label);
    }
    else if (target == null) {
      myPrinter.printUnresolvedLink(buffer, label);
    }
    else {
      boolean doHighlight = canHighlightLink && ((myIsSignatureGenerationInProgress && doHighlightSignatures() || doSemanticHighlightingOfLinks()));
      String highlightedLabel = doHighlight ? tryHighlightLinkLabel(target, label) : label;
      myPrinter.printLink(buffer, target, highlightedLabel, plainLink);
    }
  }

  /**
   * If highlighted links has the same color as highlighted inline code blocks they will be indistinguishable.
   * In this case we should change link color to standard hyperlink color which we believe is apriori different.
   */
  private @NotNull TextAttributes tuneAttributesForLink(@NotNull TextAttributes attributes) {
    EditorColorsScheme globalScheme = QuickDocHighlightingHelper.getColorScheme();
    TextAttributes defaultText = globalScheme.getAttributes(HighlighterColors.TEXT);
    TextAttributes identifier = globalScheme.getAttributes(DefaultLanguageHighlighterColors.IDENTIFIER);

    if (!myIsSignatureGenerationInProgress &&
        (Objects.equals(attributes.getForegroundColor(), defaultText.getForegroundColor())
         || Objects.equals(attributes.getForegroundColor(), identifier.getForegroundColor()))) {
      TextAttributes tuned = attributes.clone();
      if (ApplicationManager.getApplication().isUnitTestMode()) {
        tuned.setForegroundColor(globalScheme.getAttributes(CodeInsightColors.HYPERLINK_ATTRIBUTES).getForegroundColor());
      }
      else {
        tuned.setForegroundColor(globalScheme.getColor(DefaultLanguageHighlighterColors.DOC_COMMENT_LINK));
      }
      return tuned;
    }
    return attributes;
  }

  private @NotNull String tryHighlightLinkLabel(@NotNull PsiElement element, @NotNull String label) {
    return switch (element) {
      case PsiClass aClass ->
        getStyledSpan(true, tuneAttributesForLink(getHighlightingManager().getClassDeclarationAttributes(aClass)), label);
      case PsiPackage ignored -> getStyledSpan(true, tuneAttributesForLink(getHighlightingManager().getClassNameAttributes()), label);
      case PsiMethod method -> tryHighlightLinkOnClassMember(
        method, tuneAttributesForLink(getHighlightingManager().getMethodDeclarationAttributes(method)), label);
      case PsiField field -> tryHighlightLinkOnClassMember(
        field, tuneAttributesForLink(getHighlightingManager().getFieldDeclarationAttributes(field)), label);
      default -> getHighlightedByLexerAndEncodedAsHtmlCodeSnippet(element.getProject(), element.getLanguage(), label);
    };
  }

  private @NotNull String tryHighlightLinkOnClassMember(
    @NotNull PsiMember member,
    @NotNull TextAttributes labelAttributes,
    @NotNull String label
  ) {
    StringBuilder buffer = new StringBuilder();
    int openParenIndex = label.indexOf("(");
    if (openParenIndex == -1) openParenIndex = label.length();
    int classNameIndex = label.substring(0, openParenIndex).lastIndexOf(".");
    if (classNameIndex != -1) {
      PsiClass containingClass = member.getContainingClass();
      TextAttributes containingClassAttributes =
        containingClass != null ? getHighlightingManager().getClassDeclarationAttributes(containingClass)
                                : getHighlightingManager().getClassNameAttributes();
      containingClassAttributes = tuneAttributesForLink(containingClassAttributes);
      appendStyledSpan(true, buffer, containingClassAttributes, label.substring(0, classNameIndex));
      appendStyledSpan(true, buffer, getHighlightingManager().getDotAttributes(), ".");
    }
    classNameIndex++;
    appendStyledSpan(true, buffer, labelAttributes, label.substring(classNameIndex, openParenIndex));
    if (openParenIndex == label.length()) return buffer.toString();
    myPrinter.printHighlightedText(buffer, true, member.getProject(), member.getLanguage(), label.substring(openParenIndex),
                                   getHighlightingSaturation());
    return buffer.toString();
  }

  /**
   * @return Length of the generated label.
   */
  public int generateType(StringBuilder buffer, PsiType type, PsiElement context) {
    return generateType(buffer, type, context, true);
  }

  /**
   * @return Length of the generated label.
   */
  public int generateType(StringBuilder buffer, PsiType type, PsiElement context, boolean generateLink) {
    return generateType(buffer, type, context, generateLink, false);
  }

  /**
   * @return Length of the generated label.
   */
  public int generateType(StringBuilder buffer, PsiType type, PsiElement context, boolean generateLink, boolean useShortNames) {
    if (type instanceof PsiArrayType arrayType) {
      int len = generateType(buffer, arrayType.getDeepComponentType(), context, generateLink, useShortNames);

      int dimensions = arrayType.getArrayDimensions();
      PsiType curType = arrayType;
      for (int i = 0; i < dimensions; i++) {
        len += generateTypeAnnotations(buffer, curType, context, generateLink, true);
        if (i == dimensions - 1 && type instanceof PsiEllipsisType) {
          buffer.append("...");
          len += 3;
        }
        else {
          appendStyledSpan(buffer, getHighlightingManager().getBracketsAttributes(), "[]");
          len += 2;
        }
        curType = ((PsiArrayType)curType).getComponentType();
      }
      return len;
    }

    int typAnnoLength = generateTypeAnnotations(buffer, type, context, generateLink, false);

    if (type instanceof PsiPrimitiveType) {
      String text = type.getCanonicalText();
      appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), StringUtil.escapeXmlEntities(text));
      return typAnnoLength + text.length();
    }

    if (type instanceof PsiCapturedWildcardType) {
      type = ((PsiCapturedWildcardType)type).getWildcard();
    }

    if (type instanceof PsiWildcardType wt) {
      appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), "?");
      PsiType bound = wt.getBound();
      if (bound != null) {
        String keyword = wt.isExtends() ? " extends " : " super ";
        appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), keyword);
        return typAnnoLength + generateType(buffer, bound, context, generateLink, useShortNames) + 1 + keyword.length();
      }
      else {
        return typAnnoLength + 1;
      }
    }

    if (type instanceof PsiClassType) {
      PsiClass psiClass = null;
      PsiSubstitutor psiSubst = null;
      try {
        PsiClassType.ClassResolveResult result = ((PsiClassType)type).resolveGenerics();
        psiClass = result.getElement();
        psiSubst = result.getSubstitutor();
      }
      catch (IndexNotReadyException e) {
        LOG.debug(e);
      }

      if (psiClass == null) {
        if (DumbService.isDumb(context.getProject())) {
          String text = ((PsiClassType)type).getClassName();
          buffer.append(StringUtil.escapeXmlEntities(text));
          return typAnnoLength + text.length();
        }
        String canonicalText = type.getCanonicalText();
        myPrinter.printUnresolvedLink(buffer, StringUtil.escapeXmlEntities(canonicalText));
        return typAnnoLength + canonicalText.length();
      }

      String qName = psiClass.getQualifiedName();

      if (qName == null || psiClass instanceof PsiTypeParameter) {
        String typeText = useShortNames ? type.getPresentableText() : type.getCanonicalText();
        appendStyledSpan(buffer, getHighlightingManager().getTypeParameterNameAttributes(), StringUtil.escapeXmlEntities(typeText));
        return typAnnoLength + typeText.length();
      }

      String name = useShortNames ? getClassNameWithOuterClasses(psiClass) : qName;

      int length = typAnnoLength;
      if (generateLink) {
        length += generateLink(buffer, name, null, context, false);
      }
      else {
        appendStyledSpan(buffer, getHighlightingManager().getClassDeclarationAttributes(psiClass), name);
        length += name.length();
      }

      if (psiClass.hasTypeParameters()) {
        StringBuilder subst = new StringBuilder();

        PsiTypeParameter[] params = psiClass.getTypeParameters();

        appendStyledSpan(subst, getHighlightingManager().getOperationSignAttributes(), myPrinter.getEscapableChar('<'));
        length += 1;
        boolean goodSubst = true;
        for (int i = 0; i < params.length; i++) {
          PsiType t = psiSubst.substitute(params[i]);

          if (t == null) {
            goodSubst = false;
            break;
          }

          length += generateType(subst, t, context, generateLink, useShortNames);

          if (i < params.length - 1) {
            appendStyledSpan(subst, getHighlightingManager().getCommaAttributes(), ", ");
            length += 2;
          }
        }

        appendStyledSpan(subst, getHighlightingManager().getOperationSignAttributes(), myPrinter.getEscapableChar('>'));
        length++;
        if (goodSubst) {
          buffer.append(subst);
        }
      }

      return length;
    }

    if (type instanceof PsiDisjunctionType || type instanceof PsiIntersectionType) {
      if (!generateLink) {
        String canonicalText = useShortNames ? type.getPresentableText() : type.getCanonicalText();
        buffer.append(StringUtil.escapeXmlEntities(canonicalText));
        return typAnnoLength + canonicalText.length();
      }
      else {
        String separator = type instanceof PsiDisjunctionType ? " | " : " & ";
        List<PsiType> componentTypes;
        if (type instanceof PsiIntersectionType) {
          componentTypes = Arrays.asList(((PsiIntersectionType)type).getConjuncts());
        }
        else {
          componentTypes = ((PsiDisjunctionType)type).getDisjunctions();
        }
        int length = typAnnoLength;
        for (PsiType psiType : componentTypes) {
          if (length > 0) {
            appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), separator);
            length += 3;
          }
          length += generateType(buffer, psiType, context, true, useShortNames);
        }
        return length;
      }
    }

    return 0;
  }

  private static String getClassNameWithOuterClasses(@NotNull PsiClass cls) {
    StringBuilder result = new StringBuilder();
    for (; cls != null; cls = cls.getContainingClass()) {
      String name = cls.getName();
      if (name == null) break;
      if (!result.isEmpty()) result.insert(0, '.');
      result.insert(0, name);
    }
    return result.toString();
  }

  String generateTypeParameters(PsiTypeParameterListOwner owner, boolean useShortNames) {
    if (owner.hasTypeParameters()) {
      PsiTypeParameterListOwner originalOwner = owner;
      if (owner.getOriginalElement() instanceof PsiTypeParameterListOwner originalListOwner && originalListOwner != owner) {
        originalOwner = originalListOwner;
      }
      PsiTypeParameter[] parameters = originalOwner.getTypeParameters();

      StringBuilder buffer = new StringBuilder();
      appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), myPrinter.getEscapableChar('<'));

      PsiFile file = owner.getContainingFile();
      boolean allExtends =
        parameters.length > 1 & ContainerUtil.and(parameters, parameter -> parameter.getExtendsList().getReferenceElements().length > 0);
      int indent = getIndent(!allExtends, file);
      if (indent > 0) {
        buffer.append("\n");
      }

      for (int i = 0; i < parameters.length; i++) {
        buffer.append(StringUtil.repeatSymbol(' ', indent));
        PsiTypeParameter p = parameters[i];

        generateTypeAnnotations(buffer, p, p, true, false);

        appendStyledSpan(
          buffer,
          getHighlightingManager().getTypeParameterNameAttributes(),
          Objects.requireNonNullElse(p.getName(), CommonBundle.getErrorTitle()));

        PsiClassType[] refs = p.getExtendsList().getReferencedTypes();
        if (refs.length > 0) {
          appendStyledSpan(buffer, getHighlightingManager().getKeywordAttributes(), " extends ");
          for (int j = 0; j < refs.length; j++) {
            generateType(buffer, refs[j], originalOwner, true, useShortNames);
            if (j < refs.length - 1) {
              appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), " & ");
            }
          }
        }

        if (i < parameters.length - 1) {
          appendStyledSpan(buffer, getHighlightingManager().getCommaAttributes(), ", ");
        }
        if (indent > 0) buffer.append("\n");
      }

      appendStyledSpan(buffer, getHighlightingManager().getOperationSignAttributes(), myPrinter.getEscapableChar('>'));
      return buffer.toString();
    }

    return "";
  }

  /**
   * Finds the most specific applicable JavaDoc tag for the given method parameter
   *
   * @param method method for which parameter the JavaDoc tag is searched for
   * @param index  parameter index
   * @return the most specific applicable JavaDoc tag if found, {@code null} otherwise
   */
  public static @Nullable PsiDocTag findInheritDocTag(PsiMethod method, int index) {
    InheritDocContext<PsiDocTag> docInfo = findInheritDocTag(method, parameterLocator(index), null);
    return docInfo != null ? docInfo.element : null;
  }

  /**
   * Searches supertypes for the inherited documentation element.
   * @param method method for which parameter the JavaDoc tag is searched for
   * @param loc    locator to find the inherited documentation part in a given supertype
   * @param target optional argument of the {@code @inheritDoc} tag
   * @return the most specific applicable JavaDoc tag and its {@link InheritDocProvider} if found, {@code null} otherwise
   */
  public static @Nullable <T> InheritDocContext<T> findInheritDocTag(@NotNull PsiMethod method, @NotNull DocTagLocator<T> loc, @Nullable PsiDocTagValue target) {
    PsiClass aClass = method.getContainingClass();
    if (aClass == null) return null;
    return JavaSuperTypeSearchUtil.INSTANCE.automaticSupertypeSearch(aClass, method, target, loc);
  }

  private static final class ParamInfo {
    private final String presentableName;
    private final PsiDocTag docTag;
    private final InheritDocProvider<PsiDocTag> inheritDocTagProvider;

    private ParamInfo(String presentableName, PsiDocTag tag, InheritDocProvider<PsiDocTag> provider) {
      this.presentableName = presentableName;
      docTag = tag;
      inheritDocTagProvider = provider;
    }

    private ParamInfo(String presentableName, @NotNull InheritDocContext<PsiDocTag> tagWithInheritProvider) {
      this(presentableName, tagWithInheritProvider.element, tagWithInheritProvider.provider);
    }
  }

  private static class ReturnTagLocator implements DocTagLocator<PsiDocTag> {
    @Override
    public PsiDocTag find(PsiDocCommentOwner owner, PsiDocComment comment) {
      if (comment != null) {
        PsiDocTag returnTag = comment.findTagByName(RETURN_TAG);
        if (returnTag != null) {
          return returnTag;
        }
        if (PsiUtil.isAvailable(JavaFeature.JAVADOC_INLINE_RETURN_TAG, comment)) {
          for (PsiElement child : comment.getChildren()) {
            if (child instanceof PsiDocTag tag && RETURN_TAG.equals(tag.getName())) {
              return tag;
            }
          }
        }
      }
      return null;
    }
  }

  /**
   * Locates the target of inheritDoc tags without any assumption about their location.
   */
  @ApiStatus.Internal
  public static class AnyInheritDocTagLocator implements DocTagLocator<PsiElement> {
    private final @NotNull PsiDocTag inheritDocTag;
    private final @NotNull PsiMethod method;

    public AnyInheritDocTagLocator(@NotNull PsiDocTag inheritDocTag, @NotNull PsiMethod method) {
      this.inheritDocTag = inheritDocTag;
      this.method = method;
    }

    @Override
    public PsiElement find(PsiDocCommentOwner owner, PsiDocComment comment) {
      final var parent = inheritDocTag.getParent();
      if (parent == null) return null;

      final var firstChild = parent.getFirstChild();
      if (firstChild instanceof PsiDocToken) {
        // Main description
        if (((PsiDocToken)firstChild).getTokenType() == JavaDocTokenType.DOC_COMMENT_START) {
          if (!isEmptyDescription(comment)) {
            final var elements = comment.getDescriptionElements();
            return ContainerUtil.find(elements, e -> !(e instanceof PsiWhiteSpace));
          }
          return null;
        }

        // Tag in the description of a @return, @param, or @throws tag
        switch (firstChild.getText()) {
          case "@return" -> {
            return new JavaDocInfoGenerator.ReturnTagLocator().find(owner, comment);
          }
          case "@param" -> {
            final var paramNode = PsiTreeUtil.skipWhitespacesForward(firstChild);
            if (paramNode == null) return null;
            final var param = paramNode.getText();
            if (param.startsWith("<")) {
              final var parameterList = method.getTypeParameterList();
              if (parameterList == null) return null;
              final var i = ContainerUtil.indexOf(parameterList.getTypeParameters(), p -> {
                final var identifier = p.getNameIdentifier();
                return identifier != null && identifier.getText().equals(param.substring(1, param.length() - 1));
              });
              return typeParameterLocator(i).find(owner, comment);
            } else {
              final var i = ContainerUtil.indexOf(method.getParameterList().getParameters(), p -> p.getName().equals(param));
              return parameterLocator(i).find(owner, comment);
            }
          }
          case "@throws" -> {
            final var exceptionNode = PsiTreeUtil.skipWhitespacesForward(firstChild);
            if (exceptionNode == null) return null;
            final var exceptionName = exceptionNode.getText();
            return exceptionLocator(exceptionName).find(owner, comment);
          }
        }
      }
      return null;
    }
  }

  private class MyVisitor extends JavaElementVisitor {
    private final StringBuilder myBuffer;

    MyVisitor(@NotNull StringBuilder buffer) {
      myBuffer = buffer;
    }

    @Override
    public void visitNewExpression(@NotNull PsiNewExpression expression) {
      appendStyledSpan(myBuffer, getHighlightingManager().getKeywordAttributes(), "new ");
      PsiType type = expression.getType();
      if (type instanceof PsiArrayType arrayType) {
        // array dimensions can be a mix of type information and dimension expressions
        // so we need to reconstruct it here by interleaving them
        // 1. it starts with the deep component at the beginning
        generateType(myBuffer, arrayType.getDeepComponentType(), expression);
        int i = 0;
        // 2. then, from outer to inner types (excluding the deep component type), we
        // need to mix potential dimension expressions, type annotations, and dimensions
        // without expressions
        PsiExpression[] dimensions = expression.getArrayDimensions();
        TextAttributes attributes = getHighlightingManager().getBracketsAttributes();
        while (type instanceof PsiArrayType dimensionType) {
          generateTypeAnnotations(myBuffer, dimensionType, expression, true, true);
          if (dimensions.length > i) {
            appendStyledSpan(myBuffer, attributes, "[");
            dimensions[i].accept(this);
            appendStyledSpan(myBuffer, attributes, "]");
          }
          else {
            appendStyledSpan(myBuffer, attributes, "[]");
          }
          type = dimensionType.getComponentType();
          i++;
        }
        PsiArrayInitializerExpression initializer = expression.getArrayInitializer();
        if (initializer != null) {
          initializer.accept(this);
        }
      }
      else if (type != null) {
        generateType(myBuffer, type, expression);
        expression.acceptChildren(this);
      }
    }

    @Override
    public void visitExpressionList(@NotNull PsiExpressionList list) {
      appendStyledSpan(myBuffer, getHighlightingManager().getParenthesesAttributes(), "(");
      PsiExpression[] expressions = list.getExpressions();
      for (int i = 0; i < expressions.length; i++) {
        expressions[i].accept(this);
        if (i + 1 != expressions.length) appendStyledSpan(myBuffer, getHighlightingManager().getCommaAttributes(), ", ");
      }
      appendStyledSpan(myBuffer, getHighlightingManager().getParenthesesAttributes(), ")");
    }

    @Override
    public void visitMethodCallExpression(@NotNull PsiMethodCallExpression expression) {
      appendStyledSpan(
        myBuffer,
        getHighlightingManager().getMethodCallAttributes(),
        myPrinter.escapeIfNeeded(expression.getMethodExpression().getText()));
      expression.getArgumentList().accept(this);
    }

    @Override
    public void visitExpression(@NotNull PsiExpression expression) {
      myPrinter.printHighlightedText(myBuffer, doHighlightSignatures(), expression.getProject(), expression.getLanguage(),
                                     expression.getText(), getHighlightingSaturation());
    }

    @Override
    public void visitReferenceExpression(@NotNull PsiReferenceExpression expression) {
      myPrinter.printHighlightedText(myBuffer, doHighlightSignatures(), expression.getProject(), expression.getLanguage(),
                                     expression.getText(), getHighlightingSaturation());
    }
  }

  public void generateTooltipAnnotations(PsiModifierListOwner owner, @Nls StringBuilder buffer) {
    generateAnnotations(buffer, owner, SignaturePlace.ToolTip, true, true, false);
  }

  private enum SignaturePlace {
    Javadoc, ToolTip
  }

  /// Returns the tag data element with the **relevant** spaces included.
  /// This function is useful to interact with non-inline tag content
  static PsiElement[] dataElementWithSpaces(PsiDocTag tag) {
    List<PsiElement> result = new ArrayList<>();
    PsiElement[] dataElements = tag.getDataElements();
    for (int i =0; i < dataElements.length; i++) {
      PsiElement dataElement = dataElements[i];
      result.add(dataElement);
      PsiElement nextSibling = dataElement.getNextSibling();
      if (i != dataElements.length - 1 
          && dataElement.getNode().getElementType() == JavaDocTokenType.DOC_COMMENT_DATA 
          && nextSibling instanceof PsiWhiteSpace
          // Don't fetch next whitespace if the next data element is equivalent to one
          && !(dataElements[i + 1] instanceof LeafPsiElement leaf && Strings.isEmptyOrSpaces(leaf.getChars()))) {
        result.add(nextSibling);
        
        // Markdown comments interpret an empty line as a paragraph break
        PsiElement newLineStart = nextSibling.getNextSibling();
        if (newLineStart == null) continue;
        PsiElement newLineContent =  newLineStart.getNextSibling();
        if (!(newLineContent instanceof PsiWhiteSpace)) continue;
        result.add(newLineContent);
      }
    }
    return result.toArray(PsiElement.EMPTY_ARRAY);
  }
}
