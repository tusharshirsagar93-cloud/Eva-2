package com.albert.eva.rules

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.albert.eva.config.EvaConfigManager
import com.albert.eva.contacts.EvaContactResolver
import com.albert.eva.security.EvaSecurityGuard
import com.albert.eva.service.CapturedNotification
import com.albert.eva.service.EvaAccessibilityService
import com.albert.eva.service.EvaNotificationService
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
    private var pendingNotifReplyTarget: CapturedNotification? = null
    private var pendingNotifReplyText: String? = null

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

        // 0a. Pending Notification Reply Confirmation
        val pendingNotif = pendingNotifReplyTarget
        val pendingReply = pendingNotifReplyText
        if (pendingNotif != null && pendingReply != null) {
            if (Regex("^(haan|han|yes|confirm|ok|kar do|bhej do|हाँ|हां|да|подтверждаю)").containsMatchIn(lower)) {
                pendingNotifReplyTarget = null
                pendingNotifReplyText = null
                val ok = EvaNotificationService.instance?.sendNotificationReply(pendingNotif, pendingReply) == true
                val msg = if (ok) {
                    if (isRu) "Ответ отправлен ${pendingNotif.title}, Альберт сэр."
                    else "Ji Albert Sir, ${pendingNotif.title} ko WhatsApp reply bhej diya hai."
                } else {
                    if (isRu) "Не удалось отправить ответ, Альберт сэр."
                    else "Maaf kijiye Albert Sir, notification reply send nahi ho paya."
                }
                return LocalExecutionResult(true, msg, locale, "NOTIF_REPLY_SENT")
            }
            if (Regex("^(nahi|no|cancel|mat karo|नहीं|нет|отмена)").containsMatchIn(lower)) {
                pendingNotifReplyTarget = null
                pendingNotifReplyText = null
                val msg = if (isRu) "Отменено, Альберт сэр." else "Theek hai Albert Sir, reply cancel kar diya."
                return LocalExecutionResult(true, msg, locale, "NOTIF_REPLY_CANCEL")
            }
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

        // 1. Flashlight / Torch
        if (Regex("(torch|flashlight|flash\\s*light|टॉर्च|फ्लैशलाइट|фонарик)").containsMatchIn(lower)) {
            val turnOff = Regex("(off|band|bujhao|ऑफ|बंद|выключи)").containsMatchIn(lower)
            val turnOn = Regex("(on|chalu|jalao|चालू|ऑन|включи)").containsMatchIn(lower)
            val enable = if (turnOff) false else true
            if (turnOn || turnOff || lower.trim().length <= 16) {
                val ok = setTorch(enable)
                val msg = if (ok) {
                    if (isRu) {
                        if (enable) "Фонарик включен, Альберт сэр." else "Фонарик выключен, Альберт сэр."
                    } else {
                        if (enable) "Ji Albert Sir, torch on kar di hai." else "Ji Albert Sir, torch off kar di hai."
                    }
                } else {
                    if (isRu) "Фонарик недоступен, Альберт сэр." else "Maaf kijiye Albert Sir, flashlight control available nahi hai."
                }
                return LocalExecutionResult(true, msg, locale, if (enable) "TORCH_ON" else "TORCH_OFF")
            }
        }

        // 2. Volume Control
        if (Regex("(volume|awaaz|वॉल्यूम|आवाज़|आवाज|громкость)").containsMatchIn(lower)) {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val curVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val pctMatch = Regex("(\\d{1,3})\\s*%?").find(lower)
            val newVol = when {
                lower.contains("mute") || lower.contains("silent") || lower.contains("बंद") -> 0
                lower.contains("full") || lower.contains("max") || lower.contains("फुल") -> maxVol
                pctMatch != null -> {
                    val pct = pctMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: 50
                    (maxVol * pct / 100f).toInt().coerceIn(0, maxVol)
                }
                Regex("(up|badhao|zyada|बढ़ाओ|громче)").containsMatchIn(lower) -> (curVol + maxVol / 5).coerceAtMost(maxVol)
                Regex("(down|kam|ghatao|कम|тише)").containsMatchIn(lower) -> (curVol - maxVol / 5).coerceAtLeast(0)
                else -> null
            }
            if (newVol != null) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, newVol, AudioManager.FLAG_SHOW_UI)
                val pctOut = (newVol * 100f / maxVol.coerceAtLeast(1)).toInt()
                val msg = if (isRu) "Громкость установлена на $pctOut%, Альберт сэр."
                else "Ji Albert Sir, volume $pctOut% par set kar di hai."
                return LocalExecutionResult(true, msg, locale, "VOLUME")
            }
        }

        // 3. Battery Status
        if (Regex("(battery|charging|बैटरी|заряд)").containsMatchIn(lower)) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            val msg = if (isRu) "Заряд батареи $pct%, Альберт сэр."
            else "Albert Sir, phone ki battery abhi $pct% hai."
            return LocalExecutionResult(true, msg, locale, "BATTERY")
        }

        // 4. Timer
        if (Regex("(timer|टाइमर|таймер)").containsMatchIn(lower)) {
            val numMatch = Regex("(\\d+)\\s*(second|sec|minute|min|hour|hr|सेकंड|मिनट|घंटे|секунд|минут)?", RegexOption.IGNORE_CASE).find(lower)
            val amount = numMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 60
            val unit = numMatch?.groupValues?.getOrNull(2)?.lowercase().orEmpty()
            val seconds = when {
                unit.startsWith("hour") || unit.startsWith("hr") || unit.contains("घंट") -> amount * 3600
                unit.startsWith("sec") || unit.contains("सेकंड") || unit.contains("секунд") -> amount
                else -> amount * 60
            }
            val timerIntent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                putExtra(AlarmClock.EXTRA_MESSAGE, "Eva Timer")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            runCatching { context.startActivity(timerIntent) }
            val msg = if (isRu) "Таймер запущен, Альберт сэр."
            else "Ji Albert Sir, timer start kar diya hai."
            return LocalExecutionResult(true, msg, locale, "SET_TIMER")
        }

        // 5. Alarm
        if (Regex("(alarm|अलार्म|будильник)").containsMatchIn(lower)) {
            val timeMatch = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm|a\\.m\\.|p\\.m\\.|baje|बजे)?", RegexOption.IGNORE_CASE).find(lower)
            var hour = timeMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val minute = timeMatch?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            val meridiem = timeMatch?.groupValues?.getOrNull(3)?.lowercase().orEmpty()
            if (hour != null) {
                if ((meridiem.contains("pm") || meridiem.contains("p.m") || lower.contains("shaam") || lower.contains("raat")) && hour < 12) {
                    hour += 12
                } else if ((meridiem.contains("am") || meridiem.contains("a.m")) && hour == 12) {
                    hour = 0
                }
                hour = hour.coerceIn(0, 23)
            }
            val alarmIntent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                if (hour != null) {
                    putExtra(AlarmClock.EXTRA_HOUR, hour)
                    putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
                    putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                } else {
                    putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                }
                putExtra(AlarmClock.EXTRA_MESSAGE, "Eva Alarm")
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            runCatching { context.startActivity(alarmIntent) }
            val msg = if (hour != null) {
                val formatted = String.format(Locale.US, "%02d:%02d", hour, minute.coerceIn(0, 59))
                if (isRu) "Будильник установлен на $formatted, Альберт сэр."
                else "Ji Albert Sir, $formatted ka alarm set kar diya hai."
            } else {
                if (isRu) "Открываю будильник, Альберт сэр." else "Ji Albert Sir, alarm app open kar rahi hoon."
            }
            return LocalExecutionResult(true, msg, locale, "SET_ALARM")
        }

        // 6. What did I miss / Notifications Summary
        if (Regex("(what\\s*did\\s*i\\s*miss|notifications?|kya\\s*miss\\s*kiya|नोटिफिकेशन|уведомлен)").containsMatchIn(lower)) {
            if (EvaNotificationService.instance == null) {
                val msg = if (isRu) "Включите доступ к уведомлениям в Настройках, Альберт сэр."
                else "Albert Sir, notifications padhne ke liye Settings mein Notification Access on karein."
                return LocalExecutionResult(true, msg, locale, "NOTIF_PERMISSION")
            }
            val list = EvaNotificationService.getRecentNotifications(5)
            if (list.isEmpty()) {
                val msg = if (isRu) "Новых уведомлений нет, Альберт сэр."
                else "Albert Sir, abhi koi nayi notification nahi hai."
                return LocalExecutionResult(true, msg, locale, "NOTIF_EMPTY")
            }
            val summary = list.joinToString(". ") { "${it.appLabel}: ${it.title} - ${it.text.take(60)}" }
            val msg = if (isRu) "Вот последние уведомления: $summary"
            else "Albert Sir, aapki recent notifications: $summary"
            return LocalExecutionResult(true, msg, locale, "NOTIF_SUMMARY")
        }

        // 7. WhatsApp Notification Quick Reply
        val waReplyMatch = Regex("(?:whatsapp\\s*(?:pe|par)?\\s*reply\\s*(?:do|karo|bhejo)?\\s*[:\\-]?\\s*(.+))", RegexOption.IGNORE_CASE).find(text)
        if (waReplyMatch != null) {
            val replyBody = waReplyMatch.groupValues[1].trim()
            val latest = EvaNotificationService.getLatestWhatsappNotification()
            if (latest != null && replyBody.isNotEmpty()) {
                pendingNotifReplyTarget = latest
                pendingNotifReplyText = replyBody
                val msg = if (isRu) "Отправить ответ «$replyBody» для ${latest.title}? Подтвердите."
                else "Albert Sir, kya main ${latest.title} ko \"$replyBody\" reply bhej doon? Confirm karne ke liye Haan boliye."
                return LocalExecutionResult(true, msg, locale, "WHATSAPP_REPLY_CONFIRM")
            }
        }

        // 8. Screen Scroll / Click / Type (Accessibility)
        if (Regex("(scroll\\s*down|neeche\\s*scroll|niche\\s*scroll|नीचे\\s*स्क्रॉल|прокрути\\s*вниз)").containsMatchIn(lower)) {
            val ok = EvaAccessibilityService.instance?.scrollScreen(down = true) == true
            val msg = if (ok) {
                if (isRu) "Прокручиваю вниз, Альберт сэр." else "Ji Albert Sir, neeche scroll kar rahi hoon."
            } else {
                if (isRu) "Включите Accessibility для управления экраном." else "Albert Sir, screen scroll karne ke liye Accessibility on karein."
            }
            return LocalExecutionResult(true, msg, locale, "SCROLL_DOWN")
        }
        if (Regex("(scroll\\s*up|upar\\s*scroll|ऊपर\\s*स्क्रॉल|прокрути\\s*вверх)").containsMatchIn(lower)) {
            val ok = EvaAccessibilityService.instance?.scrollScreen(down = false) == true
            val msg = if (ok) {
                if (isRu) "Прокручиваю вверх, Альберт сэр." else "Ji Albert Sir, upar scroll kar rahi hoon."
            } else {
                if (isRu) "Включите Accessibility для управления экраном." else "Albert Sir, screen scroll karne ke liye Accessibility on karein."
            }
            return LocalExecutionResult(true, msg, locale, "SCROLL_UP")
        }
        val clickMatch = Regex("^(?:click|tap|press|दबाओ|क्लिक\\s*करो)\\s+(?:on\\s+)?(.+)$", RegexOption.IGNORE_CASE).find(text)
        if (clickMatch != null) {
            val target = clickMatch.groupValues[1].trim()
            val ok = EvaAccessibilityService.instance?.clickByText(target) == true
            val msg = if (ok) {
                if (isRu) "Нажимаю «$target», Альберт сэр." else "Ji Albert Sir, \"$target\" par click kar diya hai."
            } else {
                if (isRu) "Кнопка «$target» не найдена на экране." else "Albert Sir, screen par \"$target\" nahi mila."
            }
            return LocalExecutionResult(true, msg, locale, "SCREEN_CLICK")
        }
        val typeMatch = Regex("^(?:type|likho|लिखो)\\s+(.+)$", RegexOption.IGNORE_CASE).find(text)
        if (typeMatch != null) {
            val toType = typeMatch.groupValues[1].trim()
            val ok = EvaAccessibilityService.instance?.typeIntoFocusedOrFirstInput(toType) == true
            val msg = if (ok) {
                if (isRu) "Ввожу текст, Альберт сэр." else "Ji Albert Sir, \"$toType\" type kar diya hai."
            } else {
                if (isRu) "Поле ввода не найдено." else "Albert Sir, screen par koi input box nahi mila."
            }
            return LocalExecutionResult(true, msg, locale, "SCREEN_TYPE")
        }

        // 9. Skip Ad
        if (Regex("(skip\\s*ad|ad\\s*skip|स्किप|пропустить)").containsMatchIn(lower) || lower == "skip") {
            EvaAccessibilityService.instance?.skipAd()
            val msg = if (isRu) "Нажимаю «Пропустить рекламу», Альберт сэр." else "Ji Albert Sir, maine Skip Ad click kar diya hai."
            return LocalExecutionResult(true, msg, locale, "SKIP_AD")
        }

        // 10. Home / Minimize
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

        // 11. Back
        if (Regex("(go\\s*back|back\\s*jao|wapas\\s*jao|वापस|назад)").containsMatchIn(lower) || lower == "back") {
            EvaAccessibilityService.instance?.goBack()
            val msg = if (isRu) "Возвращаюсь назад, Альберт сэр." else "Ji Albert Sir, back ja rahi hoon."
            return LocalExecutionResult(true, msg, locale, "GO_BACK")
        }

        // 12. Time
        if (Regex("(\\btime\\b|what\\s*time|kya\\s*time|kitne\\s*baje|टाइम|समय|वक्त|कितने\\s*बजे|который\\s*час|сколько\\s*времени)").containsMatchIn(lower)) {
            val timeStr = SimpleDateFormat("hh:mm a", if (isRu) Locale("ru", "RU") else Locale("en", "IN")).format(Date())
            val msg = if (isRu) "Сейчас $timeStr, Альберт сэр." else "Albert Sir, abhi $timeStr ho rahe hain."
            return LocalExecutionResult(true, msg, locale, "TIME")
        }

        // 13. Date
        if (Regex("(\\bdate\\b|what\\s*day|aaj\\s*kya\\s*tarikh|aaj\\s*kaun\\s*sa|kaun\\s*sa\\s*(din|day)|डेट|तारीख|कौन\\s*सा\\s*(दिन|डे)|आज\\s*(की\\s*डेट|का\\s*दिन|कौन\\s*सा)|какое\\s*сегодня\\s*число|какой\\s*сегодня\\s*день)").containsMatchIn(lower)) {
            val dateStr = SimpleDateFormat("EEEE, d MMMM yyyy", if (isRu) Locale("ru", "RU") else Locale("hi", "IN")).format(Date())
            val msg = if (isRu) "Сегодня $dateStr, Альберт сэр." else "Albert Sir, aaj $dateStr hai."
            return LocalExecutionResult(true, msg, locale, "DATE")
        }

        // 14. Media Controls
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

        // 15. YouTube Search
        val ytRegex = Regex("(?:youtube\\s*(?:kholo\\s*(?:aur|and)?|pe|par|mein|on)?\\s*(.+?)\\s*(?:chalao|search|dikhao|play|lagao)|search\\s+youtube\\s+(?:for\\s+)?(.+)|(.+?)\\s+(?:gaana|song|songs|video)\\s*(?:lagao|chalao|bajao|play|लगाओ|चलाओ|बजाओ))", RegexOption.IGNORE_CASE)
        ytRegex.find(text)?.let { match ->
            val q = listOf(1, 2, 3).mapNotNull { match.groupValues.getOrNull(it)?.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().replace(Regex("(?i)^(?:aur|and|tum|movie\\s*ke|ke)\\s+"), "").trim()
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

        // 16. WhatsApp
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

        // 17. Call Contact (natural Hindi/Hinglish/English/Russian + Dual-SIM)
        val simIdx = when {
            Regex("""(?:sim\s*2|सिम\s*2)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) -> 1
            else -> 0
        }
        val isCallIntent = Regex("""(?:\bcall\b|\bphone\b|\bdial\b|कॉल|काल|कोल|फ़ोन|फोन|नंबर|number|mila|मिला|позвони)""", RegexOption.IGNORE_CASE).containsMatchIn(lower) &&
            Regex("""(?:lagao|laga|lagana|karo|kar|dial|call|mila|laga\s*do|लगा|कर|डायल|मिला|позвони)""", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        if (isCallIntent) {
            val positivePart = text.replace(Regex("""(?is).*?(?:ko\s+nahi|को\s+नहीं|nahi\s+lagana(?:\s+hai)?|नहीं\s+लगाना(?:\s+है)?)[,:\s]*"""), "")
            val cleanedTarget = positivePart
                .replace(Regex("""(?i)(?:sim\s*[12]|सिम\s*[12]|main\s+bhi\s+achha\s+h[uo]+|मैं\s+भी\s+अच्छा\s+हूं|मैं\s+भी\s+अच्छा\s+हूँ)"""), " ")
                .replace(Regex("""(?i)(?:\b(?:eva|kya|tum|mujhe|mera|meri|mere|jara|zara|please|ko|se|to|call|phone|karo|lagao|laga|lagana|sakti|sakte|ho|hai|kar|do|dial)\b|एवा|इवा|ईवा|युवा|क्या|तुम|मुझे|मेरा|मेरी|मेरे|जरा|को|से|तो|कॉल|फ़ोन|फोन|करो|लगाओ|लगा|लगाना|सकती|सकते|हो|है|दो)"""), " ")
                .replace(Regex("""\s+"""), " ").trim()
            val resolved = EvaContactResolver.resolveContact(context, cleanedTarget)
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

        // 18. Schedule / Reminder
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

        // 19. Open Permitted Apps (Known + Dynamic Installed Apps)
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
                else -> {
                    val appTarget = lower
                        .replace(Regex("\\b(open|launch|kholo|chalao|app|please|karo)\\b"), " ")
                        .replace(Regex("(?:खोलो|ओपन|चलाओ|открой)"), " ")
                        .trim()
                    if (appTarget.length >= 2) {
                        val launchedLabel = launchAppByLabel(appTarget)
                        if (launchedLabel != null) {
                            val msg = if (isRu) "Открываю $launchedLabel, Альберт сэр." else "Ji Albert Sir, $launchedLabel khol rahi hoon."
                            return LocalExecutionResult(true, msg, locale, "OPEN_APP")
                        }
                    }
                }
            }
        }

        // 20. Greetings
        if (Regex("^(hello|hi|namaste|namaskar|привет|здравствуйте)[!\\s]*$").containsMatchIn(lower)) {
            val msg = if (isRu) "Здравствуйте, Альберт сэр! Я Ева, слушаю Вас." else "Namaste Albert Sir! Main Eva hoon, bataiye main aapki kya madad kar sakti hoon?"
            return LocalExecutionResult(true, msg, locale, "GREETING")
        }

        return null
    }

    fun executeAiAction(rawAiText: String, locale: String): String {
        val actionRegex = Regex("""`?\[ACTION:([A-Za-z_]+)(?:\|([^\]]*))?\]`?""")
        val actionMatch = actionRegex.find(rawAiText) ?: return rawAiText
        val cleanText = actionRegex.replace(rawAiText, "").replace(Regex("\\s{2,}"), " ").trim()
        val action = actionMatch.groupValues[1].uppercase()
        val args = actionMatch.groupValues.getOrNull(2)?.split("|").orEmpty()
        val arg0 = args.getOrNull(0)?.trim().orEmpty()
        val arg1 = args.getOrNull(1)?.trim().orEmpty()
        when (action) {
            "CALL" -> {
                val resolved = EvaContactResolver.resolveContact(context, arg0)
                if (resolved != null) {
                    val simIdx = if (arg1.contains("2")) 1 else 0
                    val callIntent = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(resolved.phoneNumber)}")).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                        runCatching { val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager; val accounts = tm.callCapablePhoneAccounts; if (accounts.isNotEmpty()) callIntent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, accounts.getOrElse(simIdx) { accounts[0] }) }
                    }
                    runCatching { context.startActivity(callIntent) }
                }
            }
            "YOUTUBE" -> if (arg0.isNotEmpty()) {
                val yt = Intent(Intent.ACTION_SEARCH).apply { setPackage("com.google.android.youtube"); putExtra("query", arg0); flags = Intent.FLAG_ACTIVITY_NEW_TASK }
                runCatching { context.startActivity(yt) }.onFailure { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(arg0)}")).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }) }
            }
            "OPEN_URL" -> if (arg0.isNotEmpty()) {
                val shortcut = EvaConfigManager.getUrlShortcut(context, arg0)
                val u = shortcut ?: if (arg0.startsWith("http", true)) arg0 else if (arg0.contains(".") && !arg0.contains(" ")) "https://$arg0" else "https://www.google.com/search?q=${Uri.encode(arg0)}"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK }) }
            }
            "OPEN_APP" -> if (arg0.isNotEmpty()) launchAppByLabel(arg0.lowercase())
            "WHATSAPP" -> { val resolved = if (arg0.isNotEmpty()) EvaContactResolver.resolveContact(context, arg0) else null; if (resolved != null) openWhatsappChat(resolved.phoneNumber) else launchPackage("com.whatsapp") }
            "TORCH" -> setTorch(!arg0.equals("off", true))
            "VOLUME" -> evaluateAndExecute("volume $arg0", locale)
            "ALARM" -> evaluateAndExecute("alarm $arg0", locale)
            "TIMER" -> evaluateAndExecute("timer $arg0 sec", locale)
            "SCROLL" -> EvaAccessibilityService.instance?.scrollScreen(down = !arg0.equals("up", true))
            "SWIPE" -> EvaAccessibilityService.instance?.swipeHorizontal(left = !arg0.equals("right", true))
            "CLICK" -> if (arg0.isNotEmpty()) EvaAccessibilityService.instance?.clickByText(arg0)
            "TYPE" -> if (arg0.isNotEmpty()) EvaAccessibilityService.instance?.typeIntoFocusedOrFirstInput(arg0)
            "HOME" -> EvaAccessibilityService.instance?.goHome()
            "BACK" -> EvaAccessibilityService.instance?.goBack()
            "SKIP_AD" -> EvaAccessibilityService.instance?.skipAd()
            "NOTIFICATIONS" -> evaluateAndExecute("what did i miss", locale)
            "BATTERY" -> evaluateAndExecute("battery", locale)
            "DATE_TIME" -> evaluateAndExecute("aaj kaun sa din aur time hai", locale)
        }
        return cleanText
    }

    private fun setTorch(enable: Boolean): Boolean {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val cameraId = cm.cameraIdList.firstOrNull { id ->
                cm.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return false
            cm.setTorchMode(cameraId, enable)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun launchAppByLabel(queryLower: String): String? {
        val pm = context.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = pm.queryIntentActivities(mainIntent, 0)
        for (ri in apps) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg in EvaSecurityGuard.BLOCKED_PACKAGES) continue
            val label = ri.loadLabel(pm).toString()
            val latinQ = EvaContactResolver.transliterateToLatin(queryLower)
            if (label.lowercase().contains(queryLower) || (latinQ.length >= 3 && label.lowercase().contains(latinQ))) {
                launchPackage(pkg)
                return label
            }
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
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }
}
