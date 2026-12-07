/**
 * Markdown hard break with two trailing spaces:  
 * next line. Backslash hard break:\
 * next line. HTML break:<br>next line.
 *
 * Second paragraph with a hard break:  
 * next line.
 */
fun <caret>testFun() {}

//INFO: <div class='definition'><pre><span style="color:#000080;font-weight:bold;">public</span> <span style="color:#000080;font-weight:bold;">fun</span> <span style="color:#000000;">testFun</span><span style="">(</span><span style="">)</span><span style="">:</span> <span style="color:#000000;"><a href="psi_element://kotlin.Unit">Unit</a></span></pre></div><div class='content'><p style='margin-top:0;padding-top:0;'>Markdown hard break with two trailing spaces:<br> next line. Backslash hard break:<br> next line. HTML break:<br>next line.</p>
//INFO: <p>Second paragraph with a hard break:<br> next line.</p></div><table class='sections'></table><div class='bottom'><icon src="KotlinBaseResourcesIcons.Kotlin_file"/>&nbsp;OnFunctionDeclarationWithLineBreaks.kt<br/></div>
