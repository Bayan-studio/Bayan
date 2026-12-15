package com.bayan.studio.data

enum class AppThemeMode(val storageValue: String, val label: String) {
    SYSTEM("system", "حسب النظام"), LIGHT("light", "فاتح"), DARK("dark", "داكن");

    fun usesDarkTheme(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromStorage(value: String?): AppThemeMode = entries.firstOrNull { it.storageValue == value } ?: DARK
    }
}
