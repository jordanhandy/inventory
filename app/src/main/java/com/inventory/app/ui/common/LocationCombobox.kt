package com.inventory.app.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.inventory.app.model.Location
import com.inventory.app.model.buildLocationOptions
import com.inventory.app.model.filterLocationOptions

/**
 * Searchable combobox for choosing from available locations (with hierarchical path labels).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationCombobox(
    locations: List<Location>,
    selectedLocationId: String?,
    onSelectLocation: (String?) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Location",
    noneLabel: String = "None",
    excludeLocationIds: Set<String> = emptySet(),
    placeholder: String = "Search locations…",
) {
    val options = remember(locations, excludeLocationIds) {
        buildLocationOptions(locations.filter { it.id !in excludeLocationIds })
    }
    val selectedOption = remember(options, selectedLocationId) {
        options.firstOrNull { it.id == selectedLocationId }
    }

    var expanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf(selectedOption?.displayPath.orEmpty()) }

    LaunchedEffect(selectedOption?.id, selectedOption?.displayPath) {
        if (!expanded) {
            query = selectedOption?.displayPath.orEmpty()
        }
    }

    val filtered = remember(options, query, expanded, selectedOption) {
        val effectiveQuery = if (expanded && query == selectedOption?.displayPath) "" else query
        filterLocationOptions(options, effectiveQuery)
    }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { next ->
            expanded = next
            if (!next) {
                query = selectedOption?.displayPath.orEmpty()
            }
        },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                expanded = true
                if (it.isBlank() && selectedLocationId != null) {
                    onSelectLocation(null)
                }
            },
            label = { Text(label) },
            placeholder = { Text(placeholder) },
            singleLine = true,
            trailingIcon = {
                if (query.isNotEmpty() || selectedLocationId != null) {
                    IconButton(
                        onClick = {
                            query = ""
                            onSelectLocation(null)
                            expanded = false
                        },
                    ) {
                        Icon(Icons.Rounded.Clear, contentDescription = "Clear location")
                    }
                } else {
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = {
                expanded = false
                query = selectedOption?.displayPath.orEmpty()
            },
            modifier = Modifier.heightIn(max = 280.dp),
        ) {
            DropdownMenuItem(
                text = { Text(noneLabel, color = MaterialTheme.colorScheme.onSurfaceVariant) },
                onClick = {
                    onSelectLocation(null)
                    query = ""
                    expanded = false
                },
            )
            if (filtered.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("No matching locations", color = MaterialTheme.colorScheme.onSurfaceVariant) },
                    onClick = {},
                    enabled = false,
                )
            } else {
                filtered.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.displayPath) },
                        onClick = {
                            onSelectLocation(option.id)
                            query = option.displayPath
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}
