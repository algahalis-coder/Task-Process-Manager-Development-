package com.example.taskprocessmanager

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: MonitorViewModel by viewModels()
    private lateinit var auth: AuthController

    /** Pasang bahasa pilihan pengguna (Ikuti sistem / English / Indonesia). */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.localized(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TechLog.installCrashHandler()
        auth = AuthController(this, vm)
        ApcUi.fromIntent(intent)
        setContent {
            val ui by vm.state.collectAsStateWithLifecycle()
            val dark = when (ui.settings.themeMode) {
                1 -> false
                2 -> true
                else -> isSystemInDarkTheme()
            }
            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                MonitorApp(vm, auth)
                if (ui.restoreOffer) RestoreDialog(vm)
                val apcId by ApcUi.pending
                val locked = ui.locked && auth.isActive(ui.settings) && ui.settings.lockOpen
                apcId?.let { if (!locked) ApcApproveDialog(it) { ApcUi.pending.value = null } }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        ApcUi.fromIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        vm.relockIfStale()
        vm.start()
    }

    private val notifPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { }

    override fun onResume() {
        super.onResume()
        val cfg = vm.state.value.settings
        if (cfg.lite) {
            // Lite: layanan hanya dinyalakan selama sambungan Shizuku belum normal, lalu mati sendiri.
            if (vm.state.value.shizuku != ShizukuStatus.READY) KeepAliveService.start(this, auto = true)
        } else if (cfg.keepAlive) {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            KeepAliveService.start(this)
        }
        // Juga dipanggil saat kembali dari layar izin atau aplikasi Shizuku.
        vm.checkRestore()
        Thread {
            MiniApps.syncShortcuts(applicationContext)
            Downloader.resumePending(applicationContext)
        }.start()
        vm.runLogRetention()
        vm.refreshRecentApps()
        vm.refreshShizuku()
        vm.refreshApps()
        vm.refreshLogs()
        vm.refreshSuspended()
    }

    override fun onStop() {
        super.onStop()
        vm.markBackground()
        vm.stop()
    }
}

private val menuItems: List<Pair<Int, Int>> = listOf(
    Screens.PROCESS to R.string.menu_process,
    Screens.DETAIL to R.string.menu_detail,
    Screens.SERVICE to R.string.menu_service,
    Screens.BACKGROUND to R.string.menu_background,
    Screens.PERFORMANCE to R.string.menu_performance,
    Screens.LOG to R.string.menu_log,
    Screens.SETTINGS to R.string.menu_settings,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonitorApp(vm: MonitorViewModel, auth: AuthController) {
    val ui by vm.state.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableIntStateOf(Screens.PROCESS) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val actions = remember { ProcessActionState() }

    LaunchedEffect(screen) { vm.setScreen(screen) }
    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                Spacer(Modifier.height(16.dp))
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                menuItems.forEach { (id, titleRes) ->
                    NavigationDrawerItem(
                        label = { Text(stringResource(titleRes)) },
                        selected = screen == id,
                        onClick = {
                            screen = id
                            scope.launch { drawerState.close() }
                        },
                        modifier = Modifier.padding(horizontal = 12.dp),
                    )
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(menuItems.first { it.first == screen }.second)) },
                    navigationIcon = {
                        IconButton(onClick = { scope.launch { drawerState.open() } }) {
                            Text("☰", style = MaterialTheme.typography.titleLarge)
                        }
                    },
                )
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                when (screen) {
                    Screens.PROCESS -> ProcessScreen(ui, vm, actions)
                    Screens.DETAIL -> DetailScreen(ui, vm, actions)
                    Screens.SERVICE -> ServiceScreen(ui, vm)
                    Screens.BACKGROUND -> BackgroundScreen(ui, vm, actions)
                    Screens.PERFORMANCE -> PerformanceScreen(ui, vm)
                    Screens.LOG -> LogScreen(ui, vm)
                    Screens.SETTINGS -> SettingsScreen(ui, vm, auth)
                }
            }
        }
    }

    ProcessDialogs(actions, ui, vm, auth)
    PinDialog(auth)
    PinSetupDialog(auth)

    // Layar kunci menutupi seluruh aplikasi sampai verifikasi berhasil.
    if (ui.locked && auth.isActive(ui.settings) && ui.settings.lockOpen) {
        LockScreen(auth)
    }

    // Peringatan jika masih ada aplikasi beku, supaya tidak ada yang terlupa.
    var warnDismissed by rememberSaveable { mutableStateOf(false) }
    val frozen = ui.modes.filterValues { it == Modes.FROZEN }.keys
    if (frozen.isNotEmpty() && !warnDismissed) {
        AlertDialog(
            onDismissRequest = { warnDismissed = true },
            title = { Text(stringResource(R.string.frozen_warn_title)) },
            text = {
                Text(stringResource(R.string.frozen_warn_message, frozen.joinToString(", ") { vm.resolver.label(it) }))
            },
            confirmButton = {
                TextButton(onClick = {
                    warnDismissed = true
                    frozen.forEach { vm.restoreMode(it) }
                }) { Text(stringResource(R.string.frozen_warn_restore)) }
            },
            dismissButton = {
                TextButton(onClick = { warnDismissed = true }) { Text(stringResource(R.string.frozen_warn_later)) }
            },
        )
    }
}
