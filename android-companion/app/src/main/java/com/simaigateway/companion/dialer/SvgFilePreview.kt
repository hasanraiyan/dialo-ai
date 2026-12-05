package com.simaigateway.companion.dialer

import android.graphics.Color
import android.util.Base64
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

@Composable
internal fun SvgFilePreview(source: String) {
    val colors = LocalDialerColors.current
    val encoded = remember(source) { Base64.encodeToString(source.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) }
    AndroidView(
        modifier = Modifier.fillMaxWidth().height(340.dp).clip(RoundedCornerShape(12.dp)).background(colors.card),
        factory = { context ->
            WebView(context).apply {
                setBackgroundColor(Color.TRANSPARENT)
                settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    javaScriptEnabled = false
                }
                isHorizontalScrollBarEnabled = false
                isVerticalScrollBarEnabled = false
            }
        },
        onRelease = { it.destroy() },
        update = { view ->
            if (view.tag != encoded) {
                view.tag = encoded
                view.loadDataWithBaseURL(
                    null,
                    """
                    <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
                    <style>
                    html,body { margin:0; height:100%; }
                    body { display:grid; place-items:center; }
                    img { box-sizing:border-box; width:100%; height:100%; padding:12px; object-fit:contain; }
                    </style>
                    <img src="data:image/svg+xml;base64,$encoded" alt="SVG preview unavailable">
                    """.trimIndent(),
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        },
    )
}
