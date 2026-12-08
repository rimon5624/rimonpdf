package com.rimon.pdf

/** Matches form-field names (Hebrew / English) to the user's saved personal details. */
object Autofill {
    private val rules: List<Pair<String, List<String>>> = listOf(
        "id" to listOf("ת.ז", "תז", "ת\"ז", "תעודת זהות", "מספר זהות", "id number", "idnumber", "identity", "teudat", "tz"),
        "birth" to listOf("תאריך לידה", "לידה", "birth", "dob"),
        "email" to listOf("דוא\"ל", "דואל", "דואר אלקטרוני", "אימייל", "מייל", "email", "e-mail", "mail"),
        "phone" to listOf("טלפון", "נייד", "פלאפון", "סלולרי", "phone", "mobile", "tel", "cell"),
        "zip" to listOf("מיקוד", "zip", "postal"),
        "city" to listOf("ישוב", "יישוב", "עיר", "city", "town"),
        "street" to listOf("כתובת", "רחוב", "address", "street"),
        "company" to listOf("חברה", "ארגון", "מעסיק", "company", "organization", "employer"),
        "role" to listOf("תפקיד", "role", "position", "title"),
        "first" to listOf("שם פרטי", "first name", "firstname", "given"),
        "last" to listOf("שם משפחה", "last name", "lastname", "surname", "family"),
        "full" to listOf("שם מלא", "שם", "full name", "fullname", "name")
    )

    fun valueFor(key: String): String = when (key) {
        "full" -> listOf(Prefs.profile("first"), Prefs.profile("last")).filter { it.isNotBlank() }.joinToString(" ")
        else -> Prefs.profile(key)
    }

    /** Best guess for a field, or null. */
    fun suggest(fieldName: String): String? {
        val n = fieldName.substringAfterLast('.').lowercase().replace('_', ' ')
        for ((key, words) in rules) {
            if (words.any { n.contains(it.lowercase()) }) {
                val v = valueFor(key)
                return v.ifBlank { null }
            }
        }
        return null
    }

    fun hasProfile() = Prefs.profileKeys.any { Prefs.profile(it).isNotBlank() }

    /** Values offered as quick chips in the text tool. */
    fun chips(): List<String> = (listOf(valueFor("full")) + listOf("id", "phone", "email", "birth", "street", "city").map { valueFor(it) })
        .filter { it.isNotBlank() }.distinct()
}
