package com.wdysln9ux.anidesu

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnidesuProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnidesuProvider())

        openSettings = { settingsContext ->
            AlertDialog.Builder(settingsContext)
                .setTitle("Anidesu")
                .setMessage(
                    "Login Anidesu menggunakan akun Google melalui browser eksternal. " +
                        "Setelah login, kembali ke CloudStream. Status login belum dapat " +
                        "diverifikasi sampai Anidesu menyediakan mekanisme pengembalian sesi " +
                        "yang didukung untuk aplikasi pihak ketiga."
                )
                .setPositiveButton("Buka Chrome") { _, _ ->
                    val loginUri = Uri.parse("https://play.anidesu.id/login")
                    val chromeIntent = Intent(Intent.ACTION_VIEW, loginUri)
                        .setPackage("com.android.chrome")
                    try {
                        settingsContext.startActivity(chromeIntent)
                    } catch (_: Exception) {
                        settingsContext.startActivity(
                            Intent(Intent.ACTION_VIEW, loginUri)
                        )
                    }
                }
                .setNegativeButton("Tutup", null)
                .show()
        }
    }
}
