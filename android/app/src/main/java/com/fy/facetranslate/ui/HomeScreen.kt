package com.fy.facetranslate.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fy.facetranslate.R
import com.fy.facetranslate.data.Language

@Composable
fun HomeScreen(
    owner: Language,
    needsApiKey: Boolean,
    onSwap: () -> Unit,
    onStart: (first: Language) -> Unit,
    onGoSettings: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Palette.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    "面对面翻译",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = Palette.Ink,
                )
                Text(
                    "把手机放在两人之间，自动轮流口译",
                    fontSize = 14.sp,
                    color = Palette.Muted,
                )
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Palette.PrimarySoft,
            ) {
                Text(
                    "Gemini Live",
                    color = Palette.Primary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }

        // API key warning banner if missing
        if (needsApiKey) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                color = Palette.WarnSoft,
                border = BorderStroke(1.dp, Palette.Warn.copy(alpha = 0.25f)),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "尚未配置 Gemini API Key，请先到设置页填写。",
                        color = Palette.Warn,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onGoSettings) {
                        Text("去配置", color = Palette.Warn, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Language pair card with floating swap button
        SectionCard {
            Box(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    LanguageRow(
                        tag = "我的语言",
                        tagBg = Palette.PrimarySoft,
                        tagColor = Palette.Primary,
                        language = owner,
                    )
                    HorizontalDivider(color = Palette.Line)
                    LanguageRow(
                        tag = "对方语言",
                        tagBg = Palette.GuestPanel,
                        tagColor = Color(0xFF2563EB),
                        language = owner.other(),
                    )
                }
                Surface(
                    onClick = onSwap,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .size(48.dp),
                    shape = CircleShape,
                    color = Palette.Card,
                    border = BorderStroke(1.dp, Palette.Line),
                    shadowElevation = 3.dp,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(R.drawable.ic_swap),
                            contentDescription = "交换语言",
                            tint = Palette.Primary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }

        // Primary & secondary actions
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(
                text = "开始对话 · 我先说（${owner.label}）",
                onClick = { onStart(owner) },
                modifier = Modifier.fillMaxWidth(),
            )
            SecondaryButton(
                text = "让对方先说 · ${owner.other().speakButton}",
                onClick = { onStart(owner.other()) },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(4.dp))
        Text(
            "语音和文字仅实时发送至 Google Gemini 处理。本应用不在手机上保存录音或对话记录，结束对话即清除。",
            color = Palette.Muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun LanguageRow(
    tag: String,
    tagBg: Color,
    tagColor: Color,
    language: Language,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Surface(shape = RoundedCornerShape(8.dp), color = tagBg) {
            Text(
                text = tag,
                color = tagColor,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        Text(
            text = language.label,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = Palette.Ink,
        )
    }
}
