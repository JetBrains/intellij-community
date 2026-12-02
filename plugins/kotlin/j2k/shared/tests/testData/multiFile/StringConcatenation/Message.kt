package test

class Message {
    fun quote(label: String?): String {
        return "$${label}Suffix"
    }

    fun keepCustomPlus(label: String?): String {
        return label + ':'
    }

    fun keepObjectConversion(value: Any?): String {
        return "[" + value + "]"
    }

    fun keepFormFeed(label: String?): String {
        return "[" + label + '\u000c'
    }
}
