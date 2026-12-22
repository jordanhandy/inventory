package com.inventory.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.inventory.app.ui.navigation.AppNavHost
import com.inventory.app.ui.theme.InventoryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as InventoryApplication).container
        setContent {
            InventoryTheme {
                AppNavHost(container = container)
            }
        }
    }
}
