package com.voicepad.app.zh

/**
 * What the word breakdown shows: a Chinese text, its translation (if any),
 * and which word was tapped. Pure Kotlin so it can be unit-tested.
 */
data class BreakdownRequest(
    val chinese: String,
    val translation: String? = null,
    /** Language of [translation]; meanings are only matched against English. */
    val translationLanguage: String? = null,
    val focus: Focus? = null,
) {
    sealed interface Focus {
        /** A character offset in [chinese]. */
        data class Chinese(val offset: Int) : Focus
        /** A character offset in [translation]. */
        data class Translation(val offset: Int) : Focus
    }

    val translationIsEnglish: Boolean get() = translationLanguage == "en"

    companion object {
        /** Mandarin, or Cantonese (written in the same characters). */
        fun isChinese(language: String?) = language == "zh" || language == "yue"
    }
}
