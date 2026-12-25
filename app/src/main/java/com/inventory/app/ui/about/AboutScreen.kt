package com.inventory.app.ui.about

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.inventory.app.R
import java.time.Year
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AboutScreen(onBack: () -> Unit, onOpenText: (ThirdParty) -> Unit) {
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val libraries = remember { THIRD_PARTY.sortedBy { it.name.lowercase() } }
    val notices = remember { bundledNotices(context.assets).sortedBy { it.name.lowercase() } }
    var librariesExpanded by rememberSaveable { mutableStateOf(false) }
    var noticesExpanded by rememberSaveable { mutableStateOf(false) }
    val open = { entry: ThirdParty ->
        when (val terms = entry.terms) {
            is Terms.Text -> onOpenText(entry)
            // Without a browser there is nothing to open, and the row still names the license.
            is Terms.Web -> { runCatching { browser.openUri(terms.url) }; Unit }
        }
    }
    BackScaffold("About", onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Image(
                        painterResource(R.drawable.ic_launcher_foreground),
                        contentDescription = null,
                        modifier = Modifier.size(96.dp).clip(RoundedCornerShape(24.dp)).background(colorResource(R.color.brand)),
                    )
                    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
                    Text("Version $version", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    // The -night resource folder holds the version for dark backgrounds.
                    Image(
                        painterResource(R.drawable.jwh_cloud_logo),
                        contentDescription = "JWH Cloud",
                        modifier = Modifier.padding(top = 16.dp).height(40.dp),
                    )
                    Text("© ${Year.now().value} JWH Cloud Ltd.", style = MaterialTheme.typography.bodyMedium)
                }
            }
            item(key = "third-party") {
                CollapsibleLicenseSection(
                    title = "Third-party licenses",
                    entries = libraries,
                    expanded = librariesExpanded,
                    onToggle = { librariesExpanded = !librariesExpanded },
                    onOpen = open,
                )
            }
            if (notices.isNotEmpty()) {
                item(key = "notices") {
                    CollapsibleLicenseSection(
                        title = "Notices from included libraries",
                        entries = notices,
                        expanded = noticesExpanded,
                        onToggle = { noticesExpanded = !noticesExpanded },
                        onOpen = open,
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleLicenseSection(
    title: String,
    entries: List<ThirdParty>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpen: (ThirdParty) -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "${entries.size} ${if (entries.size == 1) "entry" else "entries"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.fillMaxWidth()) {
                    entries.forEach { entry ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        ListItem(
                            headlineContent = { Text(entry.name) },
                            supportingContent = { Text(entry.license) },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onOpen(entry) },
                        )
                    }
                }
            }
        }
    }
}

/** Some notices have 2 MB of text, so the lines load lazily. */
@Composable
fun LicenseTextScreen(title: String, asset: String, onBack: () -> Unit) {
    val assets = LocalContext.current.assets
    val lines by produceState(emptyList<String>(), asset) { value = withContext(Dispatchers.IO) { readLicense(assets, asset) } }
    BackScaffold(title, onBack) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
            items(lines) { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackScaffold(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) = Scaffold(
    topBar = {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") } },
        )
    },
    content = content,
)
