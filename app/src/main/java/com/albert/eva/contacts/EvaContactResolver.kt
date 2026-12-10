package com.albert.eva.contacts

import android.content.Context
import android.provider.ContactsContract
import kotlin.math.min

data class MatchedContact(
    val displayName: String,
    val phoneNumber: String,
    val method: String
)

object EvaContactResolver {

    private val RELATION_MAP: Map<String, List<String>> = mapOf(
        "मम्मी" to listOf("mummy", "mom", "mother", "maa"),
        "माँ" to listOf("mummy", "mom", "mother", "maa"),
        "мама" to listOf("mummy", "mom", "mother"),
        "पापा" to listOf("papa", "dad", "father"),
        "पिताजी" to listOf("papa", "dad", "father"),
        "папа" to listOf("papa", "dad", "father"),
        "भाई" to listOf("bhai", "brother", "bro"),
        "брат" to listOf("bhai", "brother"),
        "दीदी" to listOf("didi", "sister", "sis"),
        "сестра" to listOf("didi", "sister"),
        "बॉस" to listOf("boss", "sir", "manager"),
        "डॉक्टर" to listOf("doctor", "dr")
    )

    private val DEVANAGARI_CONSONANTS = mapOf(
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "ng",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "ny",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "ph", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v", 'श' to "sh",
        'ष' to "sh", 'स' to "s", 'ह' to "h", 'ज़' to "z", 'फ़' to "f"
    )

    private val DEVANAGARI_VOWELS = mapOf(
        'अ' to "a", 'आ' to "aa", 'इ' to "i", 'ई' to "ee", 'उ' to "u", 'ऊ' to "oo",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au"
    )

    private val DEVANAGARI_MATRAS = mapOf(
        'ा' to "a", 'ि' to "i", 'ी' to "ee", 'ु' to "u", 'ू' to "oo",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
        'ं' to "n", 'ँ' to "n", 'ः' to "h", '्' to ""
    )

    fun transliterateToLatin(input: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            val next = if (i + 1 < input.length) input[i + 1] else null
            val cons = DEVANAGARI_CONSONANTS[ch]
            if (cons != null) {
                if (next == '्') {
                    sb.append(cons)
                    i += 2
                    continue
                }
                val matra = if (next != null) DEVANAGARI_MATRAS[next] else null
                if (matra != null) {
                    sb.append(cons).append(matra)
                    i += 2
                    continue
                }
                if (i == input.length - 1 || next == ' ') {
                    sb.append(cons)
                } else {
                    sb.append(cons).append('a')
                }
                i++
                continue
            }
            val vowel = DEVANAGARI_VOWELS[ch]
            if (vowel != null) {
                sb.append(vowel)
                i++
                continue
            }
            val matraOnly = DEVANAGARI_MATRAS[ch]
            if (matraOnly != null) {
                sb.append(matraOnly)
                i++
                continue
            }
            sb.append(ch.lowercaseChar())
            i++
        }
        return sb.toString().trim()
    }

    fun resolveContact(context: Context, rawQuery: String): MatchedContact? {
        val digits = rawQuery.replace(Regex("[^\\d+]"), "")
        if (digits.length >= 6) {
            return MatchedContact(digits, digits, "number")
        }

        val allContacts = loadPhoneContacts(context)
        if (allContacts.isEmpty()) return null

        val lowerQuery = rawQuery.lowercase().trim()
        val latinQuery = transliterateToLatin(lowerQuery)

        // 1. Relation mapping (e.g., मम्मी -> Mummy / Mom)
        for ((key, aliases) in RELATION_MAP) {
            if (lowerQuery.contains(key)) {
                val hit = allContacts.firstOrNull { (name, _) ->
                    val n = name.lowercase()
                    aliases.any { alias -> n.contains(alias) }
                }
                if (hit != null) {
                    return MatchedContact(hit.first, hit.second, "relation")
                }
            }
        }

        // 2. Exact / Transliterated substring match
        val subHit = allContacts.firstOrNull { (name, _) ->
            val n = name.lowercase()
            n == lowerQuery || n == latinQuery || n.contains(latinQuery)
        }
        if (subHit != null) {
            return MatchedContact(subHit.first, subHit.second, "transliteration")
        }

        // 3. Fuzzy Levenshtein fallback
        var best: Pair<String, String>? = null
        var bestScore = 0.0
        for (pair in allContacts) {
            val n = pair.first.lowercase().replace(Regex("[^a-z0-9]"), "")
            val q = latinQuery.replace(Regex("[^a-z0-9]"), "")
            if (n.isEmpty() || q.isEmpty()) continue
            val dist = levenshtein(q, n)
            val sim = 1.0 - dist.toDouble() / maxOf(q.length, n.length)
            if (sim >= 0.58 && sim > bestScore) {
                bestScore = sim
                best = pair
            }
        }
        return best?.let { MatchedContact(it.first, it.second, "fuzzy") }
    }

    private fun loadPhoneContacts(context: Context): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        val cursor = context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            ),
            null,
            null,
            null
        ) ?: return emptyList()

        cursor.use {
            val nameIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
            val numIdx = it.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (it.moveToNext()) {
                val name = it.getString(nameIdx)?.trim() ?: continue
                val num = it.getString(numIdx)?.trim() ?: continue
                list.add(name to num)
            }
        }
        return list
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) dp[i][0] = i
        for (j in 0..b.length) dp[0][j] = j
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                dp[i][j] = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost)
            }
        }
        return dp[a.length][b.length]
    }
}
