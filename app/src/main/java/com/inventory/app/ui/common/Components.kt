package com.inventory.app.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inventory.app.ui.theme.MonoTag
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.FilledTonalButton as MaterialFilledTonalButton
import androidx.compose.material3.OutlinedButton as MaterialOutlinedButton

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MaterialButton(onClick, modifier.heightIn(min = 48.dp), enabled, MaterialTheme.shapes.small, content = content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MaterialOutlinedButton(onClick, modifier.heightIn(min = 48.dp), enabled, MaterialTheme.shapes.small, content = content)

@Composable
fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) =
    MaterialFilledTonalButton(onClick, modifier.heightIn(min = 48.dp), enabled, MaterialTheme.shapes.small, content = content)

/** The white button beside a page title. */
@Composable
fun HeaderButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, maxLines: Int = 1) =
    MaterialOutlinedButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 44.dp),
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
    ) { Text(text, textAlign = TextAlign.Center, maxLines = maxLines) }

/** The yellow button that adds something. */
@Composable
fun AddButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    FloatingActionButton(
        onClick = onClick,
        modifier = modifier.size(60.dp),
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) { Icon(Icons.Rounded.Add, contentDescription = description, modifier = Modifier.size(30.dp)) }

/** [menu] adds a down arrow, for a chip that opens a list. */
@Composable
fun Chip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    menu: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
) = FilterChip(
    selected = selected,
    onClick = onClick,
    label = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    modifier = modifier.heightIn(min = 44.dp),
    leadingIcon = leading,
    trailingIcon = if (menu) ({ Icon(Icons.Rounded.ArrowDropDown, contentDescription = null) }) else null,
    shape = MaterialTheme.shapes.small,
    colors = FilterChipDefaults.filterChipColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        labelColor = MaterialTheme.colorScheme.onSurface,
        iconColor = MaterialTheme.colorScheme.onSurface,
        selectedContainerColor = MaterialTheme.colorScheme.inverseSurface,
        selectedLabelColor = MaterialTheme.colorScheme.inverseOnSurface,
        selectedLeadingIconColor = MaterialTheme.colorScheme.inverseOnSurface,
        selectedTrailingIconColor = MaterialTheme.colorScheme.inverseOnSurface,
    ),
    border = FilterChipDefaults.filterChipBorder(true, selected, borderColor = MaterialTheme.colorScheme.outlineVariant),
)

/** The bar of a main page. Its content lines up with the 20 dp page margin. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageBar(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) = TopAppBar(
    // Large text would push the title out of the bar, so it grows less than other text.
    title = { Text(title, fontSize = if (isLargeText()) 21.sp else TextUnit.Unspecified, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    modifier = Modifier.padding(horizontal = 4.dp),
    navigationIcon = {
        if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back") }
    },
    actions = {
        Spacer(Modifier.width(8.dp))
        actions()
        Spacer(Modifier.width(12.dp))
    },
)

@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }

/** Blue in light mode, dark blue in dark mode. Asks the theme, not the system, because the camera is always dark. */
@Composable
fun BluePanel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    padding: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    val color = if (dark) scheme.primaryContainer else scheme.primary
    val onColor = if (dark) scheme.onPrimaryContainer else scheme.onPrimary
    val body = @Composable { Column(Modifier.padding(padding), content = content) }
    if (onClick == null) {
        Surface(modifier.fillMaxWidth(), shape, color, onColor, content = body)
    } else {
        Surface(onClick, modifier.fillMaxWidth(), shape = shape, color = color, contentColor = onColor, content = body)
    }
}

@Composable
fun MutedText(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) = Text(
    text,
    modifier,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.bodySmall,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

/** Rows with two texts side by side have no room for large text and put them below each other. */
@Composable
fun isLargeText() = LocalDensity.current.fontScale > 1.3f

/** One line that gets smaller until it fits, for amounts and names that must not be cut. */
@Composable
fun FitText(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified) {
    var size by remember(text, style.fontSize) { mutableStateOf(style.fontSize) }
    Text(
        text,
        modifier,
        color = color,
        fontSize = size,
        softWrap = false,
        maxLines = 1,
        onTextLayout = { if (it.hasVisualOverflow && size.value > 8f) size *= 0.9f },
        style = style,
    )
}

@Composable
fun SectionHeading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)

@Composable
fun AssetTag(text: String, modifier: Modifier = Modifier, maxLines: Int = 1) =
    Surface(modifier, RoundedCornerShape(6.dp), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 3.dp), style = MonoTag, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }

/**
 * For every text field. Compose lets a field take touches up to 40 dp above and below itself, so that a stylus can start there.
 * That blocks buttons and fields nearby. A clipped layer ends the touch area at the edge of the field.
 */
fun Modifier.keepTouchesInside() = clipToBounds()

/** The label is part of the text field, so screen readers announce it and a tap on it opens the keyboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabeledField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    error: String? = null,
    isError: Boolean = error != null,
    help: String? = null,
    placeholder: String? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val scheme = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val textColor = if (enabled) scheme.onSurface else scheme.onSurface.copy(alpha = 0.38f)
    val colors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = scheme.surfaceContainer,
        unfocusedContainerColor = scheme.surfaceContainer,
        disabledContainerColor = scheme.surfaceContainer,
        errorContainerColor = scheme.surfaceContainer,
    )
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.keepTouchesInside().then(modifier).semantics(mergeDescendants = true) { if (isError) error(error ?: "Invalid input") },
        enabled = enabled,
        readOnly = readOnly,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = textColor),
        keyboardOptions = keyboardOptions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        visualTransformation = visualTransformation,
        interactionSource = interactions,
        cursorBrush = SolidColor(if (isError) scheme.error else scheme.primary),
    ) { innerTextField ->
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, color = textColor, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            // The minimum width makes the box as wide as the field.
            Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                OutlinedTextFieldDefaults.DecorationBox(
                    value = value,
                    innerTextField = innerTextField,
                    enabled = enabled,
                    singleLine = singleLine,
                    visualTransformation = visualTransformation,
                    interactionSource = interactions,
                    isError = isError,
                    placeholder = placeholder?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                    leadingIcon = leadingIcon,
                    trailingIcon = trailingIcon,
                    supportingText = (error?.takeIf { it.isNotEmpty() } ?: help)?.let { { Text(it) } },
                    colors = colors,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 13.dp),
                    container = {
                        OutlinedTextFieldDefaults.Container(enabled, isError, interactions, colors = colors, shape = MaterialTheme.shapes.small)
                    },
                )
            }
        }
    }
}
