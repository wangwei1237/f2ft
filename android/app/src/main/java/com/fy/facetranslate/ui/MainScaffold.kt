package com.fy.facetranslate.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fy.facetranslate.R

enum class MainTab(val label: String, val iconRes: Int) {
    TRANSLATE("翻译", R.drawable.ic_translate),
    CALL("打电话", R.drawable.ic_call),
    SETTINGS("设置", R.drawable.ic_settings),
}

/**
 * Top-level shell with a modern 3-tab bottom navigation bar (翻译 / 打电话 / 设置).
 * Active full-screen experiences (face-to-face session and AI Call) render outside this scaffold.
 */
@Composable
fun MainScaffold(
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    content: @Composable () -> Unit,
) {
    Scaffold(
        containerColor = Palette.Background,
        bottomBar = {
            Column(Modifier.fillMaxWidth().background(Palette.Card).navigationBarsPadding()) {
                HorizontalDivider(color = Palette.Line, thickness = 0.8.dp)
                NavigationBar(
                    containerColor = Palette.Card,
                    tonalElevation = 0.dp,
                ) {
                    MainTab.entries.forEach { tab ->
                        val selected = tab == selectedTab
                        val activeColor = if (tab == MainTab.CALL) Palette.AccentCall else Palette.Primary
                        val indicatorColor = if (tab == MainTab.CALL) Palette.AccentCallSoft else Palette.PrimarySoft
                        NavigationBarItem(
                            selected = selected,
                            onClick = { onSelectTab(tab) },
                            icon = {
                                Icon(
                                    painter = painterResource(tab.iconRes),
                                    contentDescription = tab.label,
                                    modifier = Modifier.size(24.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = tab.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = activeColor,
                                selectedTextColor = activeColor,
                                indicatorColor = indicatorColor,
                                unselectedIconColor = Palette.Muted,
                                unselectedTextColor = Palette.Muted,
                            ),
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            content()
        }
    }
}
