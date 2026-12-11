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

    private val HONORIFICS = setOf("bhai", "ji", "sir", "madam", "didi", "bro", "mos")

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

    private fun tokenizeName(raw: String): List<String> {
        val out = mutableListOf<String>()
        for (chunk in raw.split(Regex("[^a-zA-Z0-9]+"))) {
            if (chunk.isEmpty()) continue
            val parts = Regex("[A-Z]?[a-z]+|[A-Z]+(?=[A-Z]|$)|[0-9]+").findAll(chunk)
            var added = false
            for (p in parts) {
                if (p.value.isNotEmpty()) {
                    out.add(p.value.lowercase())
                    added = true
                }
            }
            if (!added) out.add(chunk.lowercase())
        }
        return out
    }

    private fun tokenSimilarity(q: String, c: String): Double {
        if (q.isEmpty() || c.isEmpty()) return 0.0
        if (q == c) return 1.0
        if (c.startsWith(q) || q.startsWith(c)) return 0.92
        val dist = levenshtein(q, c)
        return 1.0 - dist.toDouble() / maxOf(q.length, c.length)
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

        val rawTokens = lowerQuery.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (rawTokens.size == 1) {
            val aliases = RELATION_MAP[rawTokens[0]]
            if (aliases != null) {
                val hit = allContacts.firstOrNull { (name, _) ->
                    val n = name.lowercase()
                    aliases.any { alias -> n.contains(alias) }
                }
                if (hit != null) {
                    return MatchedContact(hit.first, hit.second, "relation")
                }
            }
        }

        val exactHit = allContacts.firstOrNull { (name, _) ->
            val n = name.lowercase()
            n == lowerQuery || n == latinQuery || (latinQuery.length >= 4 && n.contains(latinQuery))
        }
        if (exactHit != null) {
            return MatchedContact(exactHit.first, exactHit.second, "transliteration")
        }

        val qTokens = latinQuery.split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (qTokens.isEmpty()) return null
        val hasPrimaryQuery = qTokens.any { it !in HONORIFICS }

        var best: Pair<String, String>? = null
        var bestScore = 0.0
        for (pair in allContacts) {
            val cTokens = tokenizeName(pair.first)
            if (cTokens.isEmpty()) continue

            var total = 0.0
            var denom = 0.0
            var primaryHit = false
            for (qt in qTokens) {
                val bestT = cTokens.maxOfOrNull { ct -> tokenSimilarity(qt, ct) } ?: 0.0
                val isHon = qt in HONORIFICS && qTokens.size > 1
                val weight = if (isHon) 0.35 else 1.0
                if (!isHon && bestT >= 0.70) primaryHit = true
                total += bestT * weight
                denom += weight
            }
            var score = if (denom > 0) total / denom else 0.0
            if (hasPrimaryQuery && !primaryHit) score *= 0.3

            if (score >= 0.62 && score > bestScore) {
                bestScore = score
                best = pair
            }
        }
        return best?.let { MatchedContact(it.first, it.second, "token-fuzzy") }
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
