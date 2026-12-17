package dev.agdroid.ssh

/**
 * Один поток каталога на мак для всего процесса: экран сессий и фоновая служба берут один и тот же
 * [CatalogStream] по ключу и отпускают его; последний отпустивший останавливает поток. Ключ включает host key,
 * чтобы после повторного сопряжения не жил поток со старым пиннингом.
 */
class CatalogHub(private val make: (connect: () -> HostConnection) -> CatalogStream = { CatalogStream(it) }) {
    private class Entry(val stream: CatalogStream, var refs: Int)
    private val entries = mutableMapOf<String, Entry>()

    @Synchronized
    fun acquire(key: String, connect: () -> HostConnection): CatalogStream {
        val e = entries.getOrPut(key) { Entry(make(connect), 0) }
        if (e.refs++ == 0) e.stream.start()
        return e.stream
    }

    @Synchronized
    fun release(key: String, stream: CatalogStream) {
        val e = entries[key]?.takeIf { it.stream === stream } ?: return
        if (--e.refs == 0) { entries.remove(key); e.stream.stop() }
    }

    companion object { val shared = CatalogHub() }
}
