// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2
class Ctx(val n: Int)

context(c: Ctx, s: String)
fun two(): String = s + c.n

fun b7(): String = context(/*<# [jar://kotlin-stdlib-sources.jar!/commonMain/kotlin/contextParameters/Context.kt:*]a| = #>*/Ctx(/*<# [contextParametersLambdaContextParameters.kt:83]n| = #>*/7), /*<# [jar://kotlin-stdlib-sources.jar!/commonMain/kotlin/contextParameters/Context.kt:*]b| = #>*/"s") {
    two(/*<# [contextParametersLambdaContextParameters.kt:100]c| = |[contextParametersLambdaContextParameters.kt:188]contextOf<Ctx>()| , |[contextParametersLambdaContextParameters.kt:108]s| = |[contextParametersLambdaContextParameters.kt:188]contextOf<String>()| «  #>*/)
}
