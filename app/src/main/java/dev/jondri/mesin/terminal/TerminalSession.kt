package dev.jondri.mesin.terminal

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.Log
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * One shell process attached to a pseudo-terminal.
 *
 * Three threads drive the session:
 *   * Reader  - reads bytes from the PTY master into [processToTerminal], posts
 *               an MSG_NEW_INPUT to the main-thread [handler] when data arrives.
 *   * Writer  - drains [terminalToProcess] to the PTY master; blocks when empty.
 *   * Waiter  - blocks in waitFor(pid); posts MSG_PROCESS_EXITED on return.
 *
 * The main thread owns the emulator and is the single mutator of its state,
 * eliminating races with the view during draw.
 */
class TerminalSession(
    private val shellPath: String,
    private val cwd: String,
    private val shellArgs: Array<String>,
    private val env: Array<String>,
    private val transcriptRows: Int,
    val client: TerminalSessionClient,
) {

    @Volatile
    var emulator: TerminalEmulator? = null
        private set

    private var masterFd: Int = -1
    private var shellPid: Int = -1

    private val processToTerminal = ByteQueue(PROCESS_TO_TERMINAL_CAPACITY)
    private val terminalToProcess = ByteQueue(TERMINAL_TO_PROCESS_CAPACITY)

    private var readerThread: Thread? = null
    private var writerThread: Thread? = null
    private var waiterThread: Thread? = null

    var isRunning: Boolean = false
        private set
    var exitStatus: Int = 0
        private set

    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                MSG_NEW_INPUT -> drainInputOnMain()
                MSG_PROCESS_EXITED -> onProcessExitedOnMain(msg.arg1)
            }
        }
    }

    // =====================================================================

    /**
     * Called the first time the view has measured its geometry. Creates the
     * emulator, spawns the shell, and starts the I/O threads.
     */
    fun initialize(columns: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
        if (emulator != null) return
        emulator = TerminalEmulator(columns, rows, transcriptRows, emulatorBridge)

        val pidOut = IntArray(1)
        masterFd = JNI.createSubprocess(
            shellPath, cwd, shellArgs, env, pidOut,
            rows, columns, cellWidth, cellHeight,
        )
        if (masterFd < 0) {
            client.log("TerminalSession: createSubprocess failed")
            return
        }
        shellPid = pidOut[0]
        isRunning = true

        val fileDescriptor = wrapFd(masterFd)
        val input = FileInputStream(fileDescriptor)
        val output = FileOutputStream(fileDescriptor)

        readerThread = Thread({ readerLoop(input) }, "mesin-reader").also {
            it.isDaemon = true; it.start()
        }
        writerThread = Thread({ writerLoop(output) }, "mesin-writer").also {
            it.isDaemon = true; it.start()
        }
        waiterThread = Thread({ waiterLoop(shellPid) }, "mesin-waiter").also {
            it.isDaemon = true; it.start()
        }
    }

    fun updateSize(columns: Int, rows: Int, cellWidth: Int, cellHeight: Int) {
        val em = emulator
        if (em == null) {
            initialize(columns, rows, cellWidth, cellHeight)
            return
        }
        em.resize(columns, rows, transcriptRows)
        if (masterFd >= 0) {
            JNI.setPtyWindowSize(masterFd, rows, columns, cellWidth, cellHeight)
        }
    }

    fun write(bytes: ByteArray) = write(bytes, 0, bytes.size)

    fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (!isRunning) return
        terminalToProcess.write(bytes, offset, length)
    }

    fun writeString(s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        write(b, 0, b.size)
    }

    fun writeCodePoint(prefixEsc: Boolean, codePoint: Int) {
        val sb = StringBuilder()
        if (prefixEsc) sb.append('\u001b')
        sb.appendCodePoint(codePoint)
        writeString(sb.toString())
    }

    fun finishIfRunning() {
        if (!isRunning) return
        try {
            android.os.Process.sendSignal(shellPid, 15 /* SIGTERM */)
        } catch (_: Throwable) {}
        handler.postDelayed({
            if (isRunning) {
                try {
                    android.os.Process.sendSignal(shellPid, 9 /* SIGKILL */)
                } catch (_: Throwable) {}
            }
        }, 200)
    }

    // =====================================================================
    //                             Thread loops
    // =====================================================================

    private fun readerLoop(input: FileInputStream) {
        val buf = ByteArray(4096)
        try {
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                if (!processToTerminal.write(buf, 0, n)) break
                if (!handler.hasMessages(MSG_NEW_INPUT)) {
                    handler.sendEmptyMessage(MSG_NEW_INPUT)
                }
            }
        } catch (_: Throwable) {
        } finally {
            processToTerminal.close()
            try { input.close() } catch (_: Throwable) {}
        }
    }

    private fun writerLoop(output: FileOutputStream) {
        val buf = ByteArray(1024)
        try {
            while (true) {
                val n = terminalToProcess.read(buf, block = true)
                if (n < 0) break
                if (n == 0) continue
                output.write(buf, 0, n)
                output.flush()
            }
        } catch (_: Throwable) {
        } finally {
            try { output.close() } catch (_: Throwable) {}
        }
    }

    private fun waiterLoop(pid: Int) {
        val status = try {
            JNI.waitFor(pid)
        } catch (_: Throwable) {
            1
        }
        handler.obtainMessage(MSG_PROCESS_EXITED, status, 0).sendToTarget()
    }

    // =====================================================================
    //                           Main-thread handlers
    // =====================================================================

    private val scratch = ByteArray(4096)

    private fun drainInputOnMain() {
        val em = emulator ?: return
        while (true) {
            val n = processToTerminal.read(scratch, block = false)
            if (n <= 0) break
            em.append(scratch, n)
        }
        client.onTextChanged(this)
    }

    private fun onProcessExitedOnMain(status: Int) {
        exitStatus = status
        isRunning = false
        drainInputOnMain()
        val em = emulator
        if (em != null) {
            val msg = "\r\n[Process exited with status $status]\r\n".toByteArray(Charsets.UTF_8)
            em.append(msg, msg.size)
            client.onTextChanged(this)
        }
        terminalToProcess.close()
        if (masterFd >= 0) {
            try { JNI.close(masterFd) } catch (_: Throwable) {}
            masterFd = -1
        }
        client.onSessionFinished(this)
    }

    fun clearScrollback() {
        val em = emulator ?: return
        em.reset()
    }

    // =====================================================================
    //                            Bridge to emulator
    // =====================================================================

    /** Forwards emulator-originated writes (DSR etc.) into the shell. */
    private val emulatorBridge = object : TerminalEmulator.EmulatorClient {
        override fun writeToProcess(data: ByteArray, offset: Int, length: Int) {
            this@TerminalSession.write(data, offset, length)
        }
        override fun onTitleChanged(title: String) = client.onTitleChanged(title)
        override fun onBell() = client.onBell()
        override fun onClipboardText(text: String) = client.onClipboardText(text)
        override fun log(message: String) = client.log(message)
    }

    // =====================================================================

    /**
     * Android exposes PTY master as a raw int fd; we need a [FileDescriptor]
     * to wrap with InputStream/OutputStream. There's no public API to set the
     * descriptor field -- we reach for reflection and fall back gracefully.
     */
    private fun wrapFd(fd: Int): FileDescriptor {
        val d = FileDescriptor()
        try {
            val field = FileDescriptor::class.java.getDeclaredField("descriptor")
            field.isAccessible = true
            field.setInt(d, fd)
        } catch (t: Throwable) {
            Log.e("TerminalSession", "Cannot set FileDescriptor.descriptor via reflection", t)
            throw RuntimeException("Failed to wrap native fd $fd into FileDescriptor", t)
        }
        return d
    }

    companion object {
        private const val PROCESS_TO_TERMINAL_CAPACITY = 128 * 1024
        private const val TERMINAL_TO_PROCESS_CAPACITY = 32 * 1024
        private const val MSG_NEW_INPUT = 1
        private const val MSG_PROCESS_EXITED = 2
    }
}
