package com.wdysln9ux.anidesu

import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.app.AlertDialog
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnidesuProviderPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnidesuProvider())

        openSettings = { settingsContext ->
            val preferences = settingsContext.getSharedPreferences(
                "anidesu_auth",
                Context.MODE_PRIVATE
            )

            val tokenInput = EditText(settingsContext).apply {
                hint = "Masukkan Access Token"
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
                singleLine = true
                setText(preferences.getString("access_token", "") ?: "")
            }

            AlertDialog.Builder(settingsContext)
                .setTitle("Token Anidesu")
                .setMessage(
                    "Masukkan token akunmu. Token disimpan secara lokal di perangkat ini. " +
                        "Jangan bagikan token kepada siapa pun."
                )
                .setView(tokenInput)
                .setPositiveButton("Simpan") { _, _ ->
                    val token = tokenInput.text.toString().trim()
                    if (token.isNotEmpty()) {
                        preferences.edit().putString("access_token", token).apply()
                    } else {
                        preferences.edit().remove("access_token").apply()
                    }
                }
                .setNeutralButton("Hapus Token") { _, _ ->
                    preferences.edit().remove("access_token").apply()
                }
                .setNegativeButton("Batal", null)
                .show()
        }
    }
}
