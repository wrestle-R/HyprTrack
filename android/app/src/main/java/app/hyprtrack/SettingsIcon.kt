package app.hyprtrack

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

// A single 24-unit grid keeps the weight, corner joins and optical margins consistent.
internal enum class SettingsIcon(private val path: String, mirror: Boolean = false) {
    Devices("M10 16H4Q2 16 2 14V6Q2 4 4 4H17Q19 4 19 6V7 M9 16V20 M6 20H11 " +
        "M15 9H20Q22 9 22 11V19Q22 21 20 21H15Q13 21 13 19V11Q13 9 15 9Z M17 18H18"),
    Connection("M2 8Q12 -0.5 22 8 M5.5 12Q12 6.5 18.5 12 M9 16Q12 13.5 15 16 M12 20H12.01"),
    Appearance("M16.5 12A4.5 4.5 0 1 1 7.5 12A4.5 4.5 0 1 1 16.5 12Z " +
        "M12 2V4 M12 20V22 M2 12H4 M20 12H22 M5 5L6.4 6.4 M17.6 17.6L19 19 M5 19L6.4 17.6 M17.6 6.4L19 5"),
    Widgets("M5 3H8Q10 3 10 5V10Q10 12 8 12H5Q3 12 3 10V5Q3 3 5 3Z " +
        "M16 3H19Q21 3 21 5V6Q21 8 19 8H16Q14 8 14 6V5Q14 3 16 3Z " +
        "M5 16H8Q10 16 10 18V19Q10 21 8 21H5Q3 21 3 19V18Q3 16 5 16Z " +
        "M16 12H19Q21 12 21 14V19Q21 21 19 21H16Q14 21 14 19V14Q14 12 16 12Z"),
    Tracking("M2 12H6L9.5 3L14.5 21L18 12H22"),
    Permissions("M12 2Q16 4.5 20 5V11Q20 18 12 22Q4 18 4 11V5Q8 4.5 12 2Z M8.5 11.5L11 14L15.8 9.2"),
    Focus("M20 13.5A8 8 0 1 1 4 13.5A8 8 0 1 1 20 13.5Z M10 2H14 M12 13.5L15 10 M18 8L20 6"),
    Notifications("M12 2V4 M6 10C6 6.5 8.5 4 12 4S18 6.5 18 10C18 13.4 19 14.8 20 16.3" +
        "Q21 18 19 18H5Q3 18 4 16.3C5 14.8 6 13.4 6 10Z M10 20.5Q12 23 14 20.5"),
    Exclusions("M3 3L21 21 M10 5.3Q17.5 4 22 12Q21 14 19.5 15.5 M6.5 6.5Q3.8 8.5 2 12" +
        "Q7.5 22 17.5 17.5 M10 10A2.83 2.83 0 0 0 14 14"),
    Storage("M4 6C4 1.5 20 1.5 20 6S4 10.5 4 6V18C4 22.5 20 22.5 20 18V6 M4 12C4 16.5 20 16.5 20 12"),
    Privacy("M7 10V7A5 5 0 0 1 17 7V10 M6 10H18Q20 10 20 12V19Q20 21 18 21H6Q4 21 4 19V12Q4 10 6 10Z M12 14V17"),
    Transfer("M7 20V4 M3 8L7 4L11 8 M17 4V20 M13 16L17 20L21 16"),
    Help("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12Z M9.5 9C10 5.4 16 6.6 14.5 10.2" +
        "C14 11.5 12 11.5 12 13.5 M12 17V17.01"),
    About("M21.5 12A9.5 9.5 0 1 1 2.5 12A9.5 9.5 0 1 1 21.5 12Z M12 7.5V7.51 M12 11V16.5"),
    Counts("M4 20V12 M10 20V4 M16 20V9 M22 20V15"),
    Background("M21 4V10H15 M3 20V14H9 M21 10A9.2 9.2 0 0 0 4 8 M3 14A9.2 9.2 0 0 0 20 16"),
    Battery("M4 6H17Q19 6 19 8V16Q19 18 17 18H4Q2 18 2 16V8Q2 6 4 6Z M22 10V14 M6 10V14 M10 10V14"),
    Camera("M4 7H7L9 4H15L17 7H20Q22 7 22 9V18Q22 20 20 20H4Q2 20 2 18V9Q2 7 4 7Z " +
        "M15.5 13A3.5 3.5 0 1 1 8.5 13A3.5 3.5 0 1 1 15.5 13Z"),
    Categories("M3 4H11L21 14L14 21L3 10Z M7 7.5H7.01"),
    Limits("M5 3H19 M5 21H19 M7 3V7Q7 9 12 12Q17 15 17 17V21 M17 3V7Q17 9 12 12Q7 15 7 17V21"),
    Releases("M12 3V15 M7 10L12 15L17 10 M4 15V19Q4 21 6 21H18Q20 21 20 19V15"),
    Code("M7 7L2 12L7 17 M17 7L22 12L17 17 M14 4L10 20"),
    Delete("M3 6H21 M9 6V3H15V6 M5 6L6 19Q6 21 8 21H16Q18 21 18 19L19 6 M10 10V17 M14 10V17"),
    Reset("M3 4V10H9 M3 10A9 9 0 1 1 4.5 17"),
    External("M6 18L18 6 M7 6H18V17"),
    Next("M9 6L15 12L9 18", mirror = true);

    val vector by lazy {
        ImageVector.Builder("Settings$name", 24.dp, 24.dp, 24f, 24f, autoMirror = mirror)
            .addPath(
                pathData = PathParser().parsePathString(path).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round
            ).build()
    }
}
