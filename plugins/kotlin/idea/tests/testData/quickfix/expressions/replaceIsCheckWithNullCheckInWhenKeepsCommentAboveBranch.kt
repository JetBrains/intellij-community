// "Replace 'is' check with null check" "true"
// ERROR: IMPOSSIBLE_IS_CHECK_RELYING_ON_NULL_ERROR
class A
class B

fun test(a: A?) = when (a) {
    // why
    <caret>is B? -> "only null"
    else -> "other"
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.ReplaceWhenIsCheckWithNullCheckFix
