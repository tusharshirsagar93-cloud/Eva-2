package com.albert.eva.rules

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.provider.MediaStore
import android.Manifest
import android.content.pm.PackageManager
import android.provider.Settings
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import android.view.KeyEvent
import com.albert.eva.contacts.EvaContactResolver
import com.albert.eva.security.EvaSecurityGuard
import com.albert.eva.service.EvaAccessibilityService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocalExecutionResult(
    val handled: Boolean,
    val reply: String,
    val locale: String,
    val actionLabel: String
)

class EvaLocalRules(private val context: Context) {

    private var pendingWhatsappContactNumber: String? = null
    private var pendingWhatsappContactName: String? = null

    fun detectLocale(text: String, preferred: String): String {
        if (preferred == "ru-RU" || preferred == "hi-IN") return preferred
        return if (text.any { it in '\u0400'..'\u04FF' }) "ru-RU" else "hi-IN"
    }

    fun evaluateAndExecute(rawInput: String, preferredLocale: String): LocalExecutionResult? {
        val text = rawInput.trim()
        if (text.isEmpty()) return null

        val locale = detectLocale(text, preferredLocale)
        val isRu = locale == "ru-RU"
        val lower = text.lowercase()

        // 0. Hard Security Block
        val sec = EvaSecurityGuard.checkCommand(text, isRu)
        if (sec.blocked) {
            return LocalExecutionResult(true, sec.refusalMessage, locale, "SECURITY_BLOCK")
        }

        // 0b. Pending WhatsApp New Chat Confirmation
        val pendingNum = pendingWhatsappContactNumber
        val pendingName = pendingWhatsappContactName
        if (pendingNum != null && pendingName != null) {
            if (Regex("^(haan|han|yes|confirm|ok|kar do|हाँ|हां|да|подтверждаю)").containsMatchIn(lower)) {
                pendingWhatsappContactNumber = null
                pendingWhatsappContactName = null
                openWhatsappChat(pendingNum)
                val msg = if (isRu) {
                    "Подтверждено, Альберт сэр. Открываю новый чат в WhatsApp с $pendingName."
                } else {
                    "Ji Albert Sir, confirm ho gaya. Main $pendingName ke saath WhatsApp par nayi chat open kar rahi hoon."
                }
                return LocalExecutionResult(true, msg, locale, "WHATSAPP_NEW_CHAT")
            }
            if (Regex("^(nahi|no|cancel|mat karo|नहीं|нет|отмена)").containsMatchIn(lower)) {
                pendingWhatsappContactNumber = null
                pendingWhatsappContactName = null
                val msg = if (isRu) "Отменено, Альберт сэр." else "Theek hai Albert Sir, WhatsApp chat cancel kar di."
                return LocalExecutionResult(true, msg, locale, "WHATSAPP_CANCEL")
            }
        }

        // 1. Skip Ad
        if (Regex("(skip\\s*ad|ad\\s*skip|स्किप|пропустить)").containsMatchIn(lower) || lower == "skip") {
            EvaAccessibilityService.instance?.skipAd()
            val msg = if (isRu) "Нажимаю «Пропустить рекламу», Альберт сэр." else "Ji Albert Sir, maine Skip Ad click kar diya hai."
            return LocalExecutionResult(true, msg, locale, "SKIP_AD")
        }

        // 2. Home / Minimize
        if (Regex("(go\\s*home|home\\s*screen|minimize|होम|मिनिमाइज|домой|сверни)").containsMatchIn(lower)) {
            val ok = EvaAccessibilityService.instance?.goHome() == true
            if (!ok) {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(homeIntent)
            }
            val msg = if (isRu) "Перехожу на главный экран, Альберт сэр." else "Ji Albert Sir, Home screen par ja rahi hoon."
            return LocalExecutionResult(true, msg, locale, "GO_HOME")
        }

        // 3. Back
        if (Regex("(go\\s*back|back\\s*jao|wapas\\s*jao|वापस|назад)").containsMatchIn(lower) || lower == "back") {
            EvaAccessibilityService.instance?.goBack()
            val msg = if (isRu) "Возвращаюсь назад, Альберт сэр." else "Ji Albert Sir, back ja rahi hoon."
            return LocalExecutionResult(true, msg, locale, "GO_BACK")
        }

        // 4. Time
        if (Regex("(what\\s*time|kya\\s*time|kitne\\s*baje|कितने\\s*बजे|который\\s*час|сколько\\s*времени)").containsMatchIn(lower)) {
            val timeStr = SimpleDateFormat("hh:mm a", if (isRu) Locale("ru", "RU") else Locale("en", "IN")).format(Date())
            val msg = if (isRu) "Сейчас $timeStr, Альберт сэр." else "Albert Sir, abhi $timeStr ho rahe hain."
            return LocalExecutionResult(true, msg, locale, "TIME")
        }

        // 5. Date
        if (Regex("(what\\s*date|what\\s*day|aaj\\s*kya\\s*tarikh|kaun\\s*sa\\s*din|कौन\\s*सा\\s*दिन|какое\\s*сегодня\\s*число)").containsMatchIn(lower)) {
            val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", if (isRu) Locale("ru", "RU") else Locale("hi", "IN")).format(Date())
            val msg = if (isRu) "Сегодня $dateStr, Альберт сэр." else "Albert Sir, aaj $dateStr hai."
            return LocalExecutionResult(true, msg, locale, "DATE")
        }

        // 6. Media Controls
        if (Regex("(next\\s*(song|track)|agla\\s*gaana|следующий\\s*трек)").containsMatchIn(lower)) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            return LocalExecutionResult(true, if (isRu) "Следующий трек, Альберт сэр." else "Ji Albert Sir, agla gaana chala rahi hoon.", locale, "MEDIA_NEXT")
        }
        if (Regex("(prev(ious)?\\s*(song|track)|pichla\\s*gaana|предыдущий\\s*трек)").containsMatchIn(lower)) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            return LocalExecutionResult(true, if (isRu) "Предыдущий трек, Альберт сэр." else "Ji Albert Sir, pichla gaana chala rahi hoon.", locale, "MEDIA_PREV")
        }
        if (Regex("(pause\\s*(song|music)|gaana\\s*roko|пауза)").containsMatchIn(lower)) {
            sendMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE)
            return LocalExecutionResult(true, if (isRu) "Ставлю музыку на паузу, Альберт сэр." else "Ji Albert Sir, music pause kar diya hai.", locale, "MEDIA_PAUSE")
        }

        // 7. YouTube Search
        val ytRegex = Regex("(?:youtube\\s*(?:pe|par|mein|on)?\\s*(.+?)\\s*(?:chalao|search|dikhao|play)|search\\s+youtube\\s+(?:for\\s+)?(.+))", RegexOption.IGNORE_CASE)
        ytRegex.find(text)?.let { match ->
            val q = (match.groupValues[1].ifEmpty { match.groupValues[2] }).trim()
            if (q.isNotEmpty()) {
                val ytIntent = Intent(Intent.ACTION_SEARCH).apply {
                    setPackage("com.google.android.youtube")
                    putExtra("query", q)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                runCatching { context.startActivity(ytIntent) }.onFailure {
                    val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(q)}")).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(web)
                }
                return LocalExecutionResult(true, if (isRu) "Ищу «$q» на YouTube, Альберт сэр." else "Ji Albert Sir, YouTube par \"$q\" search kar rahi hoon.", locale, "YOUTUBE_SEARCH")
            }
        }

        // 8. WhatsApp
        if (lower.contains("whatsapp") || lower.contains("व्हाट्सएप") || lower.contains("ватсап")) {
            val waContactRegex = Regex("(?:whatsapp\\s*(?:pe|par|to)?\\s*(.+?)\\s*(?:ko\\s*(?:message|chat)|को\\s*मैसेज)|написать\\s+в\\s+ватсап\\s+(.+))", RegexOption.IGNORE_CASE)
            val contactMatch = waContactRegex.find(text)
            val rawName = (contactMatch?.groupValues?.getOrNull(1).orEmpty().ifEmpty { contactMatch?.groupValues?.getOrNull(2).orEmpty() }).trim()
            if (rawName.isNotEmpty()) {
                val resolved = EvaContactResolver.resolveContact(context, rawName)
                if (resolved != null) {
                    pendingWhatsappContactNumber = resolved.phoneNumber
                    pendingWhatsappContactName = resolved.displayName
                    val msg = if (isRu) {
                        "Альберт сэр, подтвердите: открыть новый чат в WhatsApp с ${resolved.displayName}?"
                    } else {
                        "Albert Sir, kya main ${resolved.displayName} ke saath WhatsApp par nayi chat open karoon? Confirm karne ke liye Haan boliye."
                    }
                    return LocalExecutionResult(true, msg, locale, "WHATSAPP_CONFIRM")
                }
            }
            launchPackage("com.whatsapp")
            return LocalExecutionResult(true, if (isRu) "Открываю WhatsApp, Альберт сэр." else "Ji Albert Sir, WhatsApp khol rahi hoon.", locale, "OPEN_WHATSAPP")
        }

        // 9. Call Contact (natural Hindi/Hinglish/English/Russian + Dual-SIM)
        val simIdx = when {
            Regex("""(?:sim\s*2|सिम\s*2)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 1
            else -> 0
        }
        val isCallIntent = Regex("""(?:\bcall\b|\bphone\b|कॉल|फ़ोन|फोन|позвони)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) &&
            Regex("""(?:lagao|laga|karo|kar|dial|call|लगा|कर|позвони)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        if (isCallIntent) {
            val cleanedTarget = text
                .replace(Regex("""(?i)(?:sim\s*[12]|सिम\s*[12]|main\s+bhi\s+achha\s+h[uo]+|मैं\s+भी\s+अच्छा\s+हूं|मैं\s+भी\s+अच्छा\s+हूँ)"""), " ")
                .replace(Regex("""(?i)(?:\b(?:kya|tum|mera|meri|mere|jara|zara|please|ko|se|call|phone|karo|lagao|laga|sakti|sakte|ho|hai|kar|do|dial)\b|क्या|तुम|मेरा|मेरी|मेरे|जरा|को|से|कॉल|फ़ोन|फोन|करो|लगाओ|लगा|सकती|सकते|हो|है|दो)"""), " ")
                .replace(Regex("""\s+"""), " ").trim()
            val candidate = cleanedTarget.split(" ").lastOrNull().orEmpty()
            val resolved = EvaContactResolver.resolveContact(context, cleanedTarget)
                ?: if (candidate.isNotEmpty() && candidate != cleanedTarget) EvaContactResolver.resolveContact(context, candidate) else null
            if (resolved != null) {
                val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(resolved.phoneNumber)}")).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                    runCatching {
                        val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                        val accounts = tm.callCapablePhoneAccounts
                        if (accounts.isNotEmpty()) callIntent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, accounts.getOrElse(simIdx) { accounts[0] })
                    }
                }
                runCatching { context.startActivity(callIntent) }.onFailure {
                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(resolved.phoneNumber)}")).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK })
                }
                val msg = if (isRu) "Звоню ${resolved.displayName}, Альберт сэр." else "Ji Albert Sir, ${resolved.displayName} ko call laga rahi hoon."
                return LocalExecutionResult(true, msg, locale, "CALL_CONTACT")
            }
            if (cleanedTarget.isNotEmpty()) {
                val notFound = if (isRu) "Извините, Альберт сэр, контакт «$cleanedTarget» не найден." else "Maaf kijiye Albert Sir, \"$cleanedTarget\" contact list mein nahi mila."
                return LocalExecutionResult(true, notFound, locale, "CALL_NOT_FOUND")
            }
        }

        // 10. Schedule / Reminder
        if (Regex("(schedule|reminder|meeting\\s*add|रिमाइंडर|शेड्यूल|напомни)").containsMatchIn(lower)) {
            val calIntent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, text)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            runCatching { context.startActivity(calIntent) }
            val msg = if (isRu) "Открываю календарь для добавления события, Альберт сэр." else "Ji Albert Sir, calendar mein event add karne ke liye open kar rahi hoon."
            return LocalExecutionResult(true, msg, locale, "ADD_SCHEDULE")
        }

        // 11. Open Permitted Apps
        if (Regex("(open|launch|kholo|chalao|खोलो|открой)").containsMatchIn(lower)) {
            when {
                lower.contains("chrome") || lower.contains("क्रोम") -> {
                    launchPackage("com.android.chrome")
                    return LocalExecutionResult(true, if (isRu) "Открываю Chrome, Альберт сэр." else "Ji Albert Sir, Chrome khol rahi hoon.", locale, "OPEN_APP")
                }
                lower.contains("camera") || lower.contains("कैमरा") || lower.contains("камер") -> {
                    val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                    runCatching { context.startActivity(cam) }
                    return LocalExecutionResult(true, if (isRu) "Открываю Камеру, Альберт сэр." else "Ji Albert Sir, Camera khol rahi hoon.", locale, "OPEN_APP")
                }
                lower.contains("maps") || lower.contains("मैप्स") || lower.contains("карт") -> {
                    launchPackage("com.google.android.apps.maps")
                    return LocalExecutionResult(true, if (isRu) "Открываю Карты, Альберт сэр." else "Ji Albert Sir, Maps khol rahi hoon.", locale, "OPEN_APP")
                }
                lower.contains("calculator") || lower.contains("कैलकुलेटर") -> {
                    launchPackage("com.google.android.calculator")
                    return LocalExecutionResult(true, if (isRu) "Открываю Калькулятор, Альберт сэр." else "Ji Albert Sir, Calculator khol rahi hoon.", locale, "OPEN_APP")
                }
                lower.contains("settings") || lower.contains("सेटिंग्स") || lower.contains("настройки") -> {
                    context.startActivity(Intent(Settings.ACTION_SETTINGS).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK })
                    return LocalExecutionResult(true, if (isRu) "Открываю Настройки, Альберт сэр." else "Ji Albert Sir, Settings khol rahi hoon.", locale, "OPEN_APP")
                }
                lower.contains("youtube") || lower.contains("यूट्यूब") -> {
                    launchPackage("com.google.android.youtube")
                    return LocalExecutionResult(true, if (isRu) "Открываю YouTube, Альберт сэр." else "Ji Albert Sir, YouTube khol rahi hoon.", locale, "OPEN_APP")
                }
            }
        }

        // 12. Greetings
        if (Regex("^(hello|hi|namaste|namaskar|привет|здравствуйте)[!\\s]*$").containsMatchIn(lower)) {
            val msg = if (isRu) "Здравствуйте, Альберт сэр! Я Ева, слушаю Вас." else "Namaste Albert Sir! Main Eva hoon, bataiye main aapki kya madad kar sakti hoon?"
            return LocalExecutionResult(true, msg, locale, "GREETING")
        }

        return null
    }

    private fun launchPackage(pkg: String) {
        if (pkg in EvaSecurityGuard.BLOCKED_PACKAGES) return
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        if (intent != null) context.startActivity(intent)
    }

    private fun openWhatsappChat(phone: String) {
        val clean = phone.replace(Regex("[^\\d]"), "")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/$clean")).apply {
            setPackage("com.whatsapp")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        runCatching { context.startActivity(intent) }
    }

    private fun sendMediaKey(keyCode: Int) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }
}
