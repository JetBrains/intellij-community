// INTENTION_TEXT: "Iterate over 'List<Any?>'"
class Box<T>(val items: List<T>)

fun foo(b: Box<*>) {
    b.items<caret>
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.codeInsight.intentions.IterateExpressionIntention