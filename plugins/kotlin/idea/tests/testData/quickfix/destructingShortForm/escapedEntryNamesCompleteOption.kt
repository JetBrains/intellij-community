// "Convert to a full name-based destructuring form" "true"
// COMPILER_ARGUMENTS: -Xname-based-destructuring=complete

data class Keywords(val `in`: Int, val `fun`: Int)

fun sum(k: Keywords): Int {
    val (<caret>`in`, `fun`) = k
    return `in` + `fun`
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.codeInsight.inspections.ConvertNameBasedDestructuringShortFormToFullFix
