package app.nexsend.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Lucide (v1.49.0 ISC) 24dp 2dp-stroke icon set.
 * Every screen, navigation tab, settings row, and sheet header draws from this single stroke family.
 */
object LucideIcons {
    private val ink = SolidColor(Color.Black)

    private fun lucide(name: String, vararg paths: String): ImageVector =
        ImageVector.Builder(
            name = "Lucide_$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            for (d in paths) {
                addPath(
                    pathData = addPathNodes(d),
                    stroke = ink,
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

    private fun circleD(cx: Float, cy: Float, r: Float): String =
        "M ${cx - r} $cy a $r $r 0 1 0 ${r * 2f} 0 a $r $r 0 1 0 -${r * 2f} 0"

    private fun rectD(x: Float, y: Float, w: Float, h: Float, r: Float = 2f): String =
        if (r <= 0f) "M $x $y h $w v $h h -$w Z"
        else "M ${x + r} $y h ${w - 2 * r} a $r $r 0 0 1 $r $r v ${h - 2 * r} a $r $r 0 0 1 -$r $r h -${w - 2 * r} a $r $r 0 0 1 -$r -$r v -${h - 2 * r} a $r $r 0 0 1 $r -$r Z"

    val Send: ImageVector by lazy {
        lucide(
            "Send",
            "M14.536 21.686a.5.5 0 0 0 .937-.024l6.5-19a.496.496 0 0 0-.635-.635l-19 6.5a.5.5 0 0 0-.024.937l7.93 3.18a2 2 0 0 1 1.112 1.11z",
            "m21.854 2.147-10.94 10.939",
        )
    }

    val ArrowDownWideNarrow: ImageVector by lazy {
        lucide(
            "ArrowDownWideNarrow",
            "m3 16 4 4 4-4",
            "M7 20V4",
            "M11 4h10",
            "M11 8h7",
            "M11 12h4",
        )
    }

    val Download: ImageVector by lazy {
        lucide(
            "Download",
            "M12 15V3",
            "m7 10 5 5 5-5",
            "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
        )
    }

    val Upload: ImageVector by lazy {
        lucide(
            "Upload",
            "M12 3v12",
            "m17 8-5-5-5 5",
            "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4",
        )
    }

    val House: ImageVector by lazy {
        lucide(
            "House",
            "M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8",
            "M3 10a2 2 0 0 1 .709-1.528l7-6a2 2 0 0 1 2.582 0l7 6A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
        )
    }

    val Folder: ImageVector by lazy {
        lucide("Folder", "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z")
    }

    val FolderOpen: ImageVector by lazy {
        lucide("FolderOpen", "m6 14 1.5-2.9A2 2 0 0 1 9.24 10H20a2 2 0 0 1 1.94 2.5l-1.54 6a2 2 0 0 1-1.95 1.5H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H18a2 2 0 0 1 2 2v2")
    }

    val FolderPlus: ImageVector by lazy {
        lucide(
            "FolderPlus",
            "M12 10v6",
            "M9 13h6",
            "M20 20a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.9a2 2 0 0 1-1.69-.9L9.6 3.9A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13a2 2 0 0 0 2 2Z",
        )
    }

    val ArrowLeftRight: ImageVector by lazy {
        lucide(
            "ArrowLeftRight",
            "M8 3 4 7l4 4",
            "M4 7h16",
            "m16 21 4-4-4-4",
            "M20 17H4",
        )
    }

    val TabletSmartphone: ImageVector by lazy {
        lucide(
            "TabletSmartphone",
            rectD(3f, 8f, 10f, 14f, 2f),
            "M5 4a2 2 0 0 1 2-2h12a2 2 0 0 1 2 2v16a2 2 0 0 1-2 2h-2.4",
            "M8 18h.01",
        )
    }

    val Settings: ImageVector by lazy {
        lucide(
            "Settings",
            "M9.671 4.136a2.34 2.34 0 0 1 4.659 0 2.34 2.34 0 0 0 3.319 1.915 2.34 2.34 0 0 1 2.33 4.033 2.34 2.34 0 0 0 0 3.831 2.34 2.34 0 0 1-2.33 4.033 2.34 2.34 0 0 0-3.319 1.915 2.34 2.34 0 0 1-4.659 0 2.34 2.34 0 0 0-3.32-1.915 2.34 2.34 0 0 1-2.33-4.033 2.34 2.34 0 0 0 0-3.831A2.34 2.34 0 0 1 6.35 6.051a2.34 2.34 0 0 0 3.319-1.915",
            circleD(12f, 12f, 3f),
        )
    }

    val Settings2: ImageVector by lazy {
        lucide(
            "Settings2",
            "M14 17H5",
            "M19 7h-9",
            circleD(17f, 17f, 3f),
            circleD(7f, 7f, 3f),
        )
    }

    val Search: ImageVector by lazy {
        lucide("Search", "m21 21-4.34-4.34", circleD(11f, 11f, 8f))
    }

    val Close: ImageVector by lazy {
        lucide("Close", "M18 6 6 18", "m6 6 12 12")
    }

    val Check: ImageVector by lazy {
        lucide("Check", "M20 6 9 17l-5-5")
    }

    val CheckCircle2: ImageVector by lazy {
        lucide("CheckCircle2", circleD(12f, 12f, 10f), "m16 9-5.5 5.5L8 12")
    }

    val ChevronRight: ImageVector by lazy {
        lucide("ChevronRight", "m9 18 6-6-6-6")
    }

    val ChevronLeft: ImageVector by lazy {
        lucide("ChevronLeft", "m15 18-6-6 6-6")
    }

    val ChevronUp: ImageVector by lazy {
        lucide("ChevronUp", "m18 15-6-6-6 6")
    }

    val ChevronDown: ImageVector by lazy {
        lucide("ChevronDown", "m6 9 6 6 6-6")
    }

    val Plus: ImageVector by lazy {
        lucide("Plus", "M5 12h14", "M12 5v14")
    }

    val Minus: ImageVector by lazy {
        lucide("Minus", "M5 12h14")
    }

    val Image: ImageVector by lazy {
        lucide("Image", rectD(3f, 3f, 18f, 18f, 2f), circleD(9f, 9f, 2f), "m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21")
    }

    val Film: ImageVector by lazy {
        lucide(
            "Film",
            rectD(3f, 3f, 18f, 18f, 2f),
            "M7 3v18", "M3 7.5h4", "M3 12h18", "M3 16.5h4", "M17 3v18", "M17 7.5h4", "M17 16.5h4",
        )
    }

    val Headphones: ImageVector by lazy {
        lucide("Headphones", "M3 14h3a2 2 0 0 1 2 2v3a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-7a9 9 0 0 1 18 0v7a2 2 0 0 1-2 2h-1a2 2 0 0 1-2-2v-3a2 2 0 0 1 2-2h3")
    }

    val FileText: ImageVector by lazy {
        lucide(
            "FileText",
            "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z",
            "M14 2v5a1 1 0 0 0 1 1h5",
            "M10 9H8", "M16 13H8", "M16 17H8",
        )
    }

    val File: ImageVector by lazy {
        lucide(
            "File",
            "M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z",
            "M14 2v5a1 1 0 0 0 1 1h5",
        )
    }

    val Files: ImageVector by lazy {
        lucide(
            "Files",
            "M15 2h-4a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h8a2 2 0 0 0 2-2V8",
            "M16.706 2.706A2.4 2.4 0 0 0 15 2v5a1 1 0 0 0 1 1h5a2.4 2.4 0 0 0-.706-1.706z",
            "M5 7a2 2 0 0 0-2 2v11a2 2 0 0 0 2 2h8a2 2 0 0 0 1.732-1",
        )
    }

    val LayoutGrid: ImageVector by lazy {
        lucide(
            "LayoutGrid",
            rectD(3f, 3f, 7f, 7f, 1f),
            rectD(14f, 3f, 7f, 7f, 1f),
            rectD(14f, 14f, 7f, 7f, 1f),
            rectD(3f, 14f, 7f, 7f, 1f),
        )
    }

    val FileArchive: ImageVector by lazy {
        lucide(
            "FileArchive",
            "M13.659 22H18a2 2 0 0 0 2-2V8a2.4 2.4 0 0 0-.706-1.706l-3.588-3.588A2.4 2.4 0 0 0 14 2H6a2 2 0 0 0-2 2v11.5",
            "M14 2v5a1 1 0 0 0 1 1h5",
            "M8 12v-1", "M8 18v-2", "M8 7V6", circleD(8f, 20f, 2f),
        )
    }

    val Lock: ImageVector by lazy {
        lucide("Lock", rectD(3f, 11f, 18f, 11f, 2f), "M7 11V7a5 5 0 0 1 10 0v4")
    }

    val LockOpen: ImageVector by lazy {
        lucide("LockOpen", rectD(3f, 11f, 18f, 11f, 2f), "M7 11V7a5 5 0 0 1 9.9-1")
    }

    val Trash2: ImageVector by lazy {
        lucide("Trash2", "M10 11v6", "M14 11v6", "M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6", "M3 6h18", "M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2")
    }

    val Smartphone: ImageVector by lazy {
        lucide("Smartphone", rectD(5f, 2f, 14f, 20f, 2f), "M12 18h.01")
    }

    val Laptop: ImageVector by lazy {
        lucide(
            "Laptop",
            "M20 16V7a2 2 0 0 0-2-2H6a2 2 0 0 0-2 2v9m16 0H4m16 0 1.28 2.55a1 1 0 0 1-.9 1.45H3.62a1 1 0 0 1-.9-1.45L4 16",
        )
    }
    val Monitor: ImageVector by lazy {
        lucide("Monitor", rectD(2f, 3f, 20f, 14f, 2f), "M8 21L16 21", "M12 17L12 21")
    }

    val Gauge: ImageVector by lazy {
        lucide("Gauge", "m12 14 4-4", "M3.34 19a10 10 0 1 1 17.32 0")
    }

    val Pause: ImageVector by lazy {
        lucide("Pause", rectD(14f, 3f, 5f, 18f, 1f), rectD(5f, 3f, 5f, 18f, 1f))
    }

    val Play: ImageVector by lazy {
        lucide("Play", "M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z")
    }

    val Copy: ImageVector by lazy {
        lucide("Copy", rectD(8f, 8f, 14f, 14f, 2f), "M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2")
    }

    val ClipboardPaste: ImageVector by lazy {
        lucide(
            "ClipboardPaste",
            "M11 14h10",
            "M16 4h2a2 2 0 0 1 2 2v1.344",
            "m17 18 4-4-4-4",
            "M8 4H6a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h12a2 2 0 0 0 1.793-1.113",
            rectD(8f, 2f, 8f, 4f, 1f),
        )
    }

    val Share2: ImageVector by lazy {
        lucide(
            "Share2",
            circleD(18f, 5f, 3f),
            circleD(6f, 12f, 3f),
            circleD(18f, 19f, 3f),
            "M8.59 13.51L15.42 17.49",
            "M15.41 6.51L8.59 10.49",
        )
    }

    val Globe: ImageVector by lazy {
        lucide("Globe", circleD(12f, 12f, 10f), "M12 2a14.5 14.5 0 0 0 0 20 14.5 14.5 0 0 0 0-20", "M2 12h20")
    }

    val Link2: ImageVector by lazy {
        lucide("Link2", "M9 17H7A5 5 0 0 1 7 7h2", "M15 7h2a5 5 0 1 1 0 10h-2", "M8 12h8")
    }

    val ShieldCheck: ImageVector by lazy {
        lucide("ShieldCheck", "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z", "m9 12 2 2 4-4")
    }

    val Scan: ImageVector by lazy {
        lucide("Scan", "M3 7V5a2 2 0 0 1 2-2h2", "M17 3h2a2 2 0 0 1 2 2v2", "M21 17v2a2 2 0 0 1-2 2h-2", "M7 21H5a2 2 0 0 1-2-2v-2")
    }

    val QrCode: ImageVector by lazy {
        lucide(
            "QrCode",
            rectD(3f, 3f, 5f, 5f, 1f),
            rectD(16f, 3f, 5f, 5f, 1f),
            rectD(3f, 16f, 5f, 5f, 1f),
            "M21 16h-3a2 2 0 0 0-2 2v3",
            "M21 21v.01", "M12 7v3a2 2 0 0 1-2 2H7", "M3 12h.01", "M12 3h.01",
            "M12 16v.01", "M16 12h1", "M21 12v.01", "M12 21v-1",
        )
    }

    val Camera: ImageVector by lazy {
        lucide("Camera", "M13.997 4a2 2 0 0 1 1.76 1.05l.486.9A2 2 0 0 0 18.003 7H20a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2h1.997a2 2 0 0 0 1.759-1.048l.489-.904A2 2 0 0 1 10.004 4z", circleD(12f, 13f, 3f))
    }

    val ListRows: ImageVector by lazy {
        lucide("List", "M3 5h.01", "M3 12h.01", "M3 19h.01", "M8 5h13", "M8 12h13", "M8 19h13")
    }

    val RotateCw: ImageVector by lazy {
        lucide("RotateCw", "M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8", "M21 3v5h-5")
    }

    val EllipsisVertical: ImageVector by lazy {
        lucide("EllipsisVertical", circleD(12f, 12f, 1f), circleD(12f, 5f, 1f), circleD(12f, 19f, 1f))
    }

    val Ellipsis: ImageVector by lazy {
        lucide("Ellipsis", circleD(12f, 12f, 1f), circleD(19f, 12f, 1f), circleD(5f, 12f, 1f))
    }

    val Star: ImageVector by lazy {
        lucide("Star", "M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.123 2.123 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.123 2.123 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.122 2.122 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.122 2.122 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.122 2.122 0 0 0 1.597-1.16z")
    }

    val Pencil: ImageVector by lazy {
        lucide("Pencil", "M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497z", "m15 5 4 4")
    }

    val UserRound: ImageVector by lazy {
        lucide("UserRound", circleD(12f, 8f, 5f), "M20 21a8 8 0 0 0-16 0")
    }

    val Users: ImageVector by lazy {
        lucide("Users", "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2", circleD(9f, 7f, 4f), "M22 21v-2a4 4 0 0 0-3-3.87", "M16 3.13a4 4 0 0 1 0 7.75")
    }

    val Wifi: ImageVector by lazy {
        lucide("Wifi", "M12 20h.01", "M2 8.82a15 15 0 0 1 20 0", "M5 12.859a10 10 0 0 1 14 0", "M8.5 16.429a5 5 0 0 1 7 0")
    }

    val Bluetooth: ImageVector by lazy {
        lucide("Bluetooth", "m7 7 10 10-5 5V2l5 5L7 17")
    }

    val Zap: ImageVector by lazy {
        lucide("Zap", "M4 14a1 1 0 0 1-.78-1.63l9.9-10.2a.5.5 0 0 1 .86.46l-1.92 6.02A1 1 0 0 0 13 10h7a1 1 0 0 1 .78 1.63l-9.9 10.2a.5.5 0 0 1-.86-.46l1.92-6.02A1 1 0 0 0 11 14z")
    }

    val Sun: ImageVector by lazy {
        lucide("Sun", circleD(12f, 12f, 4f), "M12 2v2", "M12 20v2", "m4.93 4.93 1.41 1.41", "m17.66 17.66 1.41 1.41", "M2 12h2", "M20 12h2", "m6.34 17.66-1.41 1.41", "m19.07 4.93-1.41 1.41")
    }

    val Moon: ImageVector by lazy {
        lucide("Moon", "M20.985 12.486a9 9 0 1 1-9.473-9.472c.405-.022.617.46.402.803a6 6 0 0 0 8.268 8.268c.344-.215.825-.004.803.401")
    }

    val Contrast: ImageVector by lazy {
        lucide("Contrast", circleD(12f, 12f, 10f), "M12 18a6 6 0 0 0 0-12v12z")
    }

    val Palette: ImageVector by lazy {
        lucide("Palette", "M12 22a1 1 0 0 1 0-20 10 9 0 0 1 10 9 5 5 0 0 1-5 5h-2.25a1.75 1.75 0 0 0-1.4 2.8l.3.4a1.75 1.75 0 0 1-1.4 2.8z", circleD(13.5f, 6.5f, 0.5f), circleD(17.5f, 10.5f, 0.5f), circleD(6.5f, 12.5f, 0.5f), circleD(8.5f, 7.5f, 0.5f))
    }

    val Sparkles: ImageVector by lazy {
        lucide("Sparkles", "M11.017 2.814a1 1 0 0 1 1.966 0l1.051 5.558a2 2 0 0 0 1.594 1.594l5.558 1.051a1 1 0 0 1 0 1.966l-5.558 1.051a2 2 0 0 0-1.594 1.594l-1.051 5.558a1 1 0 0 1-1.966 0l-1.051-5.558a2 2 0 0 0-1.594-1.594l-5.558-1.051a1 1 0 0 1 0-1.966l5.558-1.051a2 2 0 0 0 1.594-1.594z", "M20 2v4", "M22 4h-4", circleD(4f, 20f, 2f))
    }

    val SlidersHorizontal: ImageVector by lazy {
        lucide("SlidersHorizontal", "M10 5H3", "M12 19H3", "M14 3v4", "M16 17v4", "M21 12h-9", "M21 19h-5", "M21 5h-7", "M8 10v4", "M8 12H3")
    }

    val Eye: ImageVector by lazy {
        lucide("Eye", "M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0", circleD(12f, 12f, 3f))
    }

    val EyeOff: ImageVector by lazy {
        lucide("EyeOff", "M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49", "M14.084 14.158a3 3 0 0 1-4.242-4.242", "M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143", "m2 2 20 20")
    }

    val TriangleAlert: ImageVector by lazy {
        lucide("TriangleAlert", "m21.73 18-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3", "M12 9v4", "M12 17h.01")
    }

    val Info: ImageVector by lazy {
        lucide("Info", circleD(12f, 12f, 10f), "M12 16v-4", "M12 8h.01")
    }

    val Radio: ImageVector by lazy {
        lucide(
            "Radio",
            circleD(12f, 12f, 2f),
            "M4.93 19.07a10 10 0 0 1 0-14.14",
            "M7.76 16.24a6 6 0 0 1 0-8.48",
            "M16.24 7.76a6 6 0 0 1 0 8.48",
            "M19.07 4.93a10 10 0 0 1 0 14.14",
        )
    }

    val Languages: ImageVector by lazy {
        lucide("Languages", "m5 8 6 6", "m4 14 6-6 2-3", "M2 5h12", "M7 2h1", "m22 22-5-10-5 10", "M14 18h6")
    }

    val ArrowUpRight: ImageVector by lazy {
        lucide("ArrowUpRight", "M7 17 17 7", "M8 7h9v9")
    }

    val ArrowDownLeft: ImageVector by lazy {
        lucide("ArrowDownLeft", "M17 7 7 17", "M16 17H7V8")
    }

    val Key: ImageVector by lazy {
        lucide("Key", circleD(8f, 15f, 4f), "m11 12 9-9", "M16 7l3 3")
    }

    val Bell: ImageVector by lazy {
        lucide("Bell", "M6 8a6 6 0 0 1 12 0c0 7 3 8 3 8H3s3-1 3-8", "M10 20a2 2 0 0 0 4 0")
    }

    val Type: ImageVector by lazy {
        lucide("Type", "M5 6h14", "M12 6v13", "M9 19h6")
    }

    val ExternalLink: ImageVector by lazy {
        lucide("ExternalLink", "M14 4h6v6", "M20 4l-9 9", "M18 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V7a1 1 0 0 1 1-1h5")
    }

    val Github: ImageVector by lazy {
        lucide(
            "Github",
            "M15 22v-4a4.8 4.8 0 0 0-1-3.5c3 0 6-2 6-5.5.08-1.25-.27-2.48-1-3.5.28-1.15.28-2.35 0-3.5 0 0-1 0-3 1.5-2.64-.5-5.36-.5-8 0C6 2 5 2 5 2c-.3 1.15-.3 2.35 0 3.5A5.403 5.403 0 0 0 4 9c0 3.5 3 5.5 6 5.5-.39.49-.68 1.05-.85 1.65-.17.6-.22 1.23-.15 1.85v4",
            "M9 18c-4.51 2-5-2-7-2",
        )
    }

    val Scale: ImageVector by lazy {
        lucide(
            "Scale",
            "m16 16 3-8 3 8c-.87.65-1.92 1-3 1s-2.13-.35-3-1Z",
            "m2 16 3-8 3 8c-.87.65-1.92 1-3 1s-2.13-.35-3-1Z",
            "M7 21h10",
            "M12 3v18",
            "M3 7h2c2 0 5-1 7-2 2 1 5 2 7 2h2",
        )
    }

    val Clock: ImageVector by lazy {
        lucide("Clock", circleD(12f, 12f, 9f), "M12 7v5l3 2")
    }
}
