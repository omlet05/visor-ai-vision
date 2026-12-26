package com.visorapps.aivision.service

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.kit.VoiceLaunch
import com.visorapps.aivision.AiVisionApp
import com.visorapps.aivision.R
import com.visorapps.aivision.ui.MainActivity
import com.visorapps.aivision.ui.theme.AiVisionColors
import com.visorapps.aivision.ui.theme.AiVisionTheme

/**
 * Unified cold-start voice entry activity invoked by Visor (`com.macedonga.visor.kit.action.VOICE`).
 * Immediately delegates BOTH Vision commands and Local AI voice queries to [AiVisionService].
 */
@SuppressLint("CustomSplashScreen")
class VoiceLaunchActivity : ComponentActivity() {

    private var spokenQuery by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        val stateHolder = (application as AiVisionApp).container.stateHolder
        dispatchVoiceIntent(intent)

        setContent {
            AiVisionTheme {
                val runtime by stateHolder.state.collectAsStateWithLifecycle()
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = AiVisionColors.Background,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeDrawingPadding()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.voice_launch_title),
                            style = MaterialTheme.typography.headlineMedium,
                            color = AiVisionColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (spokenQuery.isNotBlank()) {
                            Text(
                                text = "« $spokenQuery »",
                                fontSize = 18.sp,
                                color = AiVisionColors.AccentCyan,
                            )
                        }
                        runtime.lastAnnouncementBackend?.let { backend ->
                            Text(
                                text = stringResource(R.string.backend_answered_by, backend),
                                style = MaterialTheme.typography.labelLarge,
                                color = AiVisionColors.AccentGreen,
                            )
                        }
                        Text(
                            text = runtime.lastAnnouncement.ifBlank {
                                stringResource(R.string.voice_launch_processing)
                            },
                            fontSize = 20.sp,
                            lineHeight = 28.sp,
                            color = AiVisionColors.TextPrimary,
                            modifier = Modifier.semantics {
                                liveRegion = LiveRegionMode.Polite
                            },
                        )
                        Button(
                            onClick = {
                                startActivity(
                                    Intent(this@VoiceLaunchActivity, MainActivity::class.java)
                                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                                finish()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AiVisionColors.AccentGold,
                                contentColor = AiVisionColors.OnAccent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.voice_launch_open_app),
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchVoiceIntent(intent)
    }

    private fun dispatchVoiceIntent(intent: Intent?) {
        val request = VoiceLaunch.request(intent) ?: return
        spokenQuery = request.text
        val rawJson = intent?.getStringExtra(VoiceLaunch.EXTRA_REQUEST) ?: return
        AiVisionService.start(this, AiVisionService.ACTION_HANDLE_VOICE_REQUEST) { serviceIntent ->
            serviceIntent.putExtra(VoiceLaunch.EXTRA_REQUEST, rawJson)
        }
    }
}
