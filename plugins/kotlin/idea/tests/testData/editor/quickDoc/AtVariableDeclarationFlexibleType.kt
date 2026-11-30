import java.util.Optional

fun test() {
    val <caret>test = Optional.of("x").orElse(null)
}

//INFO: <div class='definition'><pre><span style="color:#000080;font-weight:bold;">local</span> <span style="color:#000080;font-weight:bold;">val</span> <span style="color:#000000;">test</span><span style="">:</span> <span style="color:#000000;"><a href="psi_element://kotlin.String">String</a></span><span style="">?</span></pre></div>
