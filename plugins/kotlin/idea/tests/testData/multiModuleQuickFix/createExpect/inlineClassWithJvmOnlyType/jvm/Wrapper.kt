// "Create expected class in common module testModule_Common" "true"
// SHOULD_FAIL_WITH: Some types are not accessible from testModule_Common:,JvmOnly
// DISABLE_ERRORS

class JvmOnly

actual inline class Wrap<caret>per(val value: JvmOnly)
