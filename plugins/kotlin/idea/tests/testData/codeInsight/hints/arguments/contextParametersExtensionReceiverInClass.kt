// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2
class Ctx(val n: Int)

context(c: Ctx)
fun useB(): Int = c.n

class Holder {
    fun Ctx.member(): Int = useB(/*<# [contextParametersExtensionReceiverInClass.kt:100]c| = |[contextParametersExtensionReceiverInClass.kt:154]this| «  #>*/)
}
