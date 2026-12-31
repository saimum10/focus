package com.focus.app.ui.components

import androidx.compose.material3.IconButton
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.focus.app.R
import com.focus.app.ui.theme.spacing

/**
 * Standard screen frame: system insets, optional text "Back", scrolling content and an
 * optional pinned action area. No app bar and no shadows. Pass `scrollable = false`
 * when the content hosts its own lazy list (which must not sit inside a scroll container).
 *
 * On wide windows (tablets, foldables, landscape) the content is centered and limited to
 * [com.focus.app.ui.theme.FocusSpacing.contentMaxWidth] instead of stretching text lines
 * across the whole screen; on a phone in portrait nothing changes. The scroll area itself
 * still spans the full width, so scrolling works from the margins too.
 */
@Composable
fun FocusScreen(
    title: String,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
    scrollable: Boolean = true,
    onRefresh: (() -> Unit)? = null,
    refreshEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val spacing = MaterialTheme.spacing
    val maxWidth = spacing.contentMaxWidth
    Column(
        modifier = modifier.fillMaxSize().safeDrawingPadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().padding(horizontal = spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                IconButton(onClick = onBack) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.action_back))
                }
            } else if (onRefresh == null) {
                Spacer(Modifier.height(spacing.l))
            }
            Spacer(Modifier.weight(1f))
            if (onRefresh != null) {
                TextButton(onClick = onRefresh, enabled = refreshEnabled) {
                    Text(stringResource(R.string.profiles_refresh), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    // A lazy list inside needs a bounded height; a scrolling column must not be given one.
                    .then(if (scrollable) Modifier else Modifier.fillMaxHeight())
                    .padding(horizontal = spacing.l),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.padding(bottom = spacing.m).semantics { heading() },
                )
                content()
                Spacer(Modifier.height(spacing.l))
            }
        }
        if (actions != null) {
            Column(
                modifier = Modifier
                    .widthIn(max = maxWidth)
                    .fillMaxWidth()
                    .padding(horizontal = spacing.l, vertical = spacing.m),
                verticalArrangement = Arrangement.spacedBy(spacing.s),
            ) { actions() }
        }
    }
}

/** Centred, only as wide as the label needs, and low. Material keeps the touch area at 48dp. */
private fun Modifier.compactButton(): Modifier = fillMaxWidth()
    .wrapContentWidth(Alignment.CenterHorizontally)
    .widthIn(min = 160.dp)
    .heightIn(min = 40.dp)

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.compactButton(),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.compactButton(),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().heightIn(min = MaterialTheme.spacing.touchTarget),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

/** Small section heading inside a screen. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .padding(top = MaterialTheme.spacing.m, bottom = MaterialTheme.spacing.xs)
            .semantics { heading() },
    )
}

/** Longer texts than this show a short preview with "Learn more". */
private const val PREVIEW_LIMIT = 110

/** How much of a longer text the preview keeps, so that it and "Learn more" fit in about two lines. */
private const val PREVIEW_CUT = 80

/** Body paragraph. [secondary] uses the lower-emphasis text color. [collapse] shows a short preview of a long explanation. */
@Composable
fun BodyText(text: String, modifier: Modifier = Modifier, secondary: Boolean = false, collapse: Boolean = false) {
    ShortText(
        text = text,
        style = MaterialTheme.typography.bodyLarge,
        color = if (secondary) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onBackground,
        full = !collapse,
        modifier = modifier.padding(bottom = MaterialTheme.spacing.s),
    )
}

/** Splits [text] on blank lines; a long text becomes one preview unless [full]. */
@Composable
fun Paragraphs(text: String, secondary: Boolean = false, full: Boolean = false) {
    if (full) {
        text.split("\n\n").forEach { BodyText(it, secondary = secondary) }
    } else {
        BodyText(text, secondary = secondary, collapse = true)
    }
}

@Composable
fun NoteText(text: String, modifier: Modifier = Modifier, collapse: Boolean = false) {
    ShortText(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        full = !collapse,
        modifier = modifier.padding(vertical = MaterialTheme.spacing.s),
    )
}

/** [text] with a "Learn more" link right after its last word. */
@Composable
private fun TextWithLearnMore(
    text: String,
    style: TextStyle,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Non-breaking spaces keep the two words of the link on one line.
    val link = stringResource(R.string.learn_more).replace(' ', '\u00A0')
    val linkStyle = SpanStyle(color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
    Text(
        buildAnnotatedString {
            append(text)
            append("  ")
            withLink(LinkAnnotation.Clickable("learn_more", TextLinkStyles(style = linkStyle)) { onClick() }) {
                append(link)
            }
        },
        style = style,
        color = color,
        modifier = modifier,
    )
}

@Composable
private fun ShortText(text: String, style: TextStyle, color: Color, full: Boolean, modifier: Modifier) {
    if (full || text.length <= PREVIEW_LIMIT) {
        Text(text, style = style, color = color, modifier = modifier)
        return
    }
    var open by remember { mutableStateOf(false) }
    val preview = text.replace(Regex("\\s+"), " ").take(PREVIEW_CUT).substringBeforeLast(' ').trimEnd(',', ';', ':', '.')
    TextWithLearnMore("$preview…", style, color, { open = true }, modifier)
    if (open) LearnMoreSheet(null, text) { open = false }
}

@Composable
fun Hairline() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/** Single-choice row with a radio button; the whole row is the touch target. */
@Composable
fun SelectableRow(
    title: String,
    supporting: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val spacing = MaterialTheme.spacing
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = spacing.touchTarget)
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(top = spacing.xs, end = spacing.m))
        Column(Modifier.weight(1f).padding(vertical = spacing.xs)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
            if (supporting != null) {
                Text(
                    supporting,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = spacing.xs),
                )
            }
        }
    }
}

/** Label/value line used on the confirmation and settings screens. */
@Composable
fun InfoRow(label: String, value: String) {
    val spacing = MaterialTheme.spacing
    Column(Modifier.fillMaxWidth().padding(vertical = spacing.xs).semantics(mergeDescendants = true) {}) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
    }
}

/** Tappable settings-style row with a chevron. */
@Composable
fun NavRow(title: String, supporting: String?, onClick: () -> Unit) {
    val spacing = MaterialTheme.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = spacing.touchTarget)
            .padding(vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, supporting, Modifier.weight(1f))
        Icon(
            painterResource(R.drawable.ic_chevron),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A row whose action happens in place. It has no chevron: that is kept for rows that open a screen.
 * A null [action] leaves only the text, for entries that cannot be changed.
 */
@Composable
fun ActionRow(
    title: String,
    supporting: String?,
    action: String?,
    onAction: () -> Unit,
    enabled: Boolean = true,
    leading: (@Composable () -> Unit)? = null,
) {
    val spacing = MaterialTheme.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = spacing.touchTarget)
            .padding(vertical = spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(spacing.m))
        }
        RowText(title, supporting, Modifier.weight(1f))
        if (action != null) {
            // A screen reader hears which entry the button belongs to.
            val description = "$action: $title"
            TextButton(
                onClick = onAction,
                enabled = enabled,
                modifier = Modifier.heightIn(min = spacing.touchTarget)
                    .semantics { contentDescription = description },
            ) { Text(action, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** On/off row; the whole row toggles. [onLearnMore] is the link at the end of [supporting]. */
@Composable
fun SwitchRow(
    title: String,
    supporting: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onLearnMore: () -> Unit,
) {
    val spacing = MaterialTheme.spacing
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .heightIn(min = spacing.touchTarget)
            .padding(vertical = spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowText(title, supporting, Modifier.weight(1f).padding(end = spacing.m), onLearnMore)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun RowText(
    title: String,
    supporting: String?,
    modifier: Modifier = Modifier,
    onLearnMore: (() -> Unit)? = null,
) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        if (supporting != null) {
            val style = MaterialTheme.typography.bodyMedium
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            if (onLearnMore != null) {
                TextWithLearnMore(supporting, style, color, onLearnMore)
            } else {
                Text(supporting, style = style, color = color)
            }
        }
    }
}

/** A heading and a flat card that groups related rows. */
@Composable
fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    SectionLabel(title)
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = MaterialTheme.spacing.m), content = content)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearnMoreSheet(title: String?, body: String, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = MaterialTheme.spacing.l),
        ) {
            if (title != null) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                Spacer(Modifier.height(MaterialTheme.spacing.m))
            }
            SelectionContainer { Column { Paragraphs(body, full = true) } }
            Spacer(Modifier.height(MaterialTheme.spacing.l))
        }
    }
}

/** Static placeholder rows shown while a list loads. */
@Composable
fun LoadingSkeleton(rows: Int = 6) {
    val label = stringResource(R.string.home_loading)
    Column(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
        repeat(rows) {
            Box(
                Modifier
                    .padding(vertical = MaterialTheme.spacing.s)
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.small),
            )
        }
    }
}

/** Selectable chip. The selected state is filled with the primary color. */
@Composable
fun FocusChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelLarge) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.primary,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
        ),
        modifier = Modifier.heightIn(min = MaterialTheme.spacing.touchTarget),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChipFlow(content: @Composable () -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.s),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.xs),
    ) { content() }
}

/** Single-line search field; the keyboard's search key just dismisses the keyboard. */
@Composable
fun FocusSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        label = { Text(label) },
        shape = MaterialTheme.shapes.medium,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
        modifier = modifier.fillMaxWidth(),
    )
}
