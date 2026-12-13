// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2
class Ctx(val n: Int)

context(c: Ctx)
fun useB(): Int = c.n

fun Ctx.b1(): Int = with(/*<# [jar://kotlin-stdlib-sources.jar!/commonMain/kotlin/util/Standard.kt:*]receiver| = #>*/"x") {
    useB(/*<# [contextParametersHiddenExtensionReceiver.kt:100]c| = |[contextParametersHiddenExtensionReceiver.kt:135]this@b1| «  #>*/) + length
}
