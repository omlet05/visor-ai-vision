package com.visorapps.aivision.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * High-contrast OLED dark palette engineered for WCAG 2.2 AA / AAA blind & low-vision accessibility.
 * Pure #000000 background, #141416 cards, >= 7.4:1 foreground/accent contrast ratios.
 */
object AiVisionColors {
    val Background = Color(0xFF000000)
    val Card = Color(0xFF141416)
    val CardElevated = Color(0xFF1F1F24)
    val Border = Color(0xFF565664)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFD4D4DC)
    val TextFaint = Color(0xFF9E9EAC)

    // High-contrast accents paired with pure black (#000000) foregrounds (>= 7.4:1 contrast).
    val AccentGold = Color(0xFFFFD60A)      // 14.5:1 on #000000
    val AccentCyan = Color(0xFF4CC9F0)      // 11.4:1 on #000000
    val AccentGreen = Color(0xFF4ADE80)     // 11.9:1 on #000000
    val AccentWarn = Color(0xFFFFB45C)      // 11.2:1 on #000000
    val AccentDanger = Color(0xFFFF6B6B)    //  7.4:1 on #000000
    val OnAccent = Color(0xFF000000)
}

private val AiVisionDarkColorScheme = darkColorScheme(
    primary = AiVisionColors.AccentCyan,
    onPrimary = AiVisionColors.OnAccent,
    primaryContainer = Color(0xFF113548),
    onPrimaryContainer = AiVisionColors.AccentCyan,
    secondary = AiVisionColors.AccentGold,
    onSecondary = AiVisionColors.OnAccent,
    secondaryContainer = Color(0xFF3A3104),
    onSecondaryContainer = AiVisionColors.AccentGold,
    tertiary = AiVisionColors.AccentGreen,
    onTertiary = AiVisionColors.OnAccent,
    background = AiVisionColors.Background,
    onBackground = AiVisionColors.TextPrimary,
    surface = AiVisionColors.Card,
    onSurface = AiVisionColors.TextPrimary,
    surfaceVariant = AiVisionColors.CardElevated,
    onSurfaceVariant = AiVisionColors.TextSecondary,
    surfaceContainer = AiVisionColors.Card,
    surfaceContainerLow = AiVisionColors.Card,
    surfaceContainerHigh = AiVisionColors.CardElevated,
    surfaceContainerHighest = AiVisionColors.CardElevated,
    outline = AiVisionColors.Border,
    outlineVariant = AiVisionColors.Border,
    error = AiVisionColors.AccentDanger,
    onError = AiVisionColors.OnAccent,
)

private val AiVisionTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 26.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
    ),
    headlineMedium = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelLarge = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
    ),
)

@Composable
fun AiVisionTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AiVisionDarkColorScheme,
        typography = AiVisionTypography,
        content = content,
    )
}

@Composable
fun highContrastFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = AiVisionColors.TextPrimary,
    unfocusedTextColor = AiVisionColors.TextPrimary,
    focusedBorderColor = AiVisionColors.AccentCyan,
    unfocusedBorderColor = AiVisionColors.Border,
    focusedLabelColor = AiVisionColors.AccentCyan,
    unfocusedLabelColor = AiVisionColors.TextSecondary,
    cursorColor = AiVisionColors.AccentGold,
)

@Composable
fun SectionHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = AiVisionColors.TextPrimary,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .padding(top = 6.dp, bottom = 2.dp)
            .semantics { heading() },
    )
}

@Composable
fun AccessibleCard(
    modifier: Modifier = Modifier,
    borderColor: Color = AiVisionColors.Border,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = AiVisionColors.Card,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    AccessibleCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = AiVisionColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            if (trailing != null) {
                Spacer(Modifier.width(8.dp))
                trailing()
            }
        }
        content()
    }
}

@Composable
fun StatusPill(
    label: String,
    dotColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(AiVisionColors.CardElevated)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Text(
            text = label,
            color = AiVisionColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun MiniTag(
    label: String,
    modifier: Modifier = Modifier,
    accent: Color = AiVisionColors.TextSecondary,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.16f))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Giant >= 76dp full-width primary action button engineered for blind / low-vision / TalkBack use.
 */
@Composable
fun GiantActionButton(
    title: String,
    subtitle: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    stateDescriptionText: String? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(20.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = AiVisionColors.CardElevated,
            disabledContentColor = AiVisionColors.TextSecondary,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .semantics {
                if (stateDescriptionText != null) {
                    stateDescription = stateDescriptionText
                }
            },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(30.dp),
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 19.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = subtitle,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
fun AccessibleSwitchRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = AiVisionColors.TextPrimary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = AiVisionColors.TextSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = AiVisionColors.OnAccent,
                checkedTrackColor = AiVisionColors.AccentGold,
                uncheckedThumbColor = AiVisionColors.TextPrimary,
                uncheckedTrackColor = AiVisionColors.CardElevated,
                uncheckedBorderColor = AiVisionColors.Border,
            ),
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
fun AccessibleRadioOption(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (selected) AiVisionColors.CardElevated else AiVisionColors.Background,
        border = BorderStroke(
            width = if (selected) 2.dp else 1.dp,
            color = if (selected) AiVisionColors.AccentCyan else AiVisionColors.Border,
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = AiVisionColors.AccentCyan,
                    unselectedColor = AiVisionColors.TextSecondary,
                ),
                modifier = Modifier.clearAndSetSemantics {},
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = AiVisionColors.TextPrimary,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AiVisionColors.TextSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> ChoiceChipRow(
    label: String,
    options: List<T>,
    selected: T,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
            color = AiVisionColors.TextPrimary,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                FilterChip(
                    selected = isSelected,
                    onClick = { onSelect(option) },
                    label = {
                        Text(
                            text = optionLabel(option),
                            fontSize = 14.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        )
                    },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = AiVisionColors.Background,
                        labelColor = AiVisionColors.TextPrimary,
                        selectedContainerColor = AiVisionColors.AccentCyan,
                        selectedLabelColor = AiVisionColors.OnAccent,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = AiVisionColors.Border,
                        selectedBorderColor = AiVisionColors.AccentCyan,
                    ),
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}
