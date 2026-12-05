package com.simaigateway.companion.dialer

import android.util.Base64
import android.util.Xml
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

@Composable
internal fun SvgFilePreview(source: String) {
    val background = LocalDialerColors.current.bg
    val encoded = remember(source) { Base64.encodeToString(source.toByteArray(Charsets.UTF_8), Base64.NO_WRAP) }
    val aspectRatio = remember(source) { svgAspectRatio(source) }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val width = minOf(maxWidth, 460.dp * aspectRatio)
        val height = width / aspectRatio
        AndroidView(
            modifier = Modifier.size(width, height).clip(RoundedCornerShape(12.dp)).background(background),
            factory = { context ->
                WebView(context).apply {
                    setBackgroundColor(background.toArgb())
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
                view.setBackgroundColor(background.toArgb())
                if (view.tag != encoded) {
                    view.tag = encoded
                    view.loadDataWithBaseURL(
                        null,
                        """
                        <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'">
                        <style>
                        html,body { margin:0; overflow:hidden; }
                        img { display:block; width:100%; height:auto; aspect-ratio:$aspectRatio; object-fit:contain; }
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
}

private val svgLength = Regex("""([0-9]+(?:\.[0-9]*)?|\.[0-9]+)(px)?""")
private val viewBoxSeparator = Regex("""[\s,]+""")

private fun svgAspectRatio(source: String): Float {
    val ratio = runCatching {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setInput(StringReader(source))
        }
        if (parser.nextTag() != XmlPullParser.START_TAG || parser.name.substringAfter(':') != "svg") {
            return@runCatching null
        }
        fun dimension(name: String): Float? = parser.getAttributeValue(null, name)?.trim()
            ?.let(svgLength::matchEntire)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }

        val width = dimension("width")
        val height = dimension("height")
        if (width != null && height != null) return@runCatching width / height

        val viewBox = parser.getAttributeValue(null, "viewBox")?.trim()?.split(viewBoxSeparator)
        val viewWidth = viewBox?.takeIf { it.size == 4 }?.get(2)?.toFloatOrNull()
        val viewHeight = viewBox?.takeIf { it.size == 4 }?.get(3)?.toFloatOrNull()
        if (viewWidth != null && viewWidth > 0f && viewHeight != null && viewHeight > 0f) {
            viewWidth / viewHeight
        } else null
    }.getOrNull()
    return ratio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.1f, 10f) ?: (4f / 3f)
}
