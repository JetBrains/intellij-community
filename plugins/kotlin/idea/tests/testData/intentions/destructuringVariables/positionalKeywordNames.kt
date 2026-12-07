data class Keywords(val `in`: Int, val `fun`: Int)

fun sum(kw: Keywords): Int {
    val k<caret> = kw
    return k.`in` + k.`fun`
}
