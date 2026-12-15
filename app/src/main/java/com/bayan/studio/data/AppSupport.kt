package com.bayan.studio.data

import com.bayan.studio.BuildConfig

object AppSupport {
    const val DEVELOPER = "أحمد حياني"
    const val GITHUB = "https://github.com/Bayan-studio/Bayan"
    const val WEBSITE = "https://bayanstudio.pages.dev/"
    val BINANCE_ID = BuildConfig.SUPPORT_BINANCE_ID
    const val BUY_ME_A_COFFEE = "https://buymeacoffee.com/ahmed03"
    const val PATREON = "https://patreon.com/AhHayani"
    val PAYMENT_EMAIL = BuildConfig.SUPPORT_PAYMENT_EMAIL
    const val BANK_CURRENCY = "EUR"
    val BANK_BENEFICIARY = BuildConfig.SUPPORT_BANK_BENEFICIARY
    val BANK_IBAN = BuildConfig.SUPPORT_BANK_IBAN
    val BANK_SWIFT = BuildConfig.SUPPORT_BANK_SWIFT
    val BENEFICIARY_BANK = BuildConfig.SUPPORT_BENEFICIARY_BANK
    val INTERMEDIARY_BANK = BuildConfig.SUPPORT_INTERMEDIARY_BANK
    val hasBankTransfer get() = listOf(BANK_BENEFICIARY, BANK_IBAN, BANK_SWIFT, BENEFICIARY_BANK).all(String::isNotBlank)
    const val DISCORD = "https://discord.gg/GSNmujU2Aj"
    const val INSTAGRAM = "https://www.instagram.com/ahmed3_3hayani?evlk=bjgyY3dxMWs1MjBz"
}
