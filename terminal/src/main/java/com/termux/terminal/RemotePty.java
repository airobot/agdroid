/* Added by the agdroid authors (2026) to the Termux terminal-emulator code; Apache License 2.0. */
package com.termux.terminal;

/** Источник байтов терминала вместо локального процесса (у agdroid — ssh-канал с pty). */
public interface RemotePty {
    /** Начать: вызывается один раз, когда известен размер сетки. Байты и конец — через sink из любого потока. */
    void start(int columns, int rows, Sink sink);

    /** Ввод пользователя (уже закодированный эмулятором). */
    void write(byte[] data, int offset, int count);

    /** Ответ эмулятора на VT-запрос хоста (DA/DSR/OSC): проходит, даже когда пользовательский ввод перекрыт. */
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
