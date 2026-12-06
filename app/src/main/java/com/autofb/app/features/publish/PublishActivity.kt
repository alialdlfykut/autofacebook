package com.autofb.app.features.publish

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.autofb.app.R
import com.autofb.app.core.service.PublishForegroundService
import com.autofb.app.core.storage.LocalDbHelper
import com.autofb.app.features.campaigns.CampaignsActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class PublishActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_publish)

        val db = LocalDbHelper(this)
        val accounts = db.getAllAccounts().filter { it.status == "active" }
        val groups = db.getAllGroups().filter { it.isEnabled }

        findViewById<TextView>(R.id.tvPublishSummary).text =
            "الحسابات النشطة: ${accounts.size} | الكروبات المفعّلة للنشر: ${groups.size}"

        findViewById<MaterialButton>(R.id.btnLaunchCampaign).setOnClickListener {
            if (accounts.isEmpty()) {
                Toast.makeText(this, "أضف حساب فيسبوك نشط أولاً.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (groups.isEmpty()) {
                Toast.makeText(this, "أضف أو فعّل كروباً واحداً على الأقل.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val name = findViewById<TextInputEditText>(R.id.etCampName).text?.toString()?.trim()
                .orEmpty().ifEmpty { "حملة سريعة" }
            val postText = findViewById<TextInputEditText>(R.id.etPostText).text?.toString()?.trim().orEmpty()
            val linkUrl = findViewById<TextInputEditText>(R.id.etLinkUrl).text?.toString()?.trim().orEmpty()
            if (postText.isEmpty() && linkUrl.isEmpty()) {
                Toast.makeText(this, "اكتب نص المنشور أو أضف رابطاً.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val interval = findViewById<TextInputEditText>(R.id.etInterval).text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 5
            val batchSize = findViewById<TextInputEditText>(R.id.etBatchSize).text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 5
            val cdEvery = findViewById<TextInputEditText>(R.id.etCooldownEvery).text?.toString()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
            val cdMins = findViewById<TextInputEditText>(R.id.etCooldownMins).text?.toString()?.toIntOrNull()?.coerceAtLeast(1) ?: 20

            db.createCampaignWithTasks(
                name = name,
                postText = postText,
                linkUrl = linkUrl,
                accounts = accounts,
                groups = groups,
                batchSize = batchSize,
                intervalMinutes = interval,
                cooldownEvery = cdEvery,
                cooldownMinutes = cdMins
            )

            val svcIntent = Intent(this, PublishForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }

            Toast.makeText(this, "🚀 تم إطلاق الحملة في الخلفية!", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, CampaignsActivity::class.java))
            finish()
        }
    }
}
