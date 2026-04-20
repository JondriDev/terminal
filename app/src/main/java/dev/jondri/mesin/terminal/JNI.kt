package dev.jondri.mesin.terminal

/**
 * Bridge to mesin.c. All methods are @JvmStatic externs -- the C side only
 * needs to expose the Java_dev_jondri_mesin_terminal_JNI_<name> symbols.
 */
object JNI {
    init {
        System.loadLibrary("mesin")
    }

    /**
     * Forks a child, execs [cmd] with [args] in [cwd] with [envVars],
     * attaches it to a freshly allocated pseudo-terminal.
     *
     * @param processIdOut single-element array that receives the child PID.
     * @return the master fd (or negative on failure; a RuntimeException is
     *         thrown from native code for most failures).
     */
    @JvmStatic
    external fun createSubprocess(
        cmd: String,
        cwd: String,
        args: Array<String>,
        envVars: Array<String>,
        processIdOut: IntArray,
        rows: Int,
        cols: Int,
        cellWidth: Int,
        cellHeight: Int,
    ): Int

    /** Tells the kernel the new window size; the shell receives SIGWINCH. */
    @JvmStatic
    external fun setPtyWindowSize(
        fd: Int,
        rows: Int,
        cols: Int,
        cellWidth: Int,
        cellHeight: Int,
    )

    /** Blocks in waitpid(). Returns exit code (0-255) or negative signal. */
    @JvmStatic
    external fun waitFor(pid: Int): Int

    /** Closes the master fd. */
    @JvmStatic
    external fun close(fd: Int)
}
