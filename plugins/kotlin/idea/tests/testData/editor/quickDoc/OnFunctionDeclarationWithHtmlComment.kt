/**
 * <!--- TEST_NAME HtmlCommentTest -->
 *
 * The first paragraph is shown.
 *
 * <!--- KNIT example-01.kt -->
 *
 * <!-- note --><p>An HTML paragraph follows a comment.</p>
 *
 * <table><tr><td>a</td></tr><!-- note --><tr><td>b</td></tr></table>
 *
 * The &cop<!-- note -->y; text forms a character reference, and a short<!-->comment is hidden.
 */
fun <caret>testFun() = 12

//INFO: <div class='definition'><pre><span style="color:#000080;font-weight:bold;">public</span> <span style="color:#000080;font-weight:bold;">fun</span> <span style="color:#000000;">testFun</span><span style="">(</span><span style="">)</span><span style="">:</span> <span style="color:#000000;"><a href="psi_element://kotlin.Int">Int</a></span></pre></div><div class='content'><p style='margin-top:0;padding-top:0;'>The first paragraph is shown.</p>
//INFO:     <p>An HTML paragraph follows a comment.</p>  <table><tr><td>a</td></tr><tr><td>b</td></tr></table><p>The &copy; text forms a character reference, and a shortcomment is hidden.</p></div><table class='sections'></table><div class='bottom'><icon src="KotlinBaseResourcesIcons.Kotlin_file"/>&nbsp;OnFunctionDeclarationWithHtmlComment.kt<br/></div>
