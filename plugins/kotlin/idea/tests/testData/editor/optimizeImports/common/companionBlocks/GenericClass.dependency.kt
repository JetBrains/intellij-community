package other

class Box<T> {
    companion {
        fun <T> empty(): Box<T> = Box()
    }
}