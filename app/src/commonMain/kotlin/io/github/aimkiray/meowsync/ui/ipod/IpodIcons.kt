package io.github.aimkiray.meowsync.ui.ipod

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import io.github.aimkiray.meowsync.ui.pixel.PixelIcons

/** Simple non-pixel LCD glyphs. Paths are original geometry, not 8-bit pixelarticons. */
internal object IpodIcons {
    val Play: ImageVector by lazy { lcdIcon("LcdPlay", "M8 5v14l11-7z") }
    val Pause: ImageVector by lazy { lcdIcon("LcdPause", "M6 5h4v14H6zm8 0h4v14h-4z") }
    val PauseSolid: ImageVector by lazy { lcdIcon("LcdPauseSolid", "M6 5h4v14H6zm8 0h4v14h-4z") }
    val Stop: ImageVector by lazy { lcdIcon("LcdStop", "M6 6h12v12H6z") }
    val SkipNext: ImageVector by lazy { lcdIcon("LcdSkipNext", "M6 18V6l8.5 6zm10.5-12H18v12h-1.5z") }
    val SkipPrevious: ImageVector by lazy { lcdIcon("LcdSkipPrevious", "M6 6h1.5v12H6zm3.5 6l8.5 6V6z") }
    val Search: ImageVector by lazy {
        lcdIcon("LcdSearch", "M15.5 14h-.79l-.28-.27A6.47 6.47 0 0 0 16 9.5 6.5 6.5 0 1 0 9.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14")
    }
    val Close: ImageVector by lazy {
        lcdIcon("LcdClose", "M19 6.41 17.59 5 12 10.59 6.41 5 5 6.41 10.59 12 5 17.59 6.41 19 12 13.41 17.59 19 19 17.59 13.41 12z")
    }
    val Check: ImageVector by lazy {
        lcdIcon("LcdCheck", "M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z")
    }
    val ArrowLeft: ImageVector by lazy {
        lcdIcon("LcdArrowLeft", "M20 11H7.83l5.59-5.59L12 4l-8 8 8 8 1.41-1.41L7.83 13H20z")
    }
    val ChevronRight: ImageVector by lazy {
        lcdIcon("LcdChevronRight", "M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z")
    }
    val Volume: ImageVector by lazy {
        lcdIcon("LcdVolume", "M3 9v6h4l5 5V4L7 9H3zm13.5 3c0-1.77-1.02-3.29-2.5-4.03v8.05c1.48-.73 2.5-2.25 2.5-4.02zM14 3.23v2.06c2.89.86 5 3.54 5 6.71s-2.11 5.85-5 6.71v2.06c4.01-.91 7-4.49 7-8.77s-2.99-7.86-7-8.77z")
    }
    val ChevronDown: ImageVector by lazy {
        lcdIcon("LcdChevronDown", "M16.59 8.59 12 13.17 7.41 8.59 6 10l6 6 6-6z")
    }
    val Download: ImageVector by lazy {
        lcdIcon("LcdDownload", "M5 20h14v-2H5zM19 9h-4V3H9v6H5l7 7 7-7z")
    }
    val Loader: ImageVector by lazy {
        lcdIcon("LcdLoader", "M12 4a8 8 0 1 1-8 8h2.2A5.8 5.8 0 1 0 12 6.2z")
    }
    val Music: ImageVector by lazy {
        lcdIcon("LcdMusic", "M12 3v10.55A4 4 0 1 0 14 17V7h4V3z")
    }
    val Heart: ImageVector by lazy {
        lcdIcon("LcdHeart", "M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54z")
    }
    val Clock: ImageVector by lazy {
        lcdIcon("LcdClock", "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm1 11h-1.5V7H13v4.2l3.4 2.02-.75 1.23z")
    }
    val Lock: ImageVector by lazy {
        lcdIcon("LcdLock", "M18 8h-1V6A5 5 0 0 0 7 6v2H6a2 2 0 0 0-2 2v10a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V10a2 2 0 0 0-2-2zM9 6a3 3 0 0 1 6 0v2H9zm3 11a2 2 0 1 1 0-4 2 2 0 0 1 0 4z")
    }
    val Server: ImageVector by lazy {
        lcdIcon("LcdServer", "M4 1h16a1 1 0 0 1 1 1v6H3V2a1 1 0 0 1 1-1zm-1 9h18v6H3zm0 8h18v5a1 1 0 0 1-1 1H4a1 1 0 0 1-1-1zm4-15.5a1 1 0 1 0 0 2 1 1 0 0 0 0-2zm0 8a1 1 0 1 0 0 2 1 1 0 0 0 0-2zm0 8a1 1 0 1 0 0 2 1 1 0 0 0 0-2z")
    }
    val Eye: ImageVector by lazy {
        lcdIcon("LcdEye", "M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5C21.27 7.61 17 4.5 12 4.5zM12 17a5 5 0 1 1 0-10 5 5 0 0 1 0 10zm0-8a3 3 0 1 0 0 6 3 3 0 0 0 0-6z")
    }
    val EyeOff: ImageVector by lazy {
        lcdIcon("LcdEyeOff", "M12 7a5 5 0 0 1 5 5 4.8 4.8 0 0 1-.17 1.27l1.46 1.46A9.9 9.9 0 0 0 23 12C21.27 7.61 17 4.5 12 4.5a10.7 10.7 0 0 0-3.3.52l1.55 1.55A4.8 4.8 0 0 1 12 7zM2.81 2.81 1.39 4.22l2.27 2.27A10.9 10.9 0 0 0 1 12c1.73 4.39 6 7.5 11 7.5 1.55 0 3.03-.3 4.38-.84l2.4 2.4 1.41-1.41zM12 17a5 5 0 0 1-5-5c0-.64.13-1.26.36-1.82l1.55 1.55A3 3 0 0 0 12 15a3 3 0 0 0 2.27-.98l1.55 1.55A4.9 4.9 0 0 1 12 17z")
    }
    val Login: ImageVector by lazy {
        lcdIcon("LcdLogin", "M11 7 9.6 8.4 12.2 11H2v2h10.2l-2.6 2.6L11 17l5-5zm9 12h-8v2h8a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2h-8v2h8z")
    }
    val Logout: ImageVector by lazy {
        lcdIcon("LcdLogout", "M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h8v-2H4z")
    }
    val SquareAlert: ImageVector by lazy {
        lcdIcon("LcdSquareAlert", "M1 21h22L12 2 1 21zm12-3h-2v-2h2zm0-4h-2v-4h2z")
    }
    val WarningDiamond: ImageVector by lazy {
        lcdIcon("LcdWarningDiamond", "M12 2 1 21h22L12 2zm1 14h-2v2h2zm0-6h-2v4h2z")
    }
    val InfoBox: ImageVector by lazy {
        lcdIcon("LcdInfoBox", "M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20zm1 15h-2v-6h2zm0-8h-2V7h2z")
    }
    val User: ImageVector by lazy {
        lcdIcon("LcdUser", "M12 12a4 4 0 1 0-4-4 4 4 0 0 0 4 4zm0 2c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z")
    }
    val Plus: ImageVector by lazy { lcdIcon("LcdPlus", "M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6z") }
    val Minus: ImageVector by lazy { lcdIcon("LcdMinus", "M19 13H5v-2h14z") }
    val MoreVertical: ImageVector by lazy {
        lcdIcon("LcdMoreVertical", "M12 8a2 2 0 1 0-2-2 2 2 0 0 0 2 2zm0 2a2 2 0 1 0 2 2 2 2 0 0 0-2-2zm0 6a2 2 0 1 0 2 2 2 2 0 0 0-2-2z")
    }
    val Refresh: ImageVector by lazy {
        lcdIcon("LcdRefresh", "M17.65 6.35A8 8 0 1 0 19.73 14h-2.08A6 6 0 1 1 12 6a5.9 5.9 0 0 1 4.24 1.76L13 11h8V3z")
    }
    val Sliders: ImageVector by lazy {
        lcdIcon("LcdSliders", "M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6zM7 9v2H3v2h4v2h2V9zm14 4v-2H11v2zm-6-4h2V7h4V5h-4V3h-2z")
    }
    val Grid2x2: ImageVector by lazy {
        lcdIcon("LcdGrid2x2", "M3 3h8v8H3zm10 0h8v8h-8zM3 13h8v8H3zm10 0h8v8h-8z")
    }
    val BulletList: ImageVector by lazy {
        lcdIcon("LcdBulletList", "M4 10.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zm0 6a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3zM7 7h14v2H7zm0 6h14v2H7zm0 6h14v2H7zM4 4.5a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3z")
    }
    val Archive: ImageVector by lazy {
        lcdIcon("LcdArchive", "M20.54 5.23 19.15 3.55A2 2 0 0 0 17.6 3H6.4a2 2 0 0 0-1.55.55L3.46 5.23A2 2 0 0 0 3 6.63V19a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6.63a2 2 0 0 0-.46-1.4zM12 17.5 6.5 12H10v-2h4v2h3.5zM5.12 5l.81-1h12.14l.81 1z")
    }
    val Shuffle: ImageVector by lazy {
        lcdIcon("LcdShuffle", "M10.59 9.17 5.41 4 4 5.41l5.17 5.17zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4zm.33 9.41-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04z")
    }
    val Repeat: ImageVector by lazy {
        lcdIcon("LcdRepeat", "M7 7h10v3l4-4-4-4v3H5v6h2zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2z")
    }
    val RepeatOne: ImageVector by lazy {
        lcdIcon("LcdRepeatOne", "M7 7h10v3l4-4-4-4v3H5v6h2zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2zm-4-2V9h-1l-2 1v1h1.5v4z")
    }
    val Home: ImageVector by lazy { lcdIcon("LcdHome", "M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z") }
    val Trash: ImageVector by lazy {
        lcdIcon("LcdTrash", "M6 19a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V7H6zM19 4h-3.5l-1-1h-5l-1 1H5v2h14z")
    }
    val Pencil: ImageVector by lazy {
        lcdIcon("LcdPencil", "M3 17.25V21h3.75L17.81 9.94l-3.75-3.75zM20.71 7.04a1 1 0 0 0 0-1.41l-2.34-2.34a1 1 0 0 0-1.41 0l-1.83 1.83 3.75 3.75z")
    }
    val ExternalLink: ImageVector by lazy {
        lcdIcon("LcdExternalLink", "M19 19H5V5h7V3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7h-2zM14 3v2h3.59l-9.83 9.83 1.41 1.41L19 6.41V10h2V3z")
    }
    val Note: ImageVector by lazy {
        lcdIcon("LcdNote", "M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8zm-1 7V3.5L18.5 9z")
    }
    val Image: ImageVector by lazy {
        lcdIcon("LcdImage", "M21 19V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5z")
    }
    val Waveform: ImageVector by lazy {
        lcdIcon("LcdWaveform", "M3 10h2v8H3zm4-4h2v16H7zm4 2h2v12h-2zm4-4h2v16h-2zm4 6h2v8h-2z")
    }
    val Wifi: ImageVector by lazy {
        lcdIcon("LcdWifi", "M12 18.5a1.5 1.5 0 1 0 0 3 1.5 1.5 0 0 0 0-3zM12 3C7.31 3 3.07 4.9.2 8l1.61 1.61A12.45 12.45 0 0 1 12 5c3.94 0 7.57 1.62 10.19 4.61L23.8 8C20.93 4.9 16.69 3 12 3zm0 6c-2.62 0-5.04.97-6.9 2.58l1.62 1.62A7.47 7.47 0 0 1 12 11c2.07 0 3.96.84 5.28 2.2l1.62-1.62A9.96 9.96 0 0 0 12 9zm0 6a4 4 0 0 0-2.83 1.17l1.41 1.41a2 2 0 0 1 2.84 0l1.41-1.41A4 4 0 0 0 12 15z")
    }
    val Cloud: ImageVector by lazy {
        lcdIcon("LcdCloud", "M19.35 10.04A7.49 7.49 0 0 0 12 4a7.48 7.48 0 0 0-6.64 4.04A5.99 5.99 0 0 0 6 20h13a5 5 0 0 0 .35-9.96z")
    }
    val CheckDouble: ImageVector by lazy {
        lcdIcon("LcdCheckDouble", "M18 7l-1.41-1.41-6.34 6.34 1.41 1.41zM22.24 5.59 20.83 4.17l-8.17 8.17 1.41 1.41zM.41 13.41 6 19l1.41-1.41L1.83 12z")
    }
    val DragDrop: ImageVector by lazy {
        lcdIcon("LcdDragDrop", "M11 18c0 1.1-.9 2-2 2s-2-.9-2-2 .9-2 2-2 2 .9 2 2zm-2-8c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0-6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm6 4c1.1 0 2-.9 2-2s-.9-2-2-2-2 .9-2 2 .9 2 2 2zm0 2c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2zm0 6c-1.1 0-2 .9-2 2s.9 2 2 2 2-.9 2-2-.9-2-2-2z")
    }
    val BadgeCaptions: ImageVector by lazy {
        lcdIcon("LcdBadgeCaptions", "M19 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2zm-8 7H9.5v-.5h-2v3h2V13H11v1a1 1 0 0 1-1 1H7a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1zm7 0h-1.5v-.5h-2v3h2V13H18v1a1 1 0 0 1-1 1h-3a1 1 0 0 1-1-1v-4a1 1 0 0 1 1-1h3a1 1 0 0 1 1 1z")
    }
    val BadgeHd: ImageVector by lazy {
        lcdIcon("LcdBadgeHd", "M19 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2V5a2 2 0 0 0-2-2zM11 15H9.5v-2h-2v2H6V9h1.5v2.5h2V9H11zm7-1c0 .55-.45 1-1 1h-4V9h4c.55 0 1 .45 1 1zm-1.5-.5v-3h-2v3z")
    }
    val ListBox: ImageVector by lazy {
        lcdIcon("LcdListBox", "M3 13h2v-2H3zm0 4h2v-2H3zm0-8h2V7H3zm4 4h14v-2H7zm0 4h14v-2H7zM7 7v2h14V7z")
    }
    val SortHorizontal: ImageVector by lazy {
        lcdIcon("LcdSortHorizontal", "M3 18h6v-2H3zM3 6v2h18V6zm0 7h12v-2H3z")
    }
    val Filter: ImageVector by lazy {
        lcdIcon("LcdFilter", "M10 18h4v-2h-4zM3 6v2h18V6zm3 7h12v-2H6z")
    }
    val Undo: ImageVector by lazy {
        lcdIcon("LcdUndo", "M12.5 8c-2.65 0-5.05.99-6.9 2.6L2 7v9h9l-3.62-3.62A8 8 0 0 1 20 16h2c0-5.5-4.48-10-10-10-.17 0-.33 0-.5.02z")
    }
    val SpeedSlow: ImageVector by lazy {
        lcdIcon("LcdSpeedSlow", "M12 2a10 10 0 1 0 10 10h-2A8 8 0 1 1 12 4zm1 5h-2v6l4.25 2.52.75-1.23L13 12.07z")
    }
    val SpeedMedium: ImageVector by lazy {
        lcdIcon("LcdSpeedMedium", "M12 2a10 10 0 1 0 10 10h-2A8 8 0 1 1 12 4zm4.24 6.24-1.41 1.41A4 4 0 0 0 8 12h2a2 2 0 0 1 3.41-1.41z")
    }
    val SpeedFast: ImageVector by lazy {
        lcdIcon("LcdSpeedFast", "M12 2a10 10 0 1 0 10 10h-2A8 8 0 1 1 12 4zm5 8h-5V5h2v3h3z")
    }
}

@Composable
internal fun chromeIcon(icon: ImageVector): ImageVector =
    if (isIpodChrome()) lcdGlyph(icon) else icon

internal fun lcdGlyph(icon: ImageVector): ImageVector = when (icon) {
    PixelIcons.Play -> IpodIcons.Play
    PixelIcons.Pause -> IpodIcons.Pause
    PixelIcons.PauseSolid -> IpodIcons.PauseSolid
    PixelIcons.Stop -> IpodIcons.Stop
    PixelIcons.SkipNext -> IpodIcons.SkipNext
    PixelIcons.SkipPrevious -> IpodIcons.SkipPrevious
    PixelIcons.Search -> IpodIcons.Search
    PixelIcons.Close -> IpodIcons.Close
    PixelIcons.Check -> IpodIcons.Check
    PixelIcons.ArrowLeft -> IpodIcons.ArrowLeft
    PixelIcons.ChevronRight -> IpodIcons.ChevronRight
    PixelIcons.ChevronDown -> IpodIcons.ChevronDown
    PixelIcons.Download -> IpodIcons.Download
    PixelIcons.Loader -> IpodIcons.Loader
    PixelIcons.Music -> IpodIcons.Music
    PixelIcons.Heart -> IpodIcons.Heart
    PixelIcons.Clock -> IpodIcons.Clock
    PixelIcons.Lock -> IpodIcons.Lock
    PixelIcons.Server -> IpodIcons.Server
    PixelIcons.Eye -> IpodIcons.Eye
    PixelIcons.EyeOff -> IpodIcons.EyeOff
    PixelIcons.Login -> IpodIcons.Login
    PixelIcons.Logout -> IpodIcons.Logout
    PixelIcons.SquareAlert -> IpodIcons.SquareAlert
    PixelIcons.WarningDiamond -> IpodIcons.WarningDiamond
    PixelIcons.InfoBox -> IpodIcons.InfoBox
    PixelIcons.User -> IpodIcons.User
    PixelIcons.Plus -> IpodIcons.Plus
    PixelIcons.Minus -> IpodIcons.Minus
    PixelIcons.MoreVertical -> IpodIcons.MoreVertical
    PixelIcons.Refresh -> IpodIcons.Refresh
    PixelIcons.Sliders -> IpodIcons.Sliders
    PixelIcons.Grid2x2 -> IpodIcons.Grid2x2
    PixelIcons.BulletList -> IpodIcons.BulletList
    PixelIcons.Archive -> IpodIcons.Archive
    PixelIcons.Shuffle -> IpodIcons.Shuffle
    PixelIcons.Repeat -> IpodIcons.Repeat
    PixelIcons.RepeatOne -> IpodIcons.RepeatOne
    PixelIcons.Home -> IpodIcons.Home
    PixelIcons.Trash -> IpodIcons.Trash
    PixelIcons.Pencil -> IpodIcons.Pencil
    PixelIcons.ExternalLink -> IpodIcons.ExternalLink
    PixelIcons.Note -> IpodIcons.Note
    PixelIcons.Image -> IpodIcons.Image
    PixelIcons.Waveform -> IpodIcons.Waveform
    PixelIcons.Wifi -> IpodIcons.Wifi
    PixelIcons.Cloud -> IpodIcons.Cloud
    PixelIcons.CheckDouble -> IpodIcons.CheckDouble
    PixelIcons.DragDrop -> IpodIcons.DragDrop
    PixelIcons.BadgeCaptions -> IpodIcons.BadgeCaptions
    PixelIcons.BadgeHd -> IpodIcons.BadgeHd
    PixelIcons.ListBox -> IpodIcons.ListBox
    PixelIcons.SortHorizontal -> IpodIcons.SortHorizontal
    PixelIcons.Filter -> IpodIcons.Filter
    PixelIcons.Undo -> IpodIcons.Undo
    PixelIcons.SpeedSlow -> IpodIcons.SpeedSlow
    PixelIcons.SpeedMedium -> IpodIcons.SpeedMedium
    PixelIcons.SpeedFast -> IpodIcons.SpeedFast
    else -> icon
}

private fun lcdIcon(name: String, vararg paths: String): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    )
    for (d in paths) {
        builder.addPath(
            pathData = PathParser().parsePathString(d).toNodes(),
            fill = SolidColor(Color.Black),
        )
    }
    return builder.build()
}
