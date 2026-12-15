package com.sinyalpusula.app

import android.Manifest
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.osmdroid.config.Configuration
import com.sinyalpusula.app.ui.KirikoTheme
import com.sinyalpusula.app.ui.MainScreen

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        viewModel.onPermissionResult(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Koyu tema: durum ve gezinme çubuğu simgeleri açık renk
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)

        // osmdroid, MapView oluşturulmadan önce yapılandırılmalı
        Configuration.getInstance().load(
            applicationContext,
            getSharedPreferences("osmdroid", Context.MODE_PRIVATE)
        )
        Configuration.getInstance().userAgentValue = packageName
        // Bakılan harita parçaları telefonda kalır; internet yokken de o yerler görünür
        Configuration.getInstance().tileFileSystemCacheMaxBytes = 1024L * 1024 * 1024
        Configuration.getInstance().tileFileSystemCacheTrimBytes = 900L * 1024 * 1024

        requestPermissionsIfNeeded()

        setContent {
            KirikoTheme {
                MainScreen(viewModel)
            }
        }

        lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { visible = true; viewModel.start() }
                Lifecycle.Event.ON_PAUSE -> { visible = false; viewModel.stop() }
                else -> {}
            }
        })
    }

    private fun requestPermissionsIfNeeded() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
        )
        // Kayıt bildirimi ve sinyal uyarıları için (Android 13+)
        if (android.os.Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        permissionLauncher.launch(perms.toTypedArray())
    }

    companion object {
        /** Ekran önde mi (arka plan servisi widget'ı ancak ekran kapalıyken günceller). */
        @Volatile var visible = false
    }
}
