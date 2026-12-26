/* Added by the agdroid authors (2026) to the Termux terminal-emulator code; Apache License 2.0. */
package com.termux.terminal;

/** Источник байтов терминала вместо локального процесса (у agdroid — ssh-канал с pty). */
public interface RemotePty {
    /** Начать: вызывается один раз, когда известен размер сетки. Байты и конец — через sink из любого потока. */
    void start(int columns, int rows, Sink sink);

    /** Исход пользовательской записи после проверки при извлечении из очереди и локальной записи в pty. */
    enum WriteResult {
        WRITTEN,
        DISCARDED,
        FAILED,
    }

    interface WriteCallback {
        void onResult(WriteResult result);
    }

    /** Ввод пользователя (уже закодированный эмулятором). */
    void write(byte[] data, int offset, int count);

    /**
     * Ввод пользователя с локальным ответом, принят ли он в очередь вывода (false — сессия не ведёт, нет аренды
     * или терминал закрыт страницей/вопросом).
     */
    default boolean writeAccepted(byte[] data, int offset, int count) {
        if (count <= 0) return false;
        write(data, offset, count);
        return true;
    }

    /**
     * То же с обратным вызовом итогового результата после извлечения из очереди и локальной записи/flush.
     * При возврате false обратный вызов не вызывается.
     */
    default boolean writeAccepted(byte[] data, int offset, int count, WriteCallback callback) {
        boolean ok = writeAccepted(data, offset, count);
        if (ok && callback != null) callback.onResult(WriteResult.WRITTEN);
        return ok;
    }

    /**
     * Ответ самого эмулятора на VT-запрос программы (DA, DSR, CPR, цвет): проходит и под страницей, пока телефон
     * ведёт сессию, и не считается пользовательским вводом.
     */
    default void writeReply(byte[] data, int offset, int count) {
        write(data, offset, count);
    }

    void resize(int columns, int rows);

    void close();

    interface Sink {
        void onBytes(byte[] data, int count);

        /**
         * Сетка, которую держать вместо размера вида (размер панели на хосте); 0, 0 — снова по виду. Вызывать до байтов
         * attach в этой сетке: эмулятор примет её раньше них.
         */
        default void onGrid(int columns, int rows) {}

        /** Канал закрыт; code &lt; 0 — без кода выхода (обрыв связи). */
        void onExit(int code);
    }
}
