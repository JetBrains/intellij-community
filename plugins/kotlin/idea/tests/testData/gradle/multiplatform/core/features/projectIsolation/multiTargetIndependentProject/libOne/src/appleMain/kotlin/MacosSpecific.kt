import platform.posix.printf

internal fun getFormattedLogMessage(message: String): String {
    return "MacOS LOG: $message"
}

actual fun <!LINE_MARKER("descr='Has expects in multiTargetIndependentProject.libOne.commonMain module'"), LINE_MARKER("descr='Implements function in Common.kt Press ... to navigate'")!>writeLogMessage<!>(message: String) {
    printf("%s\n", <!HIGHLIGHTING("severity='WARNING'; descr='[STRING_AS_C_OR_OBJC_VARIADIC_ARGUMENT]'")!>getFormattedLogMessage(message)<!>)
}
