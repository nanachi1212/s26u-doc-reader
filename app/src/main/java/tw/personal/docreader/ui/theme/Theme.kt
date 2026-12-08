package tw.personal.docreader.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F4E5F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD0ECF5),
    onPrimaryContainer = Color(0xFF072530),
    secondary = Color(0xFF476470),
    onSecondary = Color.White,
    error = Color(0xFFB3261E),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FD0E6),
    onPrimary = Color(0xFF03303E),
    primaryContainer = Color(0xFF1F4E5F),
    onPrimaryContainer = Color(0xFFD0ECF5),
    secondary = Color(0xFFA9C6D2),
    onSecondary = Color(0xFF1A333D),
    error = Color(0xFFF2B8B5),
)

@Composable
fun DocReaderTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) DarkColors else LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
