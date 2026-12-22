package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R

@Composable
fun JustinBrandTitle() {
    val dark = LocalGlassDark.current
    val textColor = MaterialTheme.colorScheme.onSurface
    val vpnColor = if (dark) Color(0xFF52D6CE) else Color(0xFF217E91)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.justin_brand_mark), contentDescription = null, modifier = Modifier.size(34.dp))
        Spacer(Modifier.width(6.dp))
        Text(buildAnnotatedString {
            withStyle(SpanStyle(color = textColor)) { append("Justin") }
            withStyle(SpanStyle(color = vpnColor)) { append("VPN") }
        }, fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.ExtraBold, fontSize = 24.sp, letterSpacing = (-0.6).sp)
    }
}
