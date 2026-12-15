package com.bayan.studio.ui

import android.content.Intent
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.core.graphics.drawable.toBitmap
import com.bayan.studio.R
import com.bayan.studio.data.QuranFonts
import com.bayan.studio.data.QuranRepository
import com.bayan.studio.data.AppLegalDocument
import com.bayan.studio.data.AppSupport
import com.bayan.studio.data.AppThemeMode
import com.bayan.studio.data.ListeningExitBehavior

@Composable
fun MoreScreen(vm: BayanViewModel, repo: QuranRepository?) {
    val context = LocalContext.current
    var sources by rememberSaveable { mutableStateOf(false) }
    var fonts by rememberSaveable { mutableStateOf(false) }
    var downloads by rememberSaveable { mutableStateOf(false) }
    var defaults by rememberSaveable { mutableStateOf(false) }
    var themePicker by rememberSaveable { mutableStateOf(false) }
    var listeningExitPicker by rememberSaveable { mutableStateOf(false) }
    var about by rememberSaveable { mutableStateOf(false) }
    var support by rememberSaveable { mutableStateOf(false) }
    val versionName = remember(context) { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "غير متاح" }
    var legalPage by rememberSaveable { mutableStateOf<String?>(null) }
    AppLegalDocument.entries.firstOrNull { it.name == legalPage }?.let { document ->
        LegalDocumentScreen(document, onBack = { legalPage = null }, onMessage = { vm.message = it })
        return
    }
    if(defaults) {
        BackHandler { defaults=false }
        DefaultSettingsScreen(vm,onBack={defaults=false})
        return
    }
    if (downloads && repo != null) {
        BackHandler { downloads = false }
        OfflineDownloadsScreen(vm, repo, onBack = { downloads = false })
        return
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).testTag("more-screen")) {
        ReferenceHeader("المزيد")
        LazyColumn(Modifier.fillMaxSize().testTag("more-items")) {
            item { MoreHeading("التفضيلات") }
            item { MoreRow("مظهر التطبيق", Icons.Outlined.DarkMode, "app-theme-setting", subtitle = vm.themeMode.label) { themePicker = true } }
            item { MoreRow("الإعدادات الافتراضية",Icons.Outlined.Tune,"default-settings") { defaults=true } }
            item {
                MoreRow("عند الخروج من المشغّل", Icons.Outlined.Headphones, "listening-exit-setting",
                    subtitle = vm.listeningExitBehavior.label) { listeningExitPicker = true }
            }
            item {
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .toggleable(vm.televisionBackgroundPlayback, role = Role.Switch, onValueChange = vm::setTelevisionBackgroundPlayback)
                    .testTag("television-background-playback").padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Icon(Icons.Outlined.Headphones, null, tint = ReferenceGreen, modifier = Modifier.size(25.dp))
                    Column(Modifier.weight(1f)) {
                        Text("استمرار صوت التلفاز", style = MaterialTheme.typography.bodyLarge)
                        Text("تابع التلاوة عند إطفاء الشاشة أو مغادرة التطبيق، مع أزرار تحكم في الإشعار. لا يعمل عند إيقاف الهاتف بالكامل.",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    Switch(checked = vm.televisionBackgroundPlayback, onCheckedChange = null)
                }
            }
            item { MoreHeading("المحتوى") }
            item {
                MoreRow("التنزيلات دون اتصال", Icons.Outlined.DownloadForOffline, "offline-downloads",
                    subtitle = "تتوفّر بعد تحميل فهرس القرآن".takeIf { repo == null }, enabled = repo != null) { downloads = true }
            }
            item { MoreRow("مصدر القرآن والتلاوة", Icons.Outlined.Info, "sources-and-licenses") { sources = true } }
            item { MoreRow("زيارة Quran.com", Icons.Outlined.Language, "open-quran-com") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, QuranRepository.SOURCE_URL.toUri())) }.onFailure { vm.message = "تعذّر فتح Quran.com." }
            } }
            item { HorizontalDivider(color = Line); MoreHeading("الخطوط") }
            item { MoreRow("الخطوط المتاحة للكروما", Icons.Outlined.TextFields, "available-quran-fonts") { fonts = true } }
            item {
                HorizontalDivider(color = Line)
                MoreRow("ادعم تطوير بيان", Icons.Outlined.FavoriteBorder, "support-bayan") { support = true }
            }
            item {
                HorizontalDivider(color = Line)
                MoreHeading("تواصل معنا")
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SupportTile("Discord", SupportIcons.Discord, "contact-discord") {
                        SupportActions.open(context, AppSupport.DISCORD).onFailure { vm.message = "تعذّر فتح Discord. تأكد من وجود متصفح أو تطبيق مناسب." }
                    }
                    SupportTile("Instagram", SupportIcons.Instagram, "contact-instagram") {
                        SupportActions.open(context, AppSupport.INSTAGRAM).onFailure { vm.message = "تعذّر فتح Instagram. تأكد من وجود متصفح أو تطبيق مناسب." }
                    }
                }
            }
            item { HorizontalDivider(color = Line); MoreHeading("عن بيان") }
            item { MoreRow("معلومات التطبيق", Icons.Outlined.Info, "about-bayan", subtitle = "الإصدار \u2066$versionName\u2069 · Android 6.0 وما فوق") { about = true } }
            item { MoreRow("موقع بيان الرسمي", Icons.Outlined.Language, "open-bayan-website") {
                SupportActions.open(context, AppSupport.WEBSITE).onFailure { vm.message = "تعذّر فتح موقع بيان." }
            } }
            item { MoreRow("مستودع بيان الرسمي", Icons.Outlined.Code, "open-bayan-github", subtitle = "Bayan-studio/Bayan") {
                SupportActions.open(context, AppSupport.GITHUB).onFailure { vm.message = "تعذّر فتح مستودع بيان الرسمي." }
            } }
            item { HorizontalDivider(color = Line); MoreHeading("الخصوصية والاستخدام") }
            item { MoreRow("سياسة الخصوصية", Icons.Outlined.PrivacyTip, "open-privacy-policy") { legalPage = AppLegalDocument.PRIVACY.name } }
            item { MoreRow("شروط الاستخدام", Icons.Outlined.Description, "open-terms-of-use") { legalPage = AppLegalDocument.TERMS.name } }
            item { MoreRow("البيانات والأذونات", Icons.Outlined.VerifiedUser, "open-data-and-permissions") { legalPage = AppLegalDocument.DATA_AND_PERMISSIONS.name } }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
    if (about) AlertDialog(onDismissRequest = { about = false }, icon = { AboutBayanIcon() }, title = { Text("بيان") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()).testTag("about-bayan-dialog"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("استوديو عربي لتنسيق الآيات مع التلاوة وتحرير الفيديو وتصديره على جهازك.")
            Text("الإصدار \u2066$versionName\u2069 · Android 6.0 وما فوق")
            Text("المطوّر ${AppSupport.DEVELOPER}")
            Text("يأتي نص القرآن والترجمات من Quran.com والخطوط الإضافية من Quran Foundation. تتوفر التلاوات من عدة مصادر بحسب القارئ والإصدار.")
            Text("وسائطك ومشاريعك تبقى محلية. لا توجد حسابات أو إعلانات أو تحليلات استخدام داخل هذا الإصدار.")
            TextButton(onClick = { SupportActions.open(context, AppSupport.DISCORD).onFailure { vm.message = "تعذّر فتح مجتمع بيان." } }, modifier = Modifier.heightIn(min = 48.dp).testTag("report-bayan-issue")) { Text("الإبلاغ عن مشكلة في مجتمع بيان") }
        }
    }, confirmButton = { TextButton(onClick = { about = false }) { Text("تم") } })
    if (support) SupportDialog(onDismiss = { support = false }, onMessage = { vm.message = it })
    if (listeningExitPicker) AlertDialog(
        onDismissRequest = { listeningExitPicker = false },
        title = { Text("عند الخروج من المشغّل") },
        text = {
            Column(Modifier.testTag("listening-exit-picker")) {
                ListeningExitBehavior.entries.forEach { behavior ->
                    val selected = vm.listeningExitBehavior == behavior
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 60.dp).selectable(
                            selected = selected, role = Role.RadioButton,
                            onClick = { vm.setListeningExitBehavior(behavior); listeningExitPicker = false },
                        ).testTag("listening-exit-${behavior.storageValue}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(behavior.label, Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { listeningExitPicker = false }) { Text("إغلاق") } },
    )
    if (themePicker) AlertDialog(onDismissRequest = { themePicker = false }, title = { Text("مظهر التطبيق") }, text = {
        Column(Modifier.testTag("app-theme-picker")) {
            AppThemeMode.entries.forEach { mode ->
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).selectable(selected = vm.themeMode == mode, role = Role.RadioButton,
                    onClick = { vm.setThemeMode(mode); themePicker = false }).testTag("theme-${mode.storageValue}"), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = vm.themeMode == mode, onClick = null)
                    Text(mode.label, Modifier.weight(1f).padding(start = 12.dp))
                    Icon(when (mode) { AppThemeMode.SYSTEM -> Icons.Outlined.BrightnessAuto; AppThemeMode.LIGHT -> Icons.Outlined.LightMode; AppThemeMode.DARK -> Icons.Outlined.DarkMode }, null)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { themePicker = false }) { Text("إغلاق") } })
    if (sources) AlertDialog(onDismissRequest = { sources = false }, title = { Text("مصدر القرآن الكريم") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("يأتي نص القرآن وفهرس الآيات والترجمات من Quran.com. يعرض المشغّل والاستوديو المزامنة عند توفر توقيت مطابق للتسجيل المختار.")
            Text("QUD Technologies - Qur’anic Universal Audio (https://qud.dev)", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://github.com/QUD-Technologies/quranic-universal-audio/blob/main/LICENSE".toUri())) }
                    .onFailure { vm.message = "تعذّر فتح رخصة بيانات التوقيت." }
            }) { Text("رخصة بيانات التوقيت ↗", color = ReferenceGreen) }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://huggingface.co/datasets/voltarostudio/quran-word-timings-mp3quran".toUri())) }
                    .onFailure { vm.message = "تعذّر فتح بيانات توقيت Voltarostudio." }
            }) { Text("Quran word timings · Voltarostudio · CC BY 4.0 ↗", color = ReferenceGreen) }
            TextButton(onClick = {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, "https://huggingface.co/datasets/enver/quran-letter-timing-v10-ctc-makhraj".toUri())) }
                    .onFailure { vm.message = "تعذّر فتح بيانات توقيت EveryAyah." }
            }) { Text("EveryAyah · enver Quran V10 · Apache 2.0 ↗", color = ReferenceGreen) }
            Text("تعديلات الكروما منفصلة عن النص المرجعي. تبقى ملفات المستخدم على جهازه. يمكنك تنزيل بيانات سور تختارها للعمل دون اتصال؛ جلب بيانات جديدة يحتاج الإنترنت.")
            TextButton(onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, QuranRepository.SOURCE_URL.toUri())) }.onFailure { vm.message = "تعذّر فتح مصدر القرآن." } }) { Text("Quran.com ↗", color = ReferenceGreen) }
        }
    }, confirmButton = { TextButton(onClick = { sources = false }) { Text("تم") } })
    if (fonts) AlertDialog(onDismissRequest = { fonts = false }, title = { Text("خطوط الاستوديو") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("الخطوط العربية الأساسية مضمّنة. أنماط Quran.com الإضافية تُجهّز عند اختيارها، وتُنزّل ملفات الصفحات المطلوبة فقط.", color = Muted)
            QuranFonts.options.forEach { option -> Column {
                Text(option.label,style=MaterialTheme.typography.bodyLarge)
                QuranFonts.unavailableReason(option.id)?.let { Text(it,color=Muted,style=MaterialTheme.typography.bodySmall) }
            } }
            Text("خطوط Quran.com مقدّمة من Quran Foundation. بيانات الرسم ورموز الكلمات تبقى منفصلة عن النص المرجعي وتعديلاتك. تجويد QCF V4 يحتاج Android 13 أو أحدث.", color = Muted, style = MaterialTheme.typography.bodySmall)
            Text("تراخيص الخطوط الأساسية مضمّنة مع التطبيق. استخدام خطوط Quran Foundation وتخزينها يتبع شروط المصدر وحساب المطوّر.",color=Muted,style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={runCatching { context.startActivity(Intent(Intent.ACTION_VIEW,"https://api-docs.quran.com/docs/tutorials/fonts/font-rendering/".toUri())) }.onFailure { vm.message="تعذّر فتح توثيق الخطوط." }}) { Text("توثيق الخطوط وشروط المصدر ↗") }
        }
    }, confirmButton = { TextButton(onClick = { fonts = false }) { Text("تم") } })
}

@Composable
private fun SupportDialog(onDismiss: () -> Unit, onMessage: (String) -> Unit) {
    val context = LocalContext.current
    val financialSupport = context.resources.getBoolean(R.bool.external_financial_support)
    val scrollState = rememberScrollState()
    var showBankDetails by rememberSaveable { mutableStateOf(false) }
    var copyMessage by rememberSaveable { mutableStateOf<String?>(null) }
    if (financialSupport && AppSupport.hasBankTransfer && showBankDetails) {
        BankTransferDialog(onBack = { showBankDetails = false })
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("ادعم تطوير بيان") },
        text = {
            SupportDialogContent(scrollState, "support-bayan-dialog", copyMessage) {
                if (financialSupport) {
                    MoreRow("اشترِ لي قهوة", SupportIcons.Coffee, "support-buy-me-a-coffee") {
                        SupportActions.open(context, AppSupport.BUY_ME_A_COFFEE)
                            .onFailure { onMessage("تعذّر فتح Buy Me a Coffee.") }
                    }
                    MoreRow("Patreon", SupportIcons.Patreon, "support-patreon") {
                        SupportActions.open(context, AppSupport.PATREON)
                            .onFailure { onMessage("تعذّر فتح Patreon.") }
                    }
                    if (AppSupport.BINANCE_ID.isNotBlank()) MoreRow("Binance", SupportIcons.Binance, "support-binance",
                        subtitle = "نسخ المعرّف \u2066${AppSupport.BINANCE_ID}\u2069",
                        trailing = { Icon(Icons.Outlined.ContentCopy, null) }) {
                        SupportActions.copyText(context, "Binance ID", AppSupport.BINANCE_ID)
                            .onSuccess {
                                onDismiss()
                                onMessage("نُسخ معرّف Binance إلى الحافظة.")
                            }
                            .onFailure { onMessage("تعذّر نسخ معرّف Binance.") }
                    }
                    if (AppSupport.PAYMENT_EMAIL.isNotBlank()) MoreRow(
                        "PayPal وRedotPay",
                        Icons.Outlined.ContentCopy,
                        "support-payment-email",
                        subtitle = "نسخ البريد الإلكتروني\n\u2066${AppSupport.PAYMENT_EMAIL}\u2069",
                    ) {
                        copyMessage = SupportActions.copyText(context, "PayPal / RedotPay", AppSupport.PAYMENT_EMAIL).fold(
                            onSuccess = { "نُسخ البريد الإلكتروني إلى الحافظة." },
                            onFailure = { "تعذّر نسخ البريد الإلكتروني." },
                        )
                    }
                    if (AppSupport.hasBankTransfer) MoreRow("تحويل مصرفي", Icons.Outlined.AccountBalance, "support-bank-transfer",
                        subtitle = "دوكاسكوبي · اليورو (\u2066${AppSupport.BANK_CURRENCY}\u2069)") {
                        copyMessage = null
                        showBankDetails = true
                    }
                    HorizontalDivider(color = Line, modifier = Modifier.padding(horizontal = 20.dp))
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                        Text("للدعم عبر منصة أو طريقة أخرى، تواصل معي عبر", style = MaterialTheme.typography.bodySmall, color = Muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = { SupportActions.open(context, AppSupport.INSTAGRAM)
                                    .onFailure { onMessage("تعذّر فتح Instagram.") } },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("support-other-instagram"),
                            ) { Text("Instagram") }
                            TextButton(
                                onClick = { SupportActions.open(context, AppSupport.DISCORD)
                                    .onFailure { onMessage("تعذّر فتح Discord.") } },
                                modifier = Modifier.heightIn(min = 48.dp).testTag("support-other-discord"),
                            ) { Text("Discord") }
                        }
                    }
                } else {
                    Text("شارك ملاحظاتك واقتراحاتك في مجتمع بيان.", style = MaterialTheme.typography.bodyMedium)
                    MoreRow("مجتمع بيان على Discord", SupportIcons.Discord, "support-community") {
                        SupportActions.open(context, AppSupport.DISCORD)
                            .onFailure { onMessage("تعذّر فتح مجتمع بيان.") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("إغلاق") } },
    )
}

@Composable
private fun BankTransferDialog(onBack: () -> Unit) {
    val context = LocalContext.current
    var copyMessage by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onBack,
        title = { Text("بيانات التحويل المصرفي") },
        text = {
            SupportDialogContent(rememberScrollState(), "support-bank-dialog", copyMessage) {
                Text(
                    "عملة التحويل هي اليورو (\u2066${AppSupport.BANK_CURRENCY}\u2069)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Ink,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp).testTag("support-bank-currency"),
                )
                listOf(
                    Triple("beneficiary", "اسم المستفيد", AppSupport.BANK_BENEFICIARY),
                    Triple("iban", "رقم الحساب المصرفي الدولي (آيبان)", AppSupport.BANK_IBAN),
                    Triple("swift", "رمز البنك (سويفت)", AppSupport.BANK_SWIFT),
                    Triple("beneficiary-bank", "بيانات بنك المستفيد", AppSupport.BENEFICIARY_BANK),
                    Triple("intermediary-bank", "بيانات البنك الوسيط", AppSupport.INTERMEDIARY_BANK),
                ).filter { it.third.isNotBlank() }.forEach { (id, label, value) ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClickLabel = "نسخ $label") {
                                copyMessage = SupportActions.copyText(context, label, value).fold(
                                    onSuccess = { "تم النسخ إلى الحافظة." },
                                    onFailure = { "تعذّر النسخ إلى الحافظة." },
                                )
                            }
                            .testTag("support-bank-$id").padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = Ink)
                            Text(
                                value,
                                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                                color = Muted,
                                textAlign = TextAlign.Right,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Icon(Icons.Outlined.ContentCopy, contentDescription = null, tint = ReferenceGreen)
                    }
                    HorizontalDivider(color = Line)
                }
            }
        },
        confirmButton = { TextButton(onClick = onBack) { Text("رجوع") } },
    )
}

@Composable
private fun SupportDialogContent(
    scrollState: ScrollState,
    tag: String,
    copyMessage: String?,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        Column(Modifier.weight(1f, fill = false).verticalScroll(scrollState).testTag(tag), content = content)
        copyMessage?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = Ink,
                modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun AboutBayanIcon() {
    val context = LocalContext.current
    val darkAppearance = MaterialTheme.colorScheme.background.luminance() < .5f
    val size = 56.dp
    val pixels = with(LocalDensity.current) { size.roundToPx() }
    val icon = remember(context, darkAppearance, pixels) {
        val configuration = Configuration().apply {
            uiMode = if (darkAppearance) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        }
        val iconContext = context.createConfigurationContext(configuration)
        requireNotNull(iconContext.getDrawable(R.mipmap.ic_launcher)).toBitmap(pixels, pixels).asImageBitmap()
    }
    Image(icon, contentDescription = null, modifier = Modifier.size(size).testTag("about-bayan-icon"))
}

@Composable
private fun MoreHeading(text: String) {
    Text(text, color = Muted, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() })
}

@Composable
private fun MoreRow(title: String, icon: ImageVector, tag: String, subtitle: String? = null, enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, color = androidx.compose.ui.graphics.Color.Transparent, modifier = Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            Icon(icon, null, tint = if (enabled) ReferenceGreen else Muted, modifier = Modifier.size(25.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink else Muted)
                subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Muted) }
            }
            trailing?.invoke()
        }
    }
}

@Composable
private fun SupportTile(label: String, icon: ImageVector, tag: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = MaterialTheme.colorScheme.surfaceContainerLow, shape = MaterialTheme.shapes.small,
        modifier = Modifier.width(96.dp).heightIn(min = 96.dp).testTag(tag).semantics(mergeDescendants = true) { contentDescription = "$label، يفتح رابطًا خارج التطبيق" }) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Icon(icon, null, tint = ReferenceGreen, modifier = Modifier.size(28.dp)) }
            Text(label, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}
