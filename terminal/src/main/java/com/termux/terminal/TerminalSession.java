/*
 * Modified by the agdroid authors (2026) from Termux terminal-emulator v0.118.3 (Apache License 2.0):
 * no local process through JNI; bytes go through RemotePty (an ssh channel with a pty), and zmx role
 * reports (OSC 2 zmx-role;...) go to a RoleListener instead of the title; a grid the pty asks to keep (RemotePty.Sink.onGrid)
 * reaches the view through a GridListener before the bytes that follow it; writeAccepted and writeReply forward
 * local write acceptance and emulator protocol replies to RemotePty.
 */
package com.termux.terminal;

import android.annotation.SuppressLint;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import java.util.UUID;

/**
 * Сеанс терминала Termux, переделанный под удалённый pty (см. terminal/README.md): вместо JNI-процесса
 * байты идут через {@link RemotePty}. Отчёты zmx о роли перехватываются и не становятся заголовком.
 */
public final class TerminalSession extends TerminalOutput {

    private static final int MSG_NEW_INPUT = 1;
    private static final int MSG_PROCESS_EXITED = 4;
    private static final int MSG_GRID = 5;

    /** Сетка, которую вид держит вместо своего размера; 0, 0 — по виду. */
    public interface GridListener {
        void onGrid(int columns, int rows);
    }

    private GridListener mGridListener;
    private int mGridColumns, mGridRows;

    /** Слушатель сразу получает уже заданную сетку. */
    public void setGridListener(GridListener listener) {
        mGridListener = listener;
        if (listener != null && mGridColumns > 0) listener.onGrid(mGridColumns, mGridRows);
    }
    private static final String ROLE_PREFIX = "zmx-role;";

    /** Слушатель отчётов zmx о роли: заголовок OSC 2 вида {@code zmx-role;<nonce>:<role>:<generation>}. */
    public interface RoleListener {
        void onRoleReport(String report);
    }

    public final String mHandle = UUID.randomUUID().toString();

    TerminalEmulator mEmulator;

    final ByteQueue mProcessToTerminalIOQueue = new ByteQueue(64 * 1024);
    private final byte[] mUtf8InputBuffer = new byte[5];

    TerminalSessionClient mClient;

    private final RemotePty mPty;
    private final Integer mTranscriptRows;
    private volatile boolean mRunning = true;
    private volatile int mExitStatus;
    private RoleListener mRoleListener;
    private String mVisibleTitle;

    public String mSessionName;

    final Handler mMainThreadHandler = new MainThreadHandler();

    public TerminalSession(RemotePty pty, Integer transcriptRows, TerminalSessionClient client) {
        this.mPty = pty;
        this.mTranscriptRows = transcriptRows;
        this.mClient = client;
    }

    public void setRoleListener(RoleListener listener) {
        mRoleListener = listener;
    }

    public void updateTerminalSessionClient(TerminalSessionClient client) {
        mClient = client;
        if (mEmulator != null) mEmulator.updateTerminalSessionClient(client);
    }

    public void updateSize(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        if (mEmulator == null) {
            initializeEmulator(columns, rows, cellWidthPixels, cellHeightPixels);
        } else {
            mPty.resize(columns, rows);
            mEmulator.resize(columns, rows, cellWidthPixels, cellHeightPixels);
        }
    }

    /** Заголовок, который поставила программа (без отчётов zmx). */
    public String getTitle() {
        return mVisibleTitle;
    }

    public void initializeEmulator(int columns, int rows, int cellWidthPixels, int cellHeightPixels) {
        mEmulator = new TerminalEmulator(this, columns, rows, cellWidthPixels, cellHeightPixels, mTranscriptRows, mClient);
        mPty.start(columns, rows, new RemotePty.Sink() {
            @Override
            public void onBytes(byte[] data, int count) {
                if (!mProcessToTerminalIOQueue.write(data, 0, count)) return;
                mMainThreadHandler.sendEmptyMessage(MSG_NEW_INPUT);
            }

            @Override
            public void onGrid(int columns, int rows) {
                mMainThreadHandler.sendMessage(mMainThreadHandler.obtainMessage(MSG_GRID, columns, rows));
            }

            @Override
            public void onExit(int code) {
                mMainThreadHandler.sendMessage(mMainThreadHandler.obtainMessage(MSG_PROCESS_EXITED, code));
            }
        });
    }

    @Override
    public void write(byte[] data, int offset, int count) {
        writeAccepted(data, offset, count);
    }

    @Override
    public boolean writeAccepted(byte[] data, int offset, int count) {
        return writeAccepted(data, offset, count, null);
    }

    @Override
    public boolean writeAccepted(byte[] data, int offset, int count, RemotePty.WriteCallback callback) {
        if (!mRunning || count <= 0) return false;
        return mPty.writeAccepted(data, offset, count, callback);
    }

    @Override
    public void writeReply(byte[] data, int offset, int count) {
        if (mRunning && count > 0) mPty.writeReply(data, offset, count);
    }

    public void writeCodePoint(boolean prependEscape, int codePoint) {
        if (codePoint > 1114111 || (codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
            // 1114111 (= 2**16 + 1024**2 - 1) is the highest code point, [0xD800,0xDFFF] is the surrogate range.
            throw new IllegalArgumentException("Invalid code point: " + codePoint);
        }

        int bufferPosition = 0;
        if (prependEscape) mUtf8InputBuffer[bufferPosition++] = 27;

        if (codePoint <= /* 7 bits */0b1111111) {
            mUtf8InputBuffer[bufferPosition++] = (byte) codePoint;
        } else if (codePoint <= /* 11 bits */0b11111111111) {
            /* 110xxxxx leading byte with leading 5 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11000000 | (codePoint >> 6));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else if (codePoint <= /* 16 bits */0b1111111111111111) {
            /* 1110xxxx leading byte with leading 4 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11100000 | (codePoint >> 12));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        } else { /* We have checked codePoint <= 1114111 above, so we have max 21 bits = 0b111111111111111111111 */
            /* 11110xxx leading byte with leading 3 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b11110000 | (codePoint >> 18));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 12) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | ((codePoint >> 6) & 0b111111));
            /* 10xxxxxx continuation byte with following 6 bits */
            mUtf8InputBuffer[bufferPosition++] = (byte) (0b10000000 | (codePoint & 0b111111));
        }
        write(mUtf8InputBuffer, 0, bufferPosition);
    }

    public TerminalEmulator getEmulator() {
        return mEmulator;
    }

    /** Notify the {@link #mClient} that the screen has changed. */
    protected void notifyScreenUpdate() {
        mClient.onTextChanged(this);
    }

    /** Reset state for terminal emulator state. */
    public void reset() {
        mEmulator.reset();
        notifyScreenUpdate();
    }

    /** Finish this terminal session by sending SIGKILL to the shell. */
    public void finishIfRunning() {
        if (mRunning) mPty.close();
    }

    void cleanupResources(int exitStatus) {
        mRunning = false;
        mExitStatus = exitStatus;
        mProcessToTerminalIOQueue.close();
    }

    @Override
    public void titleChanged(String oldTitle, String newTitle) {
        if (newTitle != null && newTitle.startsWith(ROLE_PREFIX)) {
            if (mRoleListener != null) mRoleListener.onRoleReport(newTitle.substring(ROLE_PREFIX.length()));
            return;
        }
        mVisibleTitle = newTitle;
        mClient.onTitleChanged(this);
    }

    public boolean isRunning() {
        return mRunning;
    }

    public int getExitStatus() {
        return mExitStatus;
    }

    @Override
    public void onCopyTextToClipboard(String text) {
        mClient.onCopyTextToClipboard(this, text);
    }

    @Override
    public void onPasteTextFromClipboard() {
        mClient.onPasteTextFromClipboard(this);
    }

    @Override
    public void onBell() {
        mClient.onBell(this);
    }

    @Override
    public void onColorsChanged() {
        mClient.onColorsChanged(this);
    }

    @SuppressLint("HandlerLeak")
    class MainThreadHandler extends Handler {

        final byte[] mReceiveBuffer = new byte[64 * 1024];

        MainThreadHandler() {
            super(Looper.getMainLooper());
        }

        @Override
        public void handleMessage(Message msg) {
            // the grid goes first: the queue may already hold bytes drawn in it
            if (msg.what == MSG_GRID) {
                mGridColumns = msg.arg1;
                mGridRows = msg.arg2;
                if (mGridListener != null) mGridListener.onGrid(mGridColumns, mGridRows);
            }
            int bytesRead;
            while ((bytesRead = mProcessToTerminalIOQueue.read(mReceiveBuffer, false)) > 0) {
                mEmulator.append(mReceiveBuffer, bytesRead);
            }
            notifyScreenUpdate();
            if (msg.what == MSG_PROCESS_EXITED && mRunning) {
                cleanupResources((Integer) msg.obj);
                mClient.onSessionFinished(TerminalSession.this);
            }
        }
    }
}
