package com.albert.eva.security

object EvaSecurityGuard {
    val BLOCKED_PACKAGES: Set<String> = setOf(
        "com.phonepe.app",
        "net.one97.paytm",
        "com.google.android.apps.nbu.paisa.user",
        "in.org.npci.upiapp",
        "com.sbi.lotusintouch",
        "com.sbi.SBIFreedomPlus",
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.msf.kbank.mobile",
        "com.google.android.apps.photos",
        "com.miui.gallery",
        "com.sec.android.gallery3d"
    )

    private val BLOCKED_KEYWORDS: List<String> = listOf(
        "upi", "paytm", "phonepe", "phone pe", "gpay", "g pay", "google pay", "bhim",
        "sbi", "yono", "hdfc", "icici", "axis", "kotak", "netbanking", "bank",
        "sberbank", "tinkoff", "vtb", "otp", "cvv", "mpin", "password", "pin",
        "photos", "gallery", "google photos",
        "यूपीआई", "पेटीएम", "फोनपे", "जीपे", "बैंक", "ओटीपी", "फोटो", "गैलरी",
        "сбербанк", "тинькофф", "банк", "отп", "пароль", "фото", "галерея"
    )

    data class BlockResult(
        val blocked: Boolean,
        val matchedKeyword: String = "",
        val refusalMessage: String = ""
    )

    fun checkCommand(input: String, isRussian: Boolean): BlockResult {
        val lower = input.lowercase().trim()
        for (kw in BLOCKED_KEYWORDS) {
            val isAscii = kw.all { it.code < 128 }
            val hit = if (isAscii) {
                Regex("(^|[^a-z0-9])${Regex.escape(kw)}([^a-z0-9]|$)").containsMatchIn(lower)
            } else {
                lower.contains(kw)
            }
            if (hit) {
                val msg = if (isRussian) {
                    "Извините, Альберт сэр, по правилам безопасности я не могу открывать или читать банковские приложения, UPI, OTP или Галерею."
                } else {
                    "Maaf kijiye Albert Sir, strict security policy ke tahat main UPI, banking apps, OTPs ya Photos/Gallery ko open ya access nahi kar sakti."
                }
                return BlockResult(true, kw, msg)
            }
        }
        return BlockResult(false)
    }
}
