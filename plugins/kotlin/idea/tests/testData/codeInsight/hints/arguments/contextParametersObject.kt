// COMPILER_ARGUMENTS: -Xcontext-parameters
// LANGUAGE_VERSION: 2.2
context(o: CtxObject)
fun needObj(): Int = o.id

object CtxObject {
    val id = 3
    fun b3(): Int = needObj(/*<# [contextParametersObject.kt:77]o| = |[contextParametersObject.kt:125]CtxObject| «  #>*/)
}

context(c: Owner.Companion)
fun needCompanion(): Int = c.id

class Owner {
    companion object {
        val id = 4
    }

    fun b4(): Int = needCompanion(/*<# [contextParametersObject.kt:193]c| = |[contextParametersObject.kt:274]Owner| «  #>*/)
}
