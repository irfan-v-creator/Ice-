package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// IceTrack Exact Figma PDF Design System Palette
val FigmaNavy = Color(0xFF10283F)      // 2.2% - Headings, high-emphasis icons
val FigmaTeal = Color(0xFF397D7A)      // 2.3% - Primary action buttons, active accents
val FigmaInk = Color(0xFF152D43)       // 2.1% - Primary bold content, numbers, titles
val FigmaMuted = Color(0xFF667787)     // 3.0% - Secondary labels, dates, unit metadata
val FigmaLine = Color(0xFFE3EAED)      // 4.6% - 1dp borders, dividers, subtle outlines
val FigmaBackground = Color(0xFFF5F8F9)// 50.8% - Scaffold background canvas
val FigmaWhite = Color(0xFFFFFFFF)     // 32.4% - Cards, input fields, navigation bar
val FigmaSoftTeal = Color(0xFFEAF3F1)  // 2.6% - Selected chips, pill badges, highlights
val FigmaAmber = Color(0xFF93651E)     // 0.1% - Warnings, low-stock, due soon (non-decorative)
val FigmaRed = Color(0xFFAC4141)       // 0.1% - Overdue debt, expiry alerts (non-decorative)

// Derived Accessibility Token (Phase 4 WCAG AA):
// FigmaMuted (#667787) has 4.61:1 contrast on #FFFFFF (AA), 4.32:1 on #F5F8F9, and 4.08:1 on #EAF3F1.
// FigmaMutedAccessible (#526271) is darkened directly along the FigmaMuted slate hue
// for WCAG AA normal-text compliance: 6.28:1 on #FFFFFF, 5.88:1 on #F5F8F9, and 5.56:1 on #EAF3F1.
val FigmaMutedAccessible = Color(0xFF526271)

// Backward-compatible alias tokens for seamless integration
val PureWhite = FigmaWhite
val DeepNavy = FigmaNavy
val MutedTeal = FigmaTeal
val SlateGrey = FigmaMuted
val Amber = FigmaAmber
val SoftRed = FigmaRed
val CardSurface = FigmaWhite
val SectionSurface = FigmaBackground
val SubtleBorder = FigmaLine
val TealTint = FigmaSoftTeal
val NavyTint = FigmaSoftTeal
val DarkSlate = FigmaInk
val CharcoalMuted = FigmaMuted
val DeepGreen = FigmaNavy
val SoftGreen = FigmaTeal
val WarmCream = FigmaBackground
val Charcoal = FigmaInk
val MintTint = FigmaSoftTeal
val LightSurface = FigmaWhite
val SurfaceContainer = FigmaBackground
val BorderLight = FigmaLine
