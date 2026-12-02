package com.signet.client.ui

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

object AppColors {
    val text:Color @Composable get()=MaterialTheme.colorScheme.onSurface
    val muted:Color @Composable get()=MaterialTheme.colorScheme.onSurfaceVariant
    val surface:Color @Composable get()=MaterialTheme.colorScheme.surface
    val accent:Color @Composable get()=MaterialTheme.colorScheme.primary
    val border:Color @Composable get()=MaterialTheme.colorScheme.outlineVariant
    val tint:Color @Composable get()=MaterialTheme.colorScheme.primaryContainer
    val dark:Boolean @Composable get()=MaterialTheme.colorScheme.background==Color(0xFF101318)
    val success:Color @Composable get()=if(dark)Color(0xFF83B59B)else Color(0xFF376D52)
    val warning:Color @Composable get()=if(dark)Color(0xFFD4B17B)else Color(0xFF805C30)
}

@Composable fun SignetTheme(mode:String,content:@Composable ()->Unit){
    val dark=when(mode){"light"->false;"system"->isSystemInDarkTheme();else->true}
    val scheme=if(dark)darkColorScheme(primary=Color(0xFF92ACC8),onPrimary=Color(0xFF172331),secondary=Color(0xFF9DABB9),background=Color(0xFF101318),surface=Color(0xFF1B2028),onSurface=Color(0xFFE7EAF0),onSurfaceVariant=Color(0xFFABB2BE),primaryContainer=Color(0xFF283441),onPrimaryContainer=Color(0xFFDCE5EF),outlineVariant=Color(0xFF343E49),error=Color(0xFFE49A9D))
    else lightColorScheme(primary=Color(0xFF435F7D),onPrimary=Color.White,secondary=Color(0xFF536673),background=Color(0xFFF3F5F7),surface=Color(0xFFFCFCFD),onSurface=Color(0xFF152236),onSurfaceVariant=Color(0xFF485B73),primaryContainer=Color(0xFFE0E7EF),onPrimaryContainer=Color(0xFF293F55),outlineVariant=Color(0xFFC1CAD4),error=Color(0xFFB3213C))
    val activity=LocalActivity.current as? ComponentActivity
    DisposableEffect(activity,dark){
        val style=if(dark)SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)else SystemBarStyle.light(scheme.background.toArgb(),scheme.background.toArgb())
        activity?.enableEdgeToEdge(statusBarStyle=style,navigationBarStyle=style)
        onDispose{}
    }
    MaterialTheme(colorScheme=scheme,content=content)
}
