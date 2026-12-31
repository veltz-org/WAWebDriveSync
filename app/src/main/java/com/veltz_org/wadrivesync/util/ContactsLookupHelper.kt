package com.veltz_org.wadrivesync.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.veltz_org.wadrivesync.data.html.HtmlGenerator
import com.veltz_org.wadrivesync.service.NotificationParser
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ContactPhoneEntry(
    val contactId: Long,
    val displayName: String,
    val rawNumber: String,
    val phoneType: Int = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
)

/**
 * Optional on-device ContactsContract lookup used to:
 * 1. Enrich shared WhatsApp contact cards (when WhatsApp displays only a saved contact's name without a phone number).
 * 2. Resolve raw participant phone numbers (e.g. `+972 54-...` or `054-...`) to saved display names so raw phone numbers
 *    never leak into message headers or quoted replies.
 */
object ContactsLookupHelper {

    private const val NO_MATCH_SENTINEL = "__NO_CONTACT_MATCH__"
    private val displayNameCacheByPhoneKey = ConcurrentHashMap<String, String>()

    internal fun clearDisplayNameCache() {
        displayNameCacheByPhoneKey.clear()
    }

    private val GENERIC_CONTACT_LABELS = setOf(
        "contact", "contacts", "contact card", "shared contact", "shared contacts",
        "איש קשר", "אנשי קשר", "כרטסת איש קשר", "כרטיס איש קשר", "איש קשר משותף"
    )

    private val MULTI_CONTACT_SUMMARY_REGEX = Regex(
        """(?:\band\s+\d+\s+other\s+contacts?\b|\b\d+\s+contacts?\b|ו-?\d+\s+אנשי\s+קשר)""",
        RegexOption.IGNORE_CASE
    )

    private val CONTACT_PREFIX_REGEX = Regex(
        """^(?:👤|📇)?\s*(?:contact\s*card|contact|sent\s+a\s+contact|כרטסת\s+איש\s+קשר|כרטיס\s+איש\s+קשר|איש\s+קשר|נשלח\s+איש\s+קשר)\s*[:·\-–]?\s*""",
        RegexOption.IGNORE_CASE
    )

    fun hasReadContactsPermission(context: Context): Boolean {
        return runCatching {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_CONTACTS
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    fun normalizeContactNameKey(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return NotificationParser.cleanBiDi(NotificationParser.repairMojibake(raw))
            .replace("\"", "")
            .replace("'", "")
            .replace("\u05F4", "") // ״
            .replace("\u05F3", "") // ׳
            .replace(Regex("[~@]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .lowercase(Locale.ROOT)
    }

    fun extractContactDisplayName(rawCardText: String): String? {
        if (!NotificationParser.isContactCardText(rawCardText)) return null
        val cleaned = NotificationParser.cleanBiDi(NotificationParser.repairMojibake(rawCardText))
        val lines = cleaned.lines()
            .map { it.trim() }
            .filter { it.isNotBlank() && !NotificationParser.isContactActionChromeLine(it) }
        if (lines.isEmpty()) return null
        val firstLine = lines.first()
        if (MULTI_CONTACT_SUMMARY_REGEX.containsMatchIn(firstLine)) return null

        val stripped = firstLine
            .replace(CONTACT_PREFIX_REGEX, "")
            .removePrefix("👤")
            .removePrefix("📇")
            .removeSuffix(".vcf")
            .removeSuffix(".VCF")
            .trim()
        val firstSegment = stripped
            .split('·')
            .map { it.trim() }
            .firstOrNull { seg ->
                seg.isNotBlank() &&
                    seg.lowercase(Locale.ROOT) !in GENERIC_CONTACT_LABELS &&
                    !MULTI_CONTACT_SUMMARY_REGEX.containsMatchIn(seg) &&
                    HtmlGenerator.extractContactPhones(seg).isEmpty() &&
                    !NotificationParser.isStandalonePhoneNumberGhost(seg)
            }
            ?: return null

        val cleanName = firstSegment.trim()
        if (cleanName.length < 2 || !cleanName.any { it.isLetter() }) return null
        if (cleanName.lowercase(Locale.ROOT) in GENERIC_CONTACT_LABELS) return null
        return cleanName
    }

    private fun nameTokens(raw: String): List<String> =
        normalizeContactNameKey(raw)
            .split(Regex("[\\s\\-_.,/()]+"))
            .filter { it.length >= 2 && it.any { ch -> ch.isLetter() } }
            .distinct()

    internal fun selectBestUniquePhones(
        entries: List<ContactPhoneEntry>,
        targetName: String,
        defaultCountryDialCode: String? = HtmlGenerator.defaultRegionalDialCode()
    ): List<String> {
        val targetNorm = normalizeContactNameKey(targetName)
        if (targetNorm.isBlank() || entries.isEmpty()) return emptyList()

        val exactMatches = entries.filter { normalizeContactNameKey(it.displayName) == targetNorm }
        val matchedEntries = if (exactMatches.isNotEmpty()) {
            exactMatches
        } else {
            // Safe unique token-subset fallback: e.g. card "Contact A Science Teacher" matching
            // a single saved contact "Contact A" when >= 2 name tokens match unambiguously.
            val targetToks = nameTokens(targetName).toSet()
            if (targetToks.size < 2) {
                emptyList()
            } else {
                entries.filter { entry ->
                    val entryToks = nameTokens(entry.displayName).toSet()
                    entryToks.size >= 2 && (targetToks.containsAll(entryToks) || entryToks.containsAll(targetToks))
                }
            }
        }
        if (matchedEntries.isEmpty()) return emptyList()

        data class ResolvedNum(val contactId: Long, val rawNumber: String, val digits: String, val phoneType: Int)

        val resolved = matchedEntries.mapNotNull { entry ->
            val trimmedRaw = NotificationParser.cleanBiDi(entry.rawNumber).trim()
            val digits = HtmlGenerator.normalizePhoneForWhatsApp(
                rawPhone = trimmedRaw,
                hintText = targetName,
                defaultCountryDialCode = defaultCountryDialCode
            ) ?: return@mapNotNull null
            ResolvedNum(entry.contactId, trimmedRaw, digits, entry.phoneType)
        }
        if (resolved.isEmpty()) return emptyList()

        val byContactId = resolved.groupBy { it.contactId }
        if (byContactId.size > 1) {
            val digitSets = byContactId.values.map { group -> group.map { it.digits }.toSet() }.distinct()
            if (digitSets.size != 1 || digitSets.single().size != 1) {
                // Ambiguous multiple contacts with the same display name -> do not attach a potentially wrong number
                return emptyList()
            }
        }

        return resolved
            .sortedBy { if (it.phoneType == ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE) 0 else 1 }
            .distinctBy { it.digits }
            .take(3)
            .map { it.rawNumber.ifBlank { "+${it.digits}" } }
    }

    fun lookupPhonesForContactName(context: Context, contactName: String): List<String> {
        if (!hasReadContactsPermission(context)) return emptyList()
        val normTarget = normalizeContactNameKey(contactName)
        if (normTarget.isBlank()) return emptyList()
        val searchTokens = nameTokens(contactName)
            .sortedByDescending { it.length }
            .take(2)
            .ifEmpty {
                listOfNotNull(
                    contactName.trim()
                        .replace(Regex("[~\"'״׳]+"), "")
                        .split(Regex("\\s+"))
                        .maxByOrNull { it.length }
                        ?.takeIf { it.length >= 2 }
                )
            }
        if (searchTokens.isEmpty()) return emptyList()

        return runCatching {
            val entries = mutableListOf<ContactPhoneEntry>()
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE
            )
            val selection = searchTokens.joinToString(" OR ") {
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} LIKE ?"
            }
            val args = searchTokens.map { "%$it%" }.toTypedArray()
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                args,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                val normNumIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
                val typeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
                while (cursor.moveToNext()) {
                    val cId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val dName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val rawNum = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
                    val normNum = if (normNumIdx >= 0) cursor.getString(normNumIdx).orEmpty() else ""
                    val preferredNum = normNum.ifBlank { rawNum }
                    val pType = if (typeIdx >= 0) cursor.getInt(typeIdx) else ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    if (dName.isNotBlank() && preferredNum.isNotBlank()) {
                        entries.add(ContactPhoneEntry(cId, dName, preferredNum, pType))
                    }
                }
            }
            val fromPhones = selectBestUniquePhones(entries, contactName)
            if (fromPhones.isNotEmpty()) return@runCatching fromPhones

            // Fallback: check WhatsApp profile rows in ContactsContract.Data (data1 like "972500000103@s.whatsapp.net")
            val waEntries = mutableListOf<ContactPhoneEntry>()
            val dataProj = arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.DISPLAY_NAME_PRIMARY,
                ContactsContract.Data.DATA1
            )
            val dataSel = "(${ContactsContract.Data.MIMETYPE} = ? OR ${ContactsContract.Data.DATA1} LIKE ?) AND (" +
                searchTokens.joinToString(" OR ") { "${ContactsContract.Data.DISPLAY_NAME_PRIMARY} LIKE ?" } + ")"
            val dataArgs = (listOf("vnd.android.cursor.item/vnd.whatsapp.profile", "%@s.whatsapp.net") +
                searchTokens.map { "%$it%" }).toTypedArray()
            context.contentResolver.query(
                ContactsContract.Data.CONTENT_URI,
                dataProj,
                dataSel,
                dataArgs,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.Data.DISPLAY_NAME_PRIMARY)
                val d1Idx = cursor.getColumnIndex(ContactsContract.Data.DATA1)
                while (cursor.moveToNext()) {
                    val cId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L
                    val dName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                    val jid = if (d1Idx >= 0) cursor.getString(d1Idx).orEmpty() else ""
                    val digits = jid.substringBefore('@').filter { it.isDigit() }
                    if (dName.isNotBlank() && digits.length in 7..15) {
                        waEntries.add(
                            ContactPhoneEntry(
                                cId,
                                dName,
                                "+$digits",
                                ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                            )
                        )
                    }
                }
            }
            selectBestUniquePhones(waEntries, contactName)
        }.getOrDefault(emptyList())
    }

    /**
     * Pure helper for reverse-resolving a raw phone number (`05X...` or `+972 5X...`) against
     * contact entries using canonical Israeli/international phone normalization.
     */
    internal fun selectBestDisplayNameForPhone(
        entries: List<ContactPhoneEntry>,
        rawPhone: String,
        defaultCountryDialCode: String? = HtmlGenerator.defaultRegionalDialCode()
    ): String? {
        val targetKey = NotificationParser.normalizePhoneKey(rawPhone, defaultCountryDialCode)
            ?: return null
        val matchedNames = entries.mapNotNull { entry ->
            val entryKey = NotificationParser.normalizePhoneKey(entry.rawNumber, defaultCountryDialCode)
                ?: return@mapNotNull null
            if (entryKey != targetKey) return@mapNotNull null
            val cleanName = NotificationParser.cleanTitle(entry.displayName).trim()
            if (cleanName.isBlank() ||
                NotificationParser.isStandalonePhoneNumberGhost(cleanName) ||
                !cleanName.any { it.isLetter() }
            ) {
                return@mapNotNull null
            }
            cleanName
        }.distinct()
        return matchedNames.firstOrNull()
    }

    /**
     * Looks up a saved Android contact display name for a raw phone number (handling Israeli
     * `05X-...` vs `+972 5X-...` normalization seamlessly) so raw phone numbers never leak into
     * message headers or quoted replies when a saved display name exists.
     */
    fun lookupDisplayNameByPhone(context: Context, rawPhone: String): String? {
        if (!hasReadContactsPermission(context)) return null
        val canonicalKey = NotificationParser.normalizePhoneKey(rawPhone) ?: return null
        displayNameCacheByPhoneKey[canonicalKey]?.let { cached ->
            return if (cached == NO_MATCH_SENTINEL) null else cached
        }
        val queryCandidates = buildList {
            val cleaned = NotificationParser.cleanBiDi(rawPhone).trim().trimStart('~', '@').trim()
            if (cleaned.isNotBlank()) add(cleaned)
            add("+$canonicalKey")
            if (canonicalKey.startsWith("972") && canonicalKey.length in 11..12) {
                add("0${canonicalKey.removePrefix("972")}")
            }
        }.distinct()

        val resolved = runCatching {
            val projection = arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME)
            for (candidate in queryCandidates) {
                val uri = android.net.Uri.withAppendedPath(
                    ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
                    android.net.Uri.encode(candidate)
                )
                val found = context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.PhoneLookup.DISPLAY_NAME)
                    while (cursor.moveToNext()) {
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                        val clean = NotificationParser.cleanTitle(name).trim()
                        if (clean.isNotBlank() &&
                            clean.any { it.isLetter() } &&
                            !NotificationParser.isStandalonePhoneNumberGhost(clean)
                        ) {
                            return@use clean
                        }
                    }
                    null
                }
                if (!found.isNullOrBlank()) return@runCatching found
            }
            null
        }.getOrNull()

        if (displayNameCacheByPhoneKey.size > 512) {
            displayNameCacheByPhoneKey.clear()
        }
        displayNameCacheByPhoneKey[canonicalKey] = resolved ?: NO_MATCH_SENTINEL
        return resolved
    }

    fun enrichContactCardText(
        context: Context,
        rawText: String,
        phoneLookupOverride: ((String) -> List<String>)? = null
    ): String {
        if (!NotificationParser.isContactCardText(rawText)) return rawText
        if (HtmlGenerator.extractContactPhones(rawText).isNotEmpty()) return rawText
        val name = extractContactDisplayName(rawText) ?: return rawText
        val phones = phoneLookupOverride?.invoke(name) ?: lookupPhonesForContactName(context, name)
        if (phones.isEmpty()) return rawText
        val base = NotificationParser.formatContactCardText(rawText) ?: "Contact · $name"
        return NotificationParser.mergeContactPhonesIfMissing(base, phones)
    }
}
