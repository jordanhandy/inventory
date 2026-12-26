package com.inventory.app

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.inventory.app.media.repairAttachmentTypes
import com.inventory.app.ui.navigation.AppNavHost
import com.inventory.app.ui.theme.InventoryTheme
import kotlinx.coroutines.launch
import java.io.IOException

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as InventoryApplication).container
        container.appScope.launch {
            try {
                repairAttachmentTypes(container.repository, container.blobStore, container.thumbnailGenerator)
            } catch (e: IOException) {
                Log.w("MainActivity", "Attachment repair stopped; it runs again at the next start", e)
            }
        }
        setContent {
            InventoryTheme(dynamicColor = container.displaySettings.wallpaperColors) {
                AppNavHost(container = container)
            }
        }
    }
}
