package com.watchbridge.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Text
import com.watchbridge.R
import com.watchbridge.ancs.AncsConstants
import com.watchbridge.call.WatchCalls
import com.watchbridge.notification.AppNameResolver
import com.watchbridge.notification.NotificationIcons
import com.watchbridge.settings.SettingsManager
import com.watchbridge.ui.components.Footnote
import com.watchbridge.ui.components.NavigationRow
import com.watchbridge.ui.components.SectionHeader
import com.watchbridge.ui.components.SwitchRow
import com.watchbridge.ui.components.WatchList
import com.watchbridge.ui.theme.SystemColors
import com.watchbridge.update.AppUpdater
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The pages of Settings: short lists instead of one long one. */
private enum class Page(val title: String) { MAIN("Ayarlar"), NOTIFICATIONS("Bildirimler"), APPS("Uygulamalar"), ALERTS("Uyarılar") }

@Composable
fun SettingsScreen(settings: SettingsManager) {
    var page by rememberSaveable { mutableStateOf(Page.MAIN) }
    BackHandler(page != Page.MAIN) { page = if (page == Page.APPS) Page.NOTIFICATIONS else Page.MAIN }
    // Every page starts at its top
    key(page) {
        when (page) {
            Page.MAIN -> MainSettings(settings) { page = it }
            Page.NOTIFICATIONS -> NotificationSettings(settings) { page = Page.APPS }
            Page.APPS -> AppSettings(settings)
            Page.ALERTS -> AlertSettings(settings)
        }
    }
}

@Composable
private fun MainSettings(settings: SettingsManager, onOpen: (Page) -> Unit) {
    val callsOnWatch by settings.callsOnWatch.collectAsState()
    val showPhoneInfo by settings.showPhoneInfo.collectAsState()
    val context = LocalContext.current
    // Turning "Calls on Watch" on needs the phone permissions first
    val callPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results -> settings.setCallsOnWatch(results.values.all { it }) }
    val updateState by AppUpdater.state.collectAsState()
    var canInstall by remember { mutableStateOf(AppUpdater.canInstallUpdates(context)) }
    var showAdbHint by remember { mutableStateOf(false) }
    val openInstallSettings = {
        if (!AppUpdater.openInstallPermissionSettings(context)) showAdbHint = true
    }

    // Check once when Settings opens, so an available update shows up right away
    LaunchedEffect(Unit) {
        if (AppUpdater.state.value == AppUpdater.State.Idle) AppUpdater.checkForUpdate(context)
    }
    // Back from the system "Install unknown apps" screen: refresh, and continue a waiting update
    LifecycleResumeEffect(Unit) {
        canInstall = AppUpdater.canInstallUpdates(context)
        val waiting = AppUpdater.state.value as? AppUpdater.State.NeedsInstallPermission
        if (waiting != null && canInstall) AppUpdater.downloadAndInstall(context, waiting.release)
        onPauseOrDispose { }
    }

    WatchList(Page.MAIN.title) {
        item {
            NavigationRow("Bildirimler", R.drawable.ic_notif_other, SystemColors.Red) { onOpen(Page.NOTIFICATIONS) }
        }
        item { NavigationRow("Uyarılar", R.drawable.ic_flash, SystemColors.Orange) { onOpen(Page.ALERTS) } }
        item {
            SwitchRow(
                "Saatte Aramalar", callsOnWatch && WatchCalls.hasPermissions(context),
                "Saat iPhone'unun Bluetooth sesi olduğunda saatten konuş"
            ) { enable ->
                if (enable && !WatchCalls.hasPermissions(context)) callPermissionLauncher.launch(WatchCalls.PERMISSIONS)
                else settings.setCallsOnWatch(enable)
            }
        }
        if (callsOnWatch) item {
            Footnote("Arama sesi için saati bir kez bağla: iPhone'unda Ayarlar → Bluetooth → bu saate dokun")
        }
        item {
            SwitchRow("Kutucukta iPhone", showPhoneInfo, "Bağlantı kutucuğunda adı ve pili") {
                settings.setShowPhoneInfo(it)
            }
        }

        if (AppUpdater.ENABLED) {
            item { SectionHeader("Yazılım Güncelleme") }
            item {
                UpdateRow(
                    updateState, remember { AppUpdater.installedVersion(context) },
                    onCheck = { AppUpdater.checkForUpdate(context) },
                    onInstall = { AppUpdater.downloadAndInstall(context, it) },
                    onAllowInstalls = openInstallSettings
                )
            }
            (updateState as? AppUpdater.State.Failed)?.let { failed -> item { Footnote(failed.message) } }
            if (!canInstall) item {
                NavigationRow(
                    "Güncellemelere İzin Ver", R.drawable.ic_install_apps, SystemColors.Blue, "Galaxios'un yükleyebilmesi için",
                    onClick = openInstallSettings
                )
            }
            if (showAdbHint && !canInstall) item {
                Footnote(
                    "Bu saatte bunun için ekran yok. Bir kez bilgisayardan izin ver:\n" +
                        AppUpdater.installPermissionAdbCommand(context)
                )
            }
        }
    }
}

@Composable
private fun AlertSettings(settings: SettingsManager) {
    val phoneBatteryAlert by settings.phoneBatteryAlert.collectAsState()
    val leftBehindAlert by settings.leftBehindAlert.collectAsState()
    WatchList(Page.ALERTS.title) {
        item {
            SwitchRow("iPhone Pili", phoneBatteryAlert, "%20'nin altında bileğe dokunuş") {
                settings.setPhoneBatteryAlert(it)
            }
        }
        item {
            SwitchRow("iPhone Geride Kaldı", leftBehindAlert, "Menzil dışında kalınca") {
                settings.setLeftBehindAlert(it)
            }
        }
        item {
            val context = androidx.compose.ui.platform.LocalContext.current
            var morning by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.watchbridge.phone.Morning.isOn(context)) }
            SwitchRow("Sabah Özeti", morning, "Uyanınca hava, ilk etkinlik, uyku ve bir ayet") {
                com.watchbridge.phone.Morning.setOn(context, it)
                morning = it
            }
        }
    }
}

private val CATEGORIES = listOf(
    AncsConstants.CATEGORY_INCOMING_CALL to "Gelen Aramalar",
    AncsConstants.CATEGORY_MISSED_CALL to "Cevapsız Aramalar",
    AncsConstants.CATEGORY_VOICEMAIL to "Sesli Mesaj",
    AncsConstants.CATEGORY_SOCIAL to "Sosyal",
    AncsConstants.CATEGORY_SCHEDULE to "Takvim",
    AncsConstants.CATEGORY_EMAIL to "E-posta",
    AncsConstants.CATEGORY_NEWS to "Haberler",
    AncsConstants.CATEGORY_HEALTH_AND_FITNESS to "Sağlık ve Fitness",
    AncsConstants.CATEGORY_BUSINESS_AND_FINANCE to "İş ve Finans",
    AncsConstants.CATEGORY_LOCATION to "Konum",
    AncsConstants.CATEGORY_ENTERTAINMENT to "Eğlence",
    AncsConstants.CATEGORY_OTHER to "Diğer"
)

@Composable
private fun NotificationSettings(settings: SettingsManager, onApps: () -> Unit) {
    val vibration by settings.vibrationEnabled.collectAsState()
    val respectDnd by settings.respectDnd.collectAsState()
    val showPreExisting by settings.showPreExisting.collectAsState()
    val showSilent by settings.showSilent.collectAsState()
    val muted by settings.mutedApps.collectAsState()
    val categories = settings.getAllCategoryFilters()
    WatchList(Page.NOTIFICATIONS.title) {
        item {
            NavigationRow(
                "Uygulamalar", R.drawable.ic_install_apps, SystemColors.Blue,
                if (muted.isEmpty()) "Hepsi açık" else "${muted.size} kapalı", onApps
            )
        }
        item {
            SwitchRow("Titreşim", vibration, "Aramalar her zaman titrer") { settings.setVibrationEnabled(it) }
        }
        item {
            SwitchRow("Rahatsız Etmeyin'e Uy", respectDnd, "Sadece aramalar gelir") { settings.setRespectDnd(it) }
        }
        item {
            SwitchRow("Sessizleri Göster", showSilent) { settings.setShowSilent(it) }
        }
        item {
            SwitchRow("Öncekileri Göster", showPreExisting, "Saat bağlanmadan öncekiler") {
                settings.setShowPreExisting(it)
            }
        }
        item { SectionHeader("Türler") }
        items(CATEGORIES) { (category, name) ->
            SwitchRow(name, categories[category] ?: true, icon = NotificationIcons.iconForCategory(category)) {
                settings.setCategoryEnabled(category, it)
            }
        }
    }
}

/** One switch per iPhone app that has sent something, as in the Watch app's "Mirror iPhone Alerts From". */
@Composable
private fun AppSettings(settings: SettingsManager) {
    val context = LocalContext.current
    val muted by settings.mutedApps.collectAsState()
    val apps = remember { AppNameResolver.knownApps(context) }
    WatchList(Page.APPS.title) {
        if (apps.isEmpty()) item { Footnote("Bir uygulama ilk bildiriminden sonra burada görünür.") }
        items(apps) { (id, name) ->
            SwitchRow(name, id !in muted) { settings.setAppMuted(id, !it) }
        }
    }
}

@Composable
private fun UpdateRow(
    state: AppUpdater.State,
    installedVersion: String,
    onCheck: () -> Unit,
    onInstall: (AppUpdater.Release) -> Unit,
    onAllowInstalls: () -> Unit
) {
    // label, detail, and what tapping does (null = busy, not tappable)
    val (label, detail, onClick) = when (state) {
        AppUpdater.State.Idle -> Triple("Güncellemeleri Denetle", "Sürüm $installedVersion", onCheck)
        AppUpdater.State.Checking -> Triple("Denetleniyor…", "Sürüm $installedVersion", null)
        is AppUpdater.State.UpToDate -> Triple("Güncel", "Sürüm $installedVersion", onCheck)
        is AppUpdater.State.Available -> Triple(
            "${state.release.version} sürümüne güncelle",
            "${formatMegabytes(state.release.apkSizeBytes)} · yüklemek için dokun",
            { onInstall(state.release) }
        )
        is AppUpdater.State.Downloading -> Triple(
            "İndiriliyor %${(state.progress * 100).roundToInt()}", "Sürüm ${state.release.version}", null
        )
        AppUpdater.State.Installing -> Triple("Yükleniyor…", "Sonraki ekranda onayla", null)
        is AppUpdater.State.NeedsInstallPermission ->
            Triple("Güncellemelere İzin Ver", "Sonra güncelleme devam eder", onAllowInstalls)
        is AppUpdater.State.Failed -> Triple(
            "Güncelleme Başarısız", "Tekrar denemek için dokun",
            state.release?.let { release -> { onInstall(release) } } ?: onCheck
        )
    }
    NavigationRow(
        label, R.drawable.ic_system_update,
        if (state is AppUpdater.State.Available) SystemColors.Green else SystemColors.Gray, detail
    ) { onClick?.invoke() }
}

private fun formatMegabytes(bytes: Long): String =
    if (bytes > 0) "%.1f MB".format(bytes / 1_048_576f) else "Bilinmeyen boyut"
