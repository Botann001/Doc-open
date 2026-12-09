package com.example.docopen

import android.app.Application
import android.webkit.WebView

class DocOpenApp : Application() {
    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":office")) {
            // Proses :office milik LibreOfficeKit menjalankan WebView front-end Collabora Online
            // sehingga wajib memiliki direktori data WebView tersendiri.
            WebView.setDataDirectorySuffix("office")
        }
    }
}
