package dev.jondri.mesin.terminal

/**
 * Host-side notifications from a [TerminalSession]. Typically implemented by
 * the view or activity so it can repaint, show toasts, update clipboard, etc.
 * Every callback is delivered on the main thread.
 */
interface TerminalSessionClient : TerminalEmulator.EmulatorClient {
    fun onTextChanged(session: TerminalSession) {}
    fun onSessionFinished(session: TerminalSession) {}
    override fun onTitleChanged(title: String) {}
    override fun onBell() {}
    override fun onClipboardText(text: String) {}
    override fun log(message: String) {}
}
