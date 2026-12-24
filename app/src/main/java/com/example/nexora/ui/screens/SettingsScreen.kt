package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.prefs.AccentPreset
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.prefs.ThemeMode
import com.example.nexora.ui.components.GlassCard
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    container: NexoraAppContainer,
    prefs: AppPreferences,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var bName by remember(prefs.businessName) { mutableStateOf(prefs.businessName) }
    var bDesc by remember(prefs.businessDescription) { mutableStateOf(prefs.businessDescription) }
    var bPhone by remember(prefs.businessPhone) { mutableStateOf(prefs.businessPhone) }
    var bAddress by remember(prefs.businessAddress) { mutableStateOf(prefs.businessAddress) }
    var bFooter by remember(prefs.receiptFooter) { mutableStateOf(prefs.receiptFooter) }
    var taxRateText by remember(prefs.taxRateBps) { mutableStateOf((prefs.taxRateBps / 100L).toString()) }
    val savedMsg = stringResource(R.string.settings_saved)

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)
    ) {
        // Language
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = prefs.languageTag == "my",
                        onClick = { scope.launch { container.preferences.setLanguage("my") } },
                        label = { Text(stringResource(R.string.settings_lang_my)) },
                        modifier = Modifier.testTag("settings_lang_my")
                    )
                    FilterChip(
                        selected = prefs.languageTag == "en",
                        onClick = { scope.launch { container.preferences.setLanguage("en") } },
                        label = { Text(stringResource(R.string.settings_lang_en)) },
                        modifier = Modifier.testTag("settings_lang_en")
                    )
                }
            }
        }

        // Theme & Accent Presets
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilterChip(
                        selected = prefs.themeMode == ThemeMode.SYSTEM,
                        onClick = { scope.launch { container.preferences.setThemeMode(ThemeMode.SYSTEM) } },
                        label = { Text(stringResource(R.string.settings_theme_system)) }
                    )
                    FilterChip(
                        selected = prefs.themeMode == ThemeMode.LIGHT,
                        onClick = { scope.launch { container.preferences.setThemeMode(ThemeMode.LIGHT) } },
                        label = { Text(stringResource(R.string.settings_theme_light)) },
                        modifier = Modifier.testTag("theme_light_chip")
                    )
                    FilterChip(
                        selected = prefs.themeMode == ThemeMode.DARK,
                        onClick = { scope.launch { container.preferences.setThemeMode(ThemeMode.DARK) } },
                        label = { Text(stringResource(R.string.settings_theme_dark)) },
                        modifier = Modifier.testTag("theme_dark_chip")
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.settings_accent_color), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        AccentPreset.GOLD to R.string.accent_gold,
                        AccentPreset.SAPPHIRE to R.string.accent_sapphire,
                        AccentPreset.EMERALD to R.string.accent_emerald,
                        AccentPreset.COPPER to R.string.accent_copper,
                        AccentPreset.GRAPHITE to R.string.accent_graphite
                    ).forEach { (preset, labelRes) ->
                        FilterChip(
                            selected = prefs.accentPreset == preset,
                            onClick = { scope.launch { container.preferences.setAccentPreset(preset) } },
                            label = { Text(stringResource(labelRes)) }
                        )
                    }
                }
            }
        }

        // Sound notifications
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.settings_sound), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                        Text(stringResource(R.string.settings_sound_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = prefs.soundEnabled,
                        onCheckedChange = { scope.launch { container.preferences.setSoundEnabled(it) } }
                    )
                }
            }
        }

        // Tax settings
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.settings_tax), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_tax_enabled), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = prefs.taxEnabled,
                        onCheckedChange = {
                            scope.launch { container.preferences.updateTaxSettings(it, prefs.taxRateBps, prefs.taxInclusive) }
                        }
                    )
                }
                if (prefs.taxEnabled) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = taxRateText,
                        onValueChange = { taxRateText = it.filter { c -> c.isDigit() } },
                        label = { Text(stringResource(R.string.settings_tax_rate_percent)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.settings_tax_inclusive), style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = prefs.taxInclusive,
                            onCheckedChange = {
                                val bps = (taxRateText.toLongOrNull() ?: 0L).coerceIn(0L, 100L) * 100L
                                scope.launch { container.preferences.updateTaxSettings(true, bps, it) }
                            }
                        )
                    }
                    Button(
                        onClick = {
                            val bps = (taxRateText.toLongOrNull() ?: 0L).coerceIn(0L, 100L) * 100L
                            scope.launch {
                                container.preferences.updateTaxSettings(true, bps, prefs.taxInclusive)
                                onMessage(savedMsg)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.action_save)) }
                }
            }
        }

        // Business Profile
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Text(stringResource(R.string.settings_business), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = bName, onValueChange = { bName = it }, label = { Text(stringResource(R.string.settings_business_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = bDesc, onValueChange = { bDesc = it }, label = { Text(stringResource(R.string.settings_business_desc)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = bPhone, onValueChange = { bPhone = it }, label = { Text(stringResource(R.string.customer_phone)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = bAddress, onValueChange = { bAddress = it }, label = { Text(stringResource(R.string.customer_address)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = bFooter, onValueChange = { bFooter = it }, label = { Text(stringResource(R.string.settings_receipt_footer)) }, modifier = Modifier.fillMaxWidth())
                    Button(
                        onClick = {
                            scope.launch {
                                container.preferences.updateBusinessProfile(bName, bDesc, bPhone, bAddress, bFooter)
                                onMessage(savedMsg)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text(stringResource(R.string.action_save)) }
                }
            }
        }

        item {
            Text(
                text = stringResource(R.string.settings_offline_badge),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )
        }
    }
}
