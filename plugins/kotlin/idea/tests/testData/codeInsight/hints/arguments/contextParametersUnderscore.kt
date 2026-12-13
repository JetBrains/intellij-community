// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2
class Ctx(val n: Int)

context(c: Ctx)
fun useB(): Int = c.n

context(_: Ctx)
fun b6(): Int = useB(/*<# [contextParametersUnderscore.kt:100]c| = |[contextParametersUnderscore.kt:139]contextOf<Ctx>()| «  #>*/)
