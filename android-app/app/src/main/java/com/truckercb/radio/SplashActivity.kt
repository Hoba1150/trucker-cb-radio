package com.truckercb.radio

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)

        val logo = findViewById<View>(R.id.ivSplashLogo)
        val title = findViewById<View>(R.id.tvSplashTitle)
        val salawat = findViewById<View>(R.id.tvSplashSalawat)
        val rights = findViewById<View>(R.id.tvSplashRights)

        logo.scaleX = 0.85f
        logo.scaleY = 0.85f
        logo.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(350).start()
        title.animate().alpha(1f).setStartDelay(120).setDuration(350).start()
        salawat.animate().alpha(1f).setStartDelay(220).setDuration(350).start()
        rights.animate().alpha(1f).setStartDelay(300).setDuration(350).start()

        handler.postDelayed({
            if (!isFinishing) {
                startActivity(Intent(this, MainActivity::class.java))
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                finish()
            }
        }, 1050L)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
    }
}
