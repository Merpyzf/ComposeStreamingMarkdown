package com.zhijian.composestreamingmarkdown

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.zhijian.composestreamingmarkdown.sample.SampleApp
import com.zhijian.composestreamingmarkdown.sample.SampleReplaySpeed
import com.zhijian.composestreamingmarkdown.ui.theme.ComposeStreamingMarkdownTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initialDemoId = intent.getStringExtra(SAMPLE_DEMO_ID_EXTRA)
        val shouldAutoPlay = intent.getBooleanExtra(SAMPLE_AUTOPLAY_EXTRA, initialDemoId != null)
        val initialReplaySpeed = SampleReplaySpeed.fromExternalValue(
            intent.getStringExtra(SAMPLE_PLAYBACK_SPEED_EXTRA),
        )
        setContent {
            ComposeStreamingMarkdownTheme {
                SampleApp(
                    initialDemoId = initialDemoId,
                    autoPlayInitialDemo = shouldAutoPlay,
                    initialReplaySpeed = initialReplaySpeed,
                )
            }
        }
    }

    companion object {
        const val SAMPLE_DEMO_ID_EXTRA = "sample_demo_id"
        const val SAMPLE_AUTOPLAY_EXTRA = "sample_autoplay"
        const val SAMPLE_PLAYBACK_SPEED_EXTRA = "sample_playback_speed"
    }
}
