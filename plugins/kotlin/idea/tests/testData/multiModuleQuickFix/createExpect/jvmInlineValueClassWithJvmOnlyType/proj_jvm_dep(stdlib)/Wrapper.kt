// "Create expected class in common module proj_Common" "true"
// SHOULD_FAIL_WITH: Some types are not accessible from proj_Common:,JvmOnly
// DISABLE_ERRORS

class JvmOnly

@JvmInline
actual value class Wrap<caret>per(val value: JvmOnly)
