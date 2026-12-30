package com.focus.app.ui.settings

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.focus.app.R
import com.focus.app.domain.AccentColor
import com.focus.app.domain.Appearance
import com.focus.app.domain.ThemeMode
import com.focus.app.ui.components.ChipFlow
import com.focus.app.ui.components.FocusChip
import com.focus.app.ui.components.FocusScreen
import com.focus.app.ui.components.SectionCard
import com.focus.app.ui.theme.spacing

private fun ThemeMode.label() = when (this) {
    ThemeMode.System -> R.string.theme_system
    ThemeMode.Light -> R.string.theme_light
    ThemeMode.Dark -> R.string.theme_dark
}

private fun AccentColor.label() = when (this) {
    AccentColor.Sage -> R.string.accent_sage
    AccentColor.Blue -> R.string.accent_blue
    AccentColor.Teal -> R.string.accent_teal
    AccentColor.Violet -> R.string.accent_violet
    AccentColor.Amber -> R.string.accent_amber
    AccentColor.Rose -> R.string.accent_rose
}

/** Theme, accent color and layout, opened from Settings. */
@Composable
fun AppearanceScreen(
    appearance: Appearance,
    onAppearanceChange: (Appearance) -> Unit,
    onBack: () -> Unit,
) {
    FocusScreen(title = stringResource(R.string.settings_appearance), onBack = onBack) {
        SectionCard(stringResource(R.string.appearance_theme)) {
            Spacer(Modifier.height(MaterialTheme.spacing.s))
            ChipFlow {
                ThemeMode.entries.forEach {
                    FocusChip(stringResource(it.label()), appearance.theme == it) {
                        onAppearanceChange(appearance.copy(theme = it))
                    }
                }
            }
            Spacer(Modifier.height(MaterialTheme.spacing.s))
        }

        SectionCard(stringResource(R.string.appearance_accent)) {
            Spacer(Modifier.height(MaterialTheme.spacing.s))
            ChipFlow {
                AccentColor.entries.forEach {
                    FocusChip(stringResource(it.label()), appearance.accent == it) {
                        onAppearanceChange(appearance.copy(accent = it))
                    }
                }
            }
            Spacer(Modifier.height(MaterialTheme.spacing.s))
        }

        SectionCard(stringResource(R.string.appearance_layout)) {
            Spacer(Modifier.height(MaterialTheme.spacing.s))
            ChipFlow {
                FocusChip(stringResource(R.string.layout_comfortable), !appearance.compact) {
                    onAppearanceChange(appearance.copy(compact = false))
                }
                FocusChip(stringResource(R.string.layout_compact), appearance.compact) {
                    onAppearanceChange(appearance.copy(compact = true))
                }
            }
            Spacer(Modifier.height(MaterialTheme.spacing.s))
        }
    }
}
