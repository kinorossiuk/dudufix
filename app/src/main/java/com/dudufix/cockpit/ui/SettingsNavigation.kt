package com.dudufix.cockpit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens

internal enum class SettingsCategory(val label: String, val icon: ImageVector) {
    PIP("PIP·실행", CockpitVectors.SplitPane),
    OBD("OBD", CockpitVectors.ObdConnector),
    DISPLAY("화면·날씨", CockpitVectors.Display),
    VOICE("음성", CockpitVectors.Microphone),
    DEVICE("앱·권한", CockpitVectors.Shield),
    TEST("진단 TC", CockpitVectors.Shield);

    companion object {
        val visible: List<SettingsCategory>
            get() = entries.filter { it != TEST || BuildConfig.PIP_DIAGNOSTICS }
    }
}

@Composable
internal fun SettingsActionIcon(icon: ImageVector) {
    val tokens = LocalDsTokens.current
    Icon(icon, contentDescription = null, modifier = Modifier.size(tokens.iconMd))
    Spacer(Modifier.width(tokens.space2))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsNavigation(
    category: SettingsCategory,
    isWide: Boolean,
    onCategoryChanged: (SettingsCategory) -> Unit,
    onClose: () -> Unit,
    content: @Composable () -> Unit
) {
    val tokens = LocalDsTokens.current
    val sectionState = rememberSaveableStateHolder()
    val currentCategoryState = rememberUpdatedState(category)
    val currentContentState = rememberUpdatedState(content)
    val section = remember {
        movableContentOf<Modifier> { modifier ->
            sectionState.SaveableStateProvider(currentCategoryState.value.name) {
                Column(
                    modifier = modifier.verticalScroll(rememberScrollState()).padding(bottom = tokens.space4),
                    verticalArrangement = Arrangement.spacedBy(tokens.space3)
                ) {
                    currentContentState.value()
                }
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.surfacePage)
            .padding(horizontal = if (isWide) tokens.space5 else tokens.space3, vertical = tokens.space2),
        verticalArrangement = Arrangement.spacedBy(tokens.space3)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(tokens.space3)
        ) {
            Text("설정", Modifier.weight(1f), color = tokens.textPrimary, style = MaterialTheme.typography.headlineMedium)
            Button(onClick = onClose, modifier = Modifier.heightIn(min = tokens.controlLg)) {
                Text("주행으로 돌아가기")
            }
        }
        if (isWide) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(tokens.space4)
            ) {
                Column(
                    modifier = Modifier.width(tokens.settingsNavWidth).selectableGroup().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(tokens.space2)
                ) {
                    for (item in SettingsCategory.visible) {
                        SettingsCategoryButton(item, item == category, Modifier.fillMaxWidth(), compact = false) {
                            onCategoryChanged(item)
                        }
                    }
                }
                section(Modifier.weight(1f))
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                maxItemsInEachRow = 3,
                horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                verticalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                for (item in SettingsCategory.visible) {
                    SettingsCategoryButton(item, item == category, Modifier.weight(1f), compact = true) {
                        onCategoryChanged(item)
                    }
                }
            }
            section(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun SettingsCategoryButton(
    category: SettingsCategory,
    isSelected: Boolean,
    modifier: Modifier,
    compact: Boolean,
    onClick: () -> Unit
) {
    val tokens = LocalDsTokens.current
    val content: @Composable () -> Unit = {
        Icon(category.icon, contentDescription = null, modifier = Modifier.size(tokens.iconMd), tint = tokens.textPrimary)
        Text(category.label, style = MaterialTheme.typography.titleSmall, color = tokens.textPrimary)
    }
    Surface(
        modifier = modifier.selectable(selected = isSelected, role = Role.Tab, onClick = onClick),
        shape = RoundedCornerShape(tokens.radiusCard),
        color = if (isSelected) tokens.selectedBg else tokens.surfaceCard,
        border = BorderStroke(
            if (isSelected) tokens.borderMedium else tokens.borderThin,
            if (isSelected) tokens.selectedBorder else tokens.borderDefault
        )
    ) {
        val contentModifier = Modifier.fillMaxWidth().heightIn(min = tokens.controlLg).padding(tokens.space2)
        if (compact) {
            Column(
                modifier = contentModifier,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(tokens.space1, Alignment.CenterVertically)
            ) { content() }
        } else {
            Row(
                modifier = contentModifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(tokens.space2)
            ) { content() }
        }
    }
}
