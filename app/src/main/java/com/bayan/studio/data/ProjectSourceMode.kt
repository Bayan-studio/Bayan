package com.bayan.studio.data

/** Source clocks and user-authored clocks have distinct preparation paths. */
enum class ProjectSourceMode(val key: String) {
    QURAN_COM("quran-com"), MANUAL("manual");
    companion object {
        fun fromKey(key: String): ProjectSourceMode = entries.firstOrNull { it.key == key }
            ?: error("مصدر مشروع غير معروف.")
    }
}
