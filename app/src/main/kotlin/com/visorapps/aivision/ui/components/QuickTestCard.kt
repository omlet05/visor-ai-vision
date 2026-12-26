package com.visorapps.aivision.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.visorapps.aivision.R
import com.visorapps.aivision.ui.QuickTestState
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.SectionCard
import com.visorapps.aivision.ui.theme.highContrastFieldColors

@Composable
fun QuickTestCard(
    testState: QuickTestState,
    onRunPrompt: (String) -> Unit,
    onCancelPrompt: () -> Unit,
) {
    val defaultPrompt = stringResource(R.string.test_default_prompt)
    var prompt by rememberSaveable { mutableStateOf(defaultPrompt) }

    SectionCard(title = stringResource(R.string.test_card_title)) {
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            label = { Text(stringResource(R.string.test_prompt_hint)) },
            minLines = 2,
            maxLines = 4,
            colors = highContrastFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )

        if (testState.running) {
            Button(
                onClick = onCancelPrompt,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AiVisionColors.AccentDanger,
                    contentColor = AiVisionColors.OnAccent,
                ),
            ) {
                Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.test_btn_cancel), fontWeight = FontWeight.Bold)
            }
        } else {
            Button(
                onClick = { onRunPrompt(prompt) },
                enabled = prompt.isNotBlank(),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AiVisionColors.AccentGold,
                    contentColor = AiVisionColors.OnAccent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.test_btn_send), fontWeight = FontWeight.Bold)
            }
        }

        if (testState.running && testState.output.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(
                    color = AiVisionColors.AccentCyan,
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
                Text(
                    text = stringResource(R.string.test_running),
                    color = AiVisionColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        }

        if (testState.output.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AiVisionColors.Background)
                    .padding(12.dp),
            ) {
                Text(
                    text = testState.output,
                    color = AiVisionColors.TextPrimary,
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
        }

        testState.error?.let { err ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AiVisionColors.AccentDanger.copy(alpha = 0.16f))
                    .padding(12.dp),
            ) {
                Text(
                    text = err,
                    color = AiVisionColors.AccentDanger,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.semantics {
                        liveRegion = LiveRegionMode.Polite
                    },
                )
            }
        }
    }
}
