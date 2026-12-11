package com.pinrouter.send

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import java.util.concurrent.Executors

/**
 * System share target: WhatsApp / Maps / Browser → Share → Send to Car.
 * Encrypts and posts to ntfy, then closes. No browser.
 */
class ShareActivity : ComponentActivity() {
    private val io = Executors.newSingleThreadExecutor()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        if (!prefs.isPaired) {
            Toast.makeText(this, R.string.scan_qr_first, Toast.LENGTH_LONG).show()
            startActivity(Intent(this, MainActivity::class.java))
            finish()
            return
        }

        val raw = intent?.getStringExtra(Intent.EXTRA_TEXT)
            ?: intent?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            ?: intent?.getStringExtra(Intent.EXTRA_SUBJECT)
            ?: ""
        val text = Publisher.extractShareText(raw)
        if (text.isBlank()) {
            Toast.makeText(this, R.string.no_link, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        Toast.makeText(this, R.string.sending, Toast.LENGTH_SHORT).show()
        io.execute {
            val result = Publisher.encryptAndPublish(prefs, text)
            runOnUiThread {
                if (result.isSuccess) {
                    Toast.makeText(this, R.string.sent_ok, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this,
                        getString(
                            R.string.send_failed,
                            result.exceptionOrNull()?.message ?: "error"
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
                finish()
            }
        }
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }
}
