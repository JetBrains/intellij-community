import java.util.Deque

class Test {
    fun list(list: List<String?>): String {
        return list.first() + list.last()
    }

    fun arrayList(list: ArrayList<String?>): String {
        return list.getFirst() + list.getLast()
    }

    fun deque(deque: Deque<String?>): String {
        return deque.getFirst() + deque.getLast()
    }
}
