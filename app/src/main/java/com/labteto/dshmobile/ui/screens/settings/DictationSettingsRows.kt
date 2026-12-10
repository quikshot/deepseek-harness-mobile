package com.labteto.dshmobile.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.DictationEngine
import com.labteto.dshmobile.ui.components.DsMenu
import com.labteto.dshmobile.ui.components.DsSegment
import com.labteto.dshmobile.ui.components.DsSegmented
import com.labteto.dshmobile.ui.components.MenuItem
import com.labteto.dshmobile.ui.components.ToggleRow
import com.labteto.dshmobile.ui.screens.main.DictationChoices
import com.labteto.dshmobile.ui.screens.main.dictationLanguageLabel
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSizes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import com.labteto.dshmobile.ui.voice.isKnownDictationChoice
import com.labteto.dshmobile.ui.voice.speechRecognitionAvailable

/**
 * The dictation switch, which recogniser it uses, and its language, in Settings, Chat.
 *
 * On a phone with no speech recognition service the switch is off and cannot be turned on, and the
 * line under it says why: the microphone is not in the message box, and nothing here would bring
 * it. Many phones without Google's services are like that — unless the harness has a speech Remote,
 * which is the other way to have a microphone at all, and the only way to have one that transcribes
 * in a language the phone's service has no model for.
 *
 * @param harnessSpeech whether the connected harness can transcribe (`speech/catalog` answered with a
 *   recognizer). Only then is there a choice to make; otherwise the microphone is the phone's, exactly
 *   as it was before this row existed.
 */
@Composable
internal fun DictationSettingsRows(
    settings: AppSettings,
    harnessSpeech: Boolean,
    onSet: ((AppSettings) -> AppSettings) -> Unit,
) {
    val context = LocalContext.current
    val colors = DsTheme.colors
    val phoneSpeech = remember(context) { speechRecognitionAvailable(context) }
    val available = phoneSpeech || harnessSpeech
    val engine = DictationEngine.normalize(settings.dictationEngine)
    // A harness that stopped having one reads as the phone again, and the row under the switch says
    // who is really doing the listening rather than what the setting once asked for.
    val usingHarness = harnessSpeech && engine == DictationEngine.HARNESS
    ToggleRow(
        label = stringResource(R.string.voice_setting_title),
        checked = available && settings.dictationEnabled,
        hint = stringResource(when {
            !available -> R.string.voice_unavailable_hint
            usingHarness -> R.string.voice_setting_hint_harness
            else -> R.string.voice_setting_hint
        }),
        enabled = available,
        onChange = { onSet { it.copy(dictationEnabled = !it.dictationEnabled) } },
    )
    if (available && settings.dictationEnabled) {
        if (harnessSpeech) {
            Text(
                stringResource(R.string.voice_engine_title),
                style = DsType.label12,
                color = colors.labelTertiary,
                modifier = Modifier.padding(top = DsSpacing.small),
            )
            DsSegmented(
                segments = listOf(
                    DsSegment(DictationEngine.DEVICE, stringResource(R.string.voice_engine_phone)),
                    DsSegment(DictationEngine.HARNESS, stringResource(R.string.voice_engine_harness)),
                ),
                selectedKey = engine,
                onSelect = { mode ->
                    // The note says where the recording goes, so switching sides has to show it again.
                    onSet { it.copy(dictationEngine = mode, dictationNoticeSeen = false) }
                },
                stretch = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(
                    if (usingHarness) R.string.voice_engine_harness_hint else R.string.voice_engine_phone_hint,
                ),
                style = DsType.caption11,
                color = colors.labelTertiary,
            )
        }
        DictationLanguageRow(
            settings.dictationLanguage.takeIf { isKnownDictationChoice(it) },
            harness = usingHarness,
        ) { choice ->
            onSet { it.copy(dictationLanguage = choice) }
        }
    }
}

/** The same dropdown as the app's own language row, for the language dictation listens for. */
@Composable
private fun DictationLanguageRow(current: String?, harness: Boolean, onSelect: (String?) -> Unit) {
    val colors = DsTheme.colors
    val labels = DictationChoices.associateWith { dictationLanguageLabel(it, harness) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = DsSpacing.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
    ) {
        Text(
            stringResource(R.string.voice_language_title),
            style = DsType.std14,
            color = colors.labelSecondary,
            modifier = Modifier.weight(1f),
        )
        DsMenu(
            anchorShape = DsShapes.control,
            anchor = {
                Row(
                    modifier = Modifier
                        .height(DsSizes.buttonCompact)
                        .widthIn(max = 200.dp)
                        .clip(DsShapes.control)
                        .background(colors.bgLayer2)
                        .border(1.dp, colors.borderL2, DsShapes.control)
                        .padding(horizontal = DsSpacing.medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
                ) {
                    Text(
                        labels[current].orEmpty(),
                        style = DsType.small13,
                        color = colors.labelPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = null,
                        tint = colors.labelSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            },
            items = DictationChoices.map { choice ->
                MenuItem(
                    text = labels[choice].orEmpty(),
                    icon = Icons.Filled.Check.takeIf { choice == current },
                ) { onSelect(choice) }
            },
        )
    }
}
