// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.ui

import com.intellij.collaboration.ui.codereview.comment.CodeReviewHtmlSanitizer
import com.intellij.collaboration.ui.codereview.issues.processIssueIdsInHtmlText
import com.intellij.collaboration.util.resolveRelative
import com.intellij.markdown.utils.CodeFenceSyntaxHighlighterGeneratingProvider
import com.intellij.markdown.utils.MarkdownToHtmlConverter
import com.intellij.markdown.utils.lang.CodeBlockHtmlSyntaxHighlighter
import com.intellij.markdown.utils.lang.HtmlSyntaxHighlighter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.toCanonicalPath
import com.intellij.openapi.util.text.HtmlChunk
import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownElementType
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.ast.accept
import org.intellij.markdown.ast.findChildOfType
import org.intellij.markdown.ast.getParentOfType
import org.intellij.markdown.ast.getTextInNode
import org.intellij.markdown.flavours.gfm.GFMElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.html.GeneratingProvider
import org.intellij.markdown.html.HtmlGenerator
import org.intellij.markdown.html.ImageGeneratingProvider
import org.intellij.markdown.html.LinkGeneratingProvider
import org.intellij.markdown.html.ReferenceLinksGeneratingProvider
import org.intellij.markdown.html.SimpleInlineTagProvider
import org.intellij.markdown.html.entities.EntityConverter
import org.intellij.markdown.html.makeXssSafe
import org.intellij.markdown.parser.LinkMap
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.LocalParsingResult
import org.intellij.markdown.parser.sequentialparsers.RangesListBuilder
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.TokensCache
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.MathParser
import org.intellij.markdown.parser.sequentialparsers.impl.ReferenceLinkParser
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls
import org.jetbrains.plugins.gitlab.api.GitLabServerPath
import org.jetbrains.plugins.gitlab.api.projectApiUri
import org.jetbrains.plugins.gitlab.mergerequest.util.GitLabNoteLinks
import org.jetbrains.plugins.gitlab.util.GitLabProjectPath
import java.net.URI
import java.nio.file.InvalidPathException
import java.nio.file.Path


/**
 * Class that converts GitLab Markdown notes to HTML string.
 */
@ApiStatus.Internal
class GitLabMarkdownToHtmlConverter(
  private val project: Project,
  private val repositoryRoot: Path,
  private val serverPath: GitLabServerPath,
  projectId: String,
  private val projectPath: GitLabProjectPath,
) {

  companion object {
    private val MARKDOWN_IMAGE_SETTINGS = MarkdownElementType("MARKDOWN_IMAGE_SETTINGS")
    private val MARKDOWN_MR_ID = MarkdownElementType("MARKDOWN_MR_ID")
    private const val UPLOADS_PATH = "/uploads/"
    internal const val OPEN_FILE_LINK_PREFIX = GitLabNoteLinks.OPEN_FILE_LINK_PREFIX
    internal const val OPEN_MR_LINK_PREFIX = GitLabNoteLinks.OPEN_MR_LINK_PREFIX
    private val CUSTOM_LINK_SCHEMES = setOf(OPEN_FILE_LINK_PREFIX.removeSuffix(":"), OPEN_MR_LINK_PREFIX.removeSuffix(":"))
  }

  private val projectWebUrlBase: String = "$serverPath/-/project/$projectId"
  private val projectApiUri: URI = serverPath.projectApiUri(projectId)

  /**
   * Makes file links relative to the git repository root or to the external root.
   * Also, parses issue IDs and merge request IDs and makes appropriate links.
   * Custom links are processed again by a custom hyperlink listener to perform appropriate actions.
   * @see GitLabNoteLinks.addHyperlinkListener
   */
  fun convertToHtml(markdownSource: @NonNls String): String {
    if (markdownSource.isBlank()) return markdownSource
    // TODO: fix bug with CRLF line endings from markdown library
    val text = markdownSource.replace("\r", "")
    val flavourDescriptor = GitLabFlavourDescriptor(repositoryRoot, projectPath, CodeBlockHtmlSyntaxHighlighter(project),
                                                    projectWebUrlBase, projectApiUri)

    val html = MarkdownToHtmlConverter(flavourDescriptor).convertMarkdownToHtml(text, serverPath.uri.ensureEndsWithSlash())
    return CodeReviewHtmlSanitizer.sanitize(processIssueIdsInHtmlText(project, html), CUSTOM_LINK_SCHEMES)
  }

  private fun String.ensureEndsWithSlash(): String = if (endsWith("/")) this else "$this/"

  private class GitLabFlavourDescriptor(
    private val repositoryRoot: Path,
    private val projectPath: GitLabProjectPath,
    private val htmlSyntaxHighlighter: HtmlSyntaxHighlighter,
    private val projectWebUrlBase: String,
    private val projectApiUri: URI
  ) : GFMFlavourDescriptor() {

    /**
     * The same as for GFMFlavourDescriptor, but with custom GitLabImageParser
     */
    override val sequentialParserManager = object : SequentialParserManager() {
      override fun getParserSequence(): List<SequentialParser> {
        return listOf(AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)),
                      BacktickParser(),
                      MathParser(),
                      MergeRequestIdLinkParser(),
                      GitLabImageParser(),
                      InlineLinkParser(),
                      ReferenceLinkParser(),
                      EmphasisLikeParser(EmphStrongDelimiterParser(), StrikeThroughDelimiterParser()))
      }
    }

    override fun createHtmlGeneratingProviders(linkMap: LinkMap, baseURI: URI?): Map<IElementType, GeneratingProvider> {
      val map = super.createHtmlGeneratingProviders(linkMap, baseURI)
      val linkProcessor = LinkDestinationProcessor(repositoryRoot, projectPath, projectWebUrlBase)
      val referenceLinkProvider = GitLabReferenceLinksGeneratingProvider(linkMap, baseURI,
                                                                         absolutizeAnchorLinks,
                                                                         linkProcessor).makeXssSafe(useSafeLinks)
      val inlineLinkProvider = GitLabLinkGeneratingProvider(linkProcessor).makeXssSafe(useSafeLinks)
      val imageProvider = GitLabImageWithSettingsGeneratingProvider(linkMap,
                                                                    baseURI,
                                                                    projectApiUri,
                                                                    absolutizeAnchorLinks,
                                                                    inlineLinkProvider,
                                                                    referenceLinkProvider)
      return map + hashMapOf(
        MarkdownElementTypes.PARAGRAPH to GitLabParagraphGeneratingProvider(map.getValue(MarkdownElementTypes.PARAGRAPH), imageProvider),
        MarkdownElementTypes.IMAGE to imageProvider.makeXssSafe(useSafeLinks),
        GFMElementTypes.STRIKETHROUGH to SimpleInlineTagProvider("strike", 2, -2),
        MarkdownElementTypes.CODE_FENCE to CodeFenceSyntaxHighlighterGeneratingProvider(htmlSyntaxHighlighter),
        MarkdownElementTypes.INLINE_LINK to inlineLinkProvider,
        MarkdownElementTypes.FULL_REFERENCE_LINK to referenceLinkProvider,
        MarkdownElementTypes.SHORT_REFERENCE_LINK to referenceLinkProvider,
        MarkdownTokenTypes.TEXT to GitLabTextGeneratingProvider(baseURI),
        MARKDOWN_MR_ID to GitLabTextWithMRIdGeneratingProvider(baseURI),
      )
    }
  }

  /**
   * Parses MR ids (e.g. `!123`).
   * Since '!' is a separate token, this symbol is not included in `MarkdownTokenTypes.TEXT` elements.
   * So we need to parse this combination manually: exclamation token and adjacent text element which start with a digit.
   * In the text element after a digit can be other symbols, they also will be a part of the parsed node.
   */
  private class MergeRequestIdLinkParser : SequentialParser {
    override fun parse(tokens: TokensCache, rangesToGlue: List<IntRange>): SequentialParser.ParsingResult {
      val result = SequentialParser.ParsingResultBuilder()
      var iterator = tokens.RangesListIterator(rangesToGlue)
      val delegateIndices = RangesListBuilder()

      while (iterator.type != null) {
        if (iterator.type == MarkdownTokenTypes.EXCLAMATION_MARK) {
          val start = iterator.index
          val next = iterator.advance()
          if (next.type == MarkdownTokenTypes.TEXT && next.firstChar.isDigit()) {
            result.withNode(SequentialParser.Node(start..next.index + 1, MARKDOWN_MR_ID))
            iterator = next.advance()
            continue
          }
        }
        delegateIndices.put(iterator.index)
        iterator = iterator.advance()
      }
      return result.withFurtherProcessing(delegateIndices.get())
    }
  }

  /**
   * Copied ImageParser with the only difference: image can contain settings block in curly braces in the end. Examples:
   * ```
   * ![image](url){width=50% height=50%}
   * ```
   * ```
   * [link]: url "label"
   * The picture ![image][link]{width=10 height=10}
   * ```
   * @see org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
   */
  private class GitLabImageParser : SequentialParser {
    override fun parse(tokens: TokensCache, rangesToGlue: List<IntRange>): SequentialParser.ParsingResult {
      val result = SequentialParser.ParsingResultBuilder()
      val delegateIndices = RangesListBuilder()
      var iterator: TokensCache.Iterator = tokens.RangesListIterator(rangesToGlue)

      while (iterator.type != null) {
        if (iterator.type == MarkdownTokenTypes.EXCLAMATION_MARK
            && iterator.rawLookup(1) == MarkdownTokenTypes.LBRACKET) {
          val link = InlineLinkParser.parseInlineLink(iterator.advance())
                     ?: ReferenceLinkParser.parseReferenceLink(iterator.advance())

          if (link != null) {
            val index = iterator.index
            val parsedSettings = parseImageSettings(link.iteratorPosition.advance(), tokens)
            val lastIteratorPosition = parsedSettings?.iteratorPosition ?: link.iteratorPosition

            result
              .withNode(SequentialParser.Node(index..lastIteratorPosition.index + 1, MarkdownElementTypes.IMAGE))
              .withOtherParsingResult(link)

            parsedSettings?.let { result.withOtherParsingResult(it) }

            iterator = lastIteratorPosition.advance()
            continue
          }
        }
        delegateIndices.put(iterator.index)
        iterator = iterator.advance()
      }

      return result.withFurtherProcessing(delegateIndices.get())
    }

    /**
     * Parses image settings in curly braces at the end of the image link.
     * If any symbols follow the "}" without a space, they also will be a part of the parsed result
     * `![image](url){settings}other text` -> `{settings}other`
     */
    private fun parseImageSettings(iterator: TokensCache.Iterator, tokens: TokensCache): LocalParsingResult? {
      if (iterator.type == MarkdownTokenTypes.TEXT) {
        if (iterator.firstChar == '{') {
          var it = iterator
          while (it.type != MarkdownTokenTypes.EOL && it.type != null) {
            if (tokens.getRawCharAt(it.end - 1) == '}' ||
                (it.start until it.end - 1).any { tokens.getRawCharAt(it) == '}' }) {
              val range = iterator.index..it.index + 1
              return LocalParsingResult(it, listOf(SequentialParser.Node(range, MARKDOWN_IMAGE_SETTINGS)))
            }
            it = it.advance()
          }
        }
      }
      return null
    }
  }

  /**
   * MR id element is expected to start with ! and some digits and can have some additional text in the end.
   */
  private class GitLabTextWithMRIdGeneratingProvider(
    private val baseURI: URI?,
  ) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
      if (node.getParentOfType(MarkdownElementTypes.CODE_SPAN) != null) {
        visitor.consumeHtml(text)
        return
      }
      val nodeText = node.getTextInNode(text).toString()
      visitor.consumeHtml(nodeText.replacePullRequestIds().replaceUserIdsWithLinks(baseURI))
    }

    private fun String.replacePullRequestIds(): String {
      if (!contains('!')) return this
      return replace("""(!\d+)""".toRegex()) {
        val mr = it.value
        val mrId = mr.substring(1)
        val url = "$OPEN_MR_LINK_PREFIX$mrId"
        HtmlChunk.link(url, mr).toString()
      }
    }
  }

  /**
   * Processes a text element and converting user mentions if it's not under an inlined code element.
   */
  private class GitLabTextGeneratingProvider(private val baseURI: URI?) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
      if (node.getParentOfType(MarkdownElementTypes.CODE_SPAN) != null) {
        visitor.consumeHtml(text)
        return
      }
      val nodeText = node.getTextInNode(text).toString()
      visitor.consumeHtml(nodeText.replaceUserIdsWithLinks(baseURI))
    }
  }

  /**
   * Copied ImageGeneratingProvider with the next difference:
   * - image can contain a settings block in curly braces in the end,
   *   and we want to render the part which goes after '}', but avoid showing the settings block.
   *   `![image](http://url){width=50% height=10}other text` -> `<img src="http://url" alt="image" />other text`
   * - image URL will be adjusted to be relative to the project root if it starts with `/uploads/`
   *
   */
  private class GitLabImageWithSettingsGeneratingProvider(
    linkMap: LinkMap,
    baseURI: URI?,
    projectApiUri: URI,
    absolutizeAnchorLinks: Boolean,
    private val customInlineLinkProvider: LinkGeneratingProvider,
    private val customReferenceLinkProvider: LinkGeneratingProvider,
  ) : ImageGeneratingProvider(linkMap, baseURI) {

    val imageLinkProcessor = ImageLinkDestinationProcessor(projectApiUri)
    val inlineLinkImageProvider = GitLabLinkGeneratingProvider(imageLinkProcessor)
    val referenceLinkImageProvider = GitLabReferenceLinksGeneratingProvider(linkMap, baseURI,
                                                                            absolutizeAnchorLinks,
                                                                            imageLinkProcessor)

    override fun getRenderInfo(text: String, node: ASTNode): RenderInfo? {
      node.findChildOfType(MarkdownElementTypes.INLINE_LINK)?.let { linkNode ->
        return inlineLinkImageProvider.getRenderInfo(text, linkNode)
      }
      (node.findChildOfType(MarkdownElementTypes.FULL_REFERENCE_LINK)
       ?: node.findChildOfType(MarkdownElementTypes.SHORT_REFERENCE_LINK))
        ?.let { linkNode ->
          return referenceLinkImageProvider.getRenderInfo(text, linkNode)
        }
      return null
    }

    /**
     * We have two types of URLs: one for getting images through API and for opening in a browser, this is for a browser link
     */
    private fun getLinkRenderInfo(text: String, node: ASTNode): RenderInfo? {
      node.findChildOfType(MarkdownElementTypes.INLINE_LINK)?.let { linkNode ->
        return customInlineLinkProvider.getRenderInfo(text, linkNode)
      }
      (node.findChildOfType(MarkdownElementTypes.FULL_REFERENCE_LINK)
       ?: node.findChildOfType(MarkdownElementTypes.SHORT_REFERENCE_LINK))
        ?.let { linkNode ->
          return customReferenceLinkProvider.getRenderInfo(text, linkNode)
        }
      return null
    }

    /**
     * Returns the text that follows the settings block of the image [node] with no space, such as `other` in `{width=10}other`.
     */
    fun textAfterSettings(text: String, node: ASTNode): CharSequence {
      val settings = node.findChildOfType(MARKDOWN_IMAGE_SETTINGS)?.getTextInNode(text) ?: return ""
      val closingIndex = settings.indexOf('}')
      return if (closingIndex > 0) settings.subSequence(closingIndex + 1, settings.length) else ""
    }

    override fun renderLink(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode, info: RenderInfo) {
      val linkInfo = getLinkRenderInfo(text, node)
      if (linkInfo == null) {
        super.renderLink(visitor, text, node, info)
        return
      }
      visitor.consumeTagOpen(node, "a", "href=\"${makeAbsoluteUrl(linkInfo.destination)}\"")
      super.renderLink(visitor, text, node, info)
      visitor.consumeTagClose("a")
      visitor.consumeHtml(textAfterSettings(text, node))
    }
  }

  /**
   * Renders a paragraph that holds only images as a block of its own for each image. Every other paragraph goes to [fallback],
   * so an image in a sentence stays in the line. HTML does not allow a block in a paragraph, so the blocks replace the whole paragraph.
   */
  private class GitLabParagraphGeneratingProvider(
    private val fallback: GeneratingProvider,
    private val imageProvider: GitLabImageWithSettingsGeneratingProvider,
  ) : GeneratingProvider {
    override fun processNode(visitor: HtmlGenerator.HtmlGeneratingVisitor, text: String, node: ASTNode) {
      val parts = node.children.filterNot { it.type in SPACE_TYPES }
      if (parts.isEmpty() || !parts.all { isStandaloneImage(text, it) }) {
        fallback.processNode(visitor, text, node)
        return
      }
      for (image in parts) {
        visitor.consumeTagOpen(image, "p", """class="custom_image"""")
        image.accept(visitor)
        visitor.consumeTagClose("p")
      }
    }

    private fun isStandaloneImage(text: String, node: ASTNode): Boolean =
      node.type == MarkdownElementTypes.IMAGE &&
      imageProvider.getRenderInfo(text, node) != null &&
      imageProvider.textAfterSettings(text, node).isEmpty()

    private companion object {
      val SPACE_TYPES = setOf(MarkdownTokenTypes.WHITE_SPACE, MarkdownTokenTypes.EOL, MarkdownTokenTypes.HARD_LINE_BREAK)
    }
  }

  private class GitLabReferenceLinksGeneratingProvider(
    private val linkMap: LinkMap,
    baseURI: org.intellij.markdown.html.URI?,
    resolveAnchors: Boolean = false,
    private val destinationProcessor: DestinationProcessor
  ) : ReferenceLinksGeneratingProvider(linkMap, baseURI, resolveAnchors) {

    override fun getRenderInfo(text: String, node: ASTNode): RenderInfo? {
      val label = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_LABEL } ?: return null
      val linkInfo = linkMap.getLinkInfo(label.getTextInNode(text)) ?: return null
      val linkTextNode = node.children.firstOrNull { it.type == MarkdownElementTypes.LINK_TEXT }

      // cannot use `linkInfo.destination` because all its backslashes are url-encoded
      val destinationText = linkInfo.node.children
        .first { it.type == MarkdownElementTypes.LINK_DESTINATION }
        .getTextInNode(text)

      val destination = EntityConverter.replaceEntities(destinationText, processEntities = true, processEscapes = true)

      val processedDestination = destinationProcessor.processDestination(destination)

      return RenderInfo(
        linkTextNode ?: label,
        processedDestination,
        linkInfo.title?.let { EntityConverter.replaceEntities(it, processEntities = true, processEscapes = true) }
      )
    }
  }

  private class GitLabLinkGeneratingProvider(
    private val destinationProcessor: DestinationProcessor
  ) : LinkGeneratingProvider(null, false) {

    override fun getRenderInfo(text: String, node: ASTNode): RenderInfo? {
      val linkTextNode = node.findChildOfType(MarkdownElementTypes.LINK_TEXT) ?: return null
      val linkText = linkTextNode.findChildOfType(MarkdownTokenTypes.TEXT)?.getTextInNode(text)?.let { LinkMap.normalizeTitle(it) }
      val linkDestination = node.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)?.getTextInNode(text)?.toString() ?: ""

      val processedDestination = destinationProcessor.processDestination(linkDestination)

      // If the destination starts with '!', we also show it as is
      if (linkDestination.startsWith('!')) {
        return RenderInfo(linkTextNode, processedDestination, linkDestination)
      }
      return RenderInfo(linkTextNode, processedDestination, linkText)
    }
  }

  private abstract class DestinationProcessor {
    abstract fun processDestination(linkDestination: String): CharSequence
  }

  private class LinkDestinationProcessor(
    val repositoryRoot: Path,
    val projectPath: GitLabProjectPath,
    val projectWebUrlBase: String,
  ) : DestinationProcessor() {
    override fun processDestination(
      linkDestination: String,
    ): CharSequence {
      // If the link looks an awful lot like a website link
      if (linkDestination.startsWith("http:") || linkDestination.startsWith("https:")) {
        return LinkMap.normalizeDestination(linkDestination, true)
      }

      // project-relative link, leave it be as it, it will be handled by baseUrl in SimpleHtmlPane
      val fullProjectPath = projectPath.fullPath()
      if (linkDestination.trimStart('/').startsWith(fullProjectPath)) {
        return linkDestination
      }

      // "uploads" files links should be updated to absolute URLs of the web files
      if (linkDestination.startsWith(UPLOADS_PATH)) {
        return projectWebUrlBase + linkDestination
      }

      // Otherwise, the destination is a file in the current git repo, so we can make the link go to it directly
      try {
        val fileDestination = repositoryRoot
          .resolve(linkDestination.replace('\\', '/'))
          .toCanonicalPath()
        val fileDescription = "$OPEN_FILE_LINK_PREFIX${fileDestination}"
        return fileDescription
      }
      catch (_: InvalidPathException) {
        return LinkMap.normalizeDestination(linkDestination, true)
      }
    }
  }

  private class ImageLinkDestinationProcessor(
    private val projectApiUri: URI,
  ) : DestinationProcessor() {
    override fun processDestination(
      linkDestination: String,
    ): CharSequence {

      // "uploads" files links should be updated to absolute URLs of the uploads targeting API
      if (linkDestination.startsWith(UPLOADS_PATH)) {
        return projectApiUri.resolveRelative(linkDestination.trimStart('/')).toString()
      }

      return LinkMap.normalizeDestination(linkDestination, true)
    }
  }
}

// Similar regexp is used in GitHub website for user id validation.
// The real rules are stricter, but this regexp should cover most cases.
private val CAPTURE_USER_ID_REGEX =
  """(?<=^|[\s\p{Punct}])(@[a-zA-Z0-9_.][a-zA-Z0-9_\-.]{0,254}[a-zA-Z0-9_\-]|@[a-zA-Z0-9_])(?=[\s\p{Punct}]|$)""".toRegex()

private fun String.replaceUserIdsWithLinks(baseURI: URI?): String {
  if (!contains('@')) return this
  return replace(CAPTURE_USER_ID_REGEX) {
    val mention = it.value
    val userId = mention.substring(1)
    val url = baseURI?.resolve(userId)?.toString() ?: userId
    HtmlChunk.link(url, mention).toString()
  }
}