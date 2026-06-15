package dev.jondri.mesin.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import dev.jondri.mesin.R
import dev.jondri.mesin.databinding.ActivityMainBinding
import dev.jondri.mesin.terminal.TerminalSession
import dev.jondri.mesin.terminal.TerminalSessionClient
import java.io.File

/**
 * Single activity hosting a [dev.jondri.mesin.view.TerminalView] and
 * [dev.jondri.mesin.view.ExtraKeysView]. Creates one [TerminalSession] on
 * start and tears it down on destroy.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var session: TerminalSession? = null
    private var lastBackPressMs: Long = 0

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(session: TerminalSession) {
            binding.terminalView.onScreenUpdated()
        }

        override fun onTitleChanged(title: String) {
            this@MainActivity.title = title.ifBlank { getString(R.string.app_name) }
        }

        override fun onBell() {
            binding.terminalView.performHapticFeedback(
                android.view.HapticFeedbackConstants.KEYBOARD_TAP
            )
        }

        override fun onClipboardText(text: String) {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("mesin", text))
        }

        override fun onSessionFinished(session: TerminalSession) {
            // Leave the final output on screen; user can inspect and press back to close.
        }

        override fun log(message: String) {
            Log.d("Mesin", message)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        )

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.extraKeys.bindTerminalView(binding.terminalView)

        val s = buildSession()
        session = s
        binding.terminalView.attachSession(s)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackPress()
            }
        })
    }

    private fun buildSession(): TerminalSession {
        val shell = pickShell()
        val home = filesDir.absolutePath
        val homeDir = File(home).apply { mkdirs() }
        val env = buildEnvironment(homeDir.absolutePath)
        return TerminalSession(
            shellPath = shell,
            cwd = homeDir.absolutePath,
            shellArgs = emptyArray(),
            env = env,
            transcriptRows = 2000,
            client = sessionClient,
        )
    }

    private fun pickShell(): String {
        // /system/bin/sh is guaranteed on every Android device.
        val candidates = listOf("/system/bin/sh", "/system/bin/mksh", "/bin/sh")
        for (c in candidates) if (File(c).exists()) return c
        return "/system/bin/sh"
    }

    private fun buildEnvironment(home: String): Array<String> {
        // Build a sane PATH; on stock Android, /system/bin and /system/xbin are
        // the places where sh, ls, cat, grep, etc. live.
        val path = "/system/bin:/system/xbin:/vendor/bin:/product/bin"
        val cacheDir = externalCacheDir?.absolutePath ?: cacheDir.absolutePath
        return arrayOf(
            "HOME=$home",
            "TERM=xterm-256color",
            "COLORTERM=truecolor",
            "PATH=$path",
            "TMPDIR=$cacheDir",
            "LANG=en_US.UTF-8",
            "LC_ALL=en_US.UTF-8",
            "PS1=$ ",
        )
    }

    private fun handleBackPress() {
        val now = System.currentTimeMillis()
        if (now - lastBackPressMs < 2000) {
            finish()
            return
        }
        // First press: send ESC to the shell so it can cancel interactive ops.
        binding.terminalView.sendKey(KeyEvent.KEYCODE_ESCAPE)
        Toast.makeText(this, R.string.back_pressed_exit_toast, Toast.LENGTH_SHORT).show()
        lastBackPressMs = now
    }

    override fun onDestroy() {
        super.onDestroy()
        session?.finishIfRunning()
        session?.clearScrollback()
        session = null
    }
}
