package com.bayan.studio.data

enum class DefaultSetting(val storageKey: String, val label: String) {
    RECITER("reciterId", "القارئ"), BASMALAH("includeBasmalah", "البسملة الافتتاحية"),
    TRANSLATION_RESOURCE("translationResourceId", "مورد الترجمة"),
    TRANSLATION_ENABLED("translationEnabled", "إظهار الترجمة"), TRANSLATION_MODE("translationMode", "نمط الترجمة"),
    FONT("fontId", "الخط"), FONT_SIZE("fontSize", "حجم النص"), WORD_LIMIT("wordLimitEnabled", "حد الكلمات"),
    MAX_WORDS("maxWordsPerFrame", "الكلمات لكل إطار"), MAX_LINES("maxLines", "حد الأسطر"),
    AUTO_FIT("autoFitText", "تصغير النص تلقائيًا"), VERSE_NUMBER("verseNumberStyle", "شكل رقم الآية"),
    SILENCE("splitAtSilence", "مواضع السكوت"), PREVIEW_RESOLUTION("previewResolution", "دقة المعاينة"),
    EXPORT_RESOLUTION("exportResolution", "دقة التصدير"), EXPORT_FRAME_RATE("exportFrameRate", "معدل إطارات التصدير"),
    LEAD_IN("leadInMs", "قبل بداية التلاوة"), TAIL_OUT("tailOutMs", "بعد نهاية التلاوة");

    companion object {
        fun fromStorage(key: String): DefaultSetting? = entries.firstOrNull { it.storageKey == key }
    }
}
