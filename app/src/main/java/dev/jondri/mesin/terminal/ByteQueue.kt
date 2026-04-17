package dev.jondri.mesin.terminal

/**
 * Thread-safe fixed-capacity circular byte buffer.
 *
 * One producer thread calls [write], one consumer thread calls [read]. When the
 * buffer is full, writers block; when empty, readers block (if they asked to).
 * [close] wakes both sides and causes reads to return -1 once drained.
 *
 * This is how the PTY master fd is decoupled from the main thread: the reader
 * thread pushes kernel bytes in, the main thread pulls them out to feed the
 * emulator. The write-side variant feeds user keystrokes to the shell.
 */
class ByteQueue(capacity: Int) {

    private val buffer = ByteArray(capacity)
    private var head = 0
    private var storedBytes = 0
    private var open = true
    private val lock = Object()

    fun close() {
        synchronized(lock) {
            open = false
            lock.notifyAll()
        }
    }

    /**
     * @return number of bytes copied, or -1 if the queue is closed and drained.
     */
    fun read(dest: ByteArray, block: Boolean): Int {
        synchronized(lock) {
            while (storedBytes == 0 && open) {
                if (!block) return 0
                try {
                    lock.wait()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return -1
                }
            }
            if (storedBytes == 0) return -1

            val toCopy = minOf(dest.size, storedBytes)
            val wasFull = storedBytes == buffer.size
            var copied = 0
            while (copied < toCopy) {
                val chunk = minOf(toCopy - copied, buffer.size - head)
                System.arraycopy(buffer, head, dest, copied, chunk)
                head = (head + chunk) % buffer.size
                copied += chunk
            }
            storedBytes -= toCopy
            if (wasFull) lock.notifyAll()
            return toCopy
        }
    }

    /** @return true on success, false if the queue was closed mid-write. */
    fun write(src: ByteArray, offset: Int, length: Int): Boolean {
        if (length == 0) return true
        synchronized(lock) {
            var off = offset
            var remaining = length
            while (remaining > 0) {
                while (storedBytes == buffer.size && open) {
                    try {
                        lock.wait()
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        return false
                    }
                }
                if (!open) return false
                val wasEmpty = storedBytes == 0
                val tail = (head + storedBytes) % buffer.size
                val chunk = minOf(remaining, minOf(buffer.size - storedBytes, buffer.size - tail))
                System.arraycopy(src, off, buffer, tail, chunk)
                storedBytes += chunk
                off += chunk
                remaining -= chunk
                if (wasEmpty) lock.notifyAll()
            }
            return true
        }
    }
}
