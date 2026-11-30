package com.ns125la.carwith.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.ns125la.carwith.config.AppPrefs
import com.ns125la.carwith.databinding.ActivityGuideBinding

class GuideActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGuideBinding
    private lateinit var prefs: AppPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGuideBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)

        binding.btnBack.setOnClickListener {
            markSeenAndFinish()
        }

        binding.btnOpenShizukuGithub.setOnClickListener {
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_GITHUB_URL)))
            }
        }

        binding.btnFinishGuide.setOnClickListener {
            markSeenAndFinish()
        }
    }

    private fun markSeenAndFinish() {
        prefs.hasSeenGuide = true
        finish()
    }

    override fun onBackPressed() {
        prefs.hasSeenGuide = true
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    companion object {
        private const val SHIZUKU_GITHUB_URL = "https://github.com/RikkaApps/Shizuku"
    }
}
