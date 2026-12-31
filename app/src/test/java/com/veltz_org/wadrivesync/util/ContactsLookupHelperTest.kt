package com.veltz_org.wadrivesync.util

import android.provider.ContactsContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactsLookupHelperTest {

    @Test
    fun extractsSingleContactDisplayNameAndRejectsGenericOrMultiSummaries() {
        assertEquals("Alex Sample", ContactsLookupHelper.extractContactDisplayName("👤 Contact · Alex Sample"))
        assertEquals("Alex Sample", ContactsLookupHelper.extractContactDisplayName("👤 \u200FAlex Sample\u202C"))
        assertEquals("דנה כהן", ContactsLookupHelper.extractContactDisplayName("📇 איש קשר · דנה כהן\nהצג איש קשר"))
        assertNull(ContactsLookupHelper.extractContactDisplayName("👤 Contact"))
        assertNull(ContactsLookupHelper.extractContactDisplayName("👤 Alice Cohen and 2 other contacts\nView all"))
        assertNull(ContactsLookupHelper.extractContactDisplayName("👤 +972 50-000-0101"))
    }

    @Test
    fun selectsBestUniquePhonesDeduplicatesFormatsAndGuardsAgainstAmbiguousPeople() {
        // Deduplicates local "050" and "+972" formats, preferring Mobile
        val singlePersonEntries = listOf(
            ContactPhoneEntry(10L, "Contact Alpha", "050-000-0101", ContactsContract.CommonDataKinds.Phone.TYPE_HOME),
            ContactPhoneEntry(10L, "Contact Alpha", "+972 50-000-0101", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        )
        val resolvedSingle = ContactsLookupHelper.selectBestUniquePhones(
            entries = singlePersonEntries,
            targetName = "Contact Alpha",
            defaultCountryDialCode = "972"
        )
        assertEquals(listOf("+972 50-000-0101"), resolvedSingle)

        // Two synced contact accounts representing the same single phone number are safe
        val syncedDupEntries = listOf(
            ContactPhoneEntry(10L, "Contact Alpha", "+972 50-000-0101", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
            ContactPhoneEntry(25L, "\u200FContact Alpha", "050-000-0101", ContactsContract.CommonDataKinds.Phone.TYPE_OTHER)
        )
        assertEquals(
            1,
            ContactsLookupHelper.selectBestUniquePhones(
                entries = syncedDupEntries,
                targetName = "Contact Alpha",
                defaultCountryDialCode = "972"
            ).size
        )

        // Two genuinely different contacts with the same display name must not be auto-guessed
        val ambiguousEntries = listOf(
            ContactPhoneEntry(10L, "Sample User", "+972 50-000-0111", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
            ContactPhoneEntry(99L, "Sample User", "+972 50-000-0199", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        )
        assertEquals(
            emptyList<String>(),
            ContactsLookupHelper.selectBestUniquePhones(
                entries = ambiguousEntries,
                targetName = "Sample User",
                defaultCountryDialCode = "972"
            )
        )
    }

    @Test
    fun reversePhoneLookupNormalizesIsraeliLocalAndInternationalFormatsCleanly() {
        val entries = listOf(
            ContactPhoneEntry(1L, "Member Beta", "050-000-0102", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
            ContactPhoneEntry(2L, "+972 50-000-0000", "+972 50-000-0000", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        )
        assertEquals(
            "Member Beta",
            ContactsLookupHelper.selectBestDisplayNameForPhone(entries, "+972 50-000-0102", defaultCountryDialCode = "972")
        )
        assertEquals(
            "Member Beta",
            ContactsLookupHelper.selectBestDisplayNameForPhone(entries, "+972 (0)50-000-0102", defaultCountryDialCode = "972")
        )
        assertEquals(
            "Member Beta",
            ContactsLookupHelper.selectBestDisplayNameForPhone(entries, "0500000102", defaultCountryDialCode = "972")
        )
        // Never returns a phone number as a display name
        assertNull(
            ContactsLookupHelper.selectBestDisplayNameForPhone(entries, "050-000-0000", defaultCountryDialCode = "972")
        )
    }

    @Test
    fun tokenSubsetMatchingResolvesUniqueDescriptiveSharedContactAndBlocksAmbiguousSubset() {
        // Unique 2-token contact saved as "איש קשר" matches descriptive vCard "איש קשר מורה למדעים"
        val uniqueEntries = listOf(
            ContactPhoneEntry(77L, "איש קשר", "+972 50-000-0103", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        )
        assertEquals(
            listOf("+972 50-000-0103"),
            ContactsLookupHelper.selectBestUniquePhones(
                entries = uniqueEntries,
                targetName = "איש קשר מורה למדעים",
                defaultCountryDialCode = "972"
            )
        )

        // Two different contacts both matching token subsets must NOT be auto-guessed
        val ambiguousSubsetEntries = listOf(
            ContactPhoneEntry(77L, "איש קשר", "+972 50-000-0103", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE),
            ContactPhoneEntry(88L, "איש קשר מורה", "+972 50-000-0104", ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
        )
        assertEquals(
            emptyList<String>(),
            ContactsLookupHelper.selectBestUniquePhones(
                entries = ambiguousSubsetEntries,
                targetName = "איש קשר מורה למדעים",
                defaultCountryDialCode = "972"
            )
        )
    }
}
