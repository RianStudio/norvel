// Norvel’s existing RianStudio 6.2.0 color roles, shared with the web client.
import SwiftUI

public struct RianColors {
    public let primary: Color
    public let onPrimary: Color
    public let background: Color
    public let panel: Color
    public let ink: Color
    public let secondary: Color
    public let success: Color
    public let error: Color

    public static func resolve(dark: Bool, high: Bool) -> RianColors {
        switch (dark, high) {
        case (false, false):
            RianColors(
                primary: srgb(0x856B89),
                onPrimary: srgb(0xFFFFFF),
                background: srgb(0xFFFFFF),
                panel: srgb(0xF3F3F5),
                ink: srgb(0x1A1C1D),
                secondary: srgb(0x44474A),
                success: srgb(0x376934),
                error: srgb(0xBA1A1A)
            )
        case (true, false):
            RianColors(
                primary: srgb(0x987D9B),
                onPrimary: srgb(0x1C1E22),
                background: srgb(0x0C0E10),
                panel: srgb(0x1A1C1D),
                ink: srgb(0xE2E2E4),
                secondary: srgb(0xC4C7CA),
                success: srgb(0x9CD593),
                error: srgb(0xFFB4AB)
            )
        case (false, true):
            RianColors(
                primary: srgb(0x69506D),
                onPrimary: srgb(0xFFFFFF),
                background: srgb(0xFFFFFF),
                panel: srgb(0xF0F0F2),
                ink: srgb(0x000000),
                secondary: srgb(0x000000),
                success: srgb(0x1E511E),
                error: srgb(0x600004)
            )
        case (true, true):
            RianColors(
                primary: srgb(0xBDA0C0),
                onPrimary: srgb(0x1C1E22),
                background: srgb(0x000000),
                panel: srgb(0x1E2022),
                ink: srgb(0xFFFFFF),
                secondary: srgb(0xFFFFFF),
                success: srgb(0xB8F1AD),
                error: srgb(0xFFECE9)
            )
        }
    }

    private static func srgb(_ value: UInt32) -> Color {
        Color(.sRGB, red: Double((value >> 16) & 255) / 255,
              green: Double((value >> 8) & 255) / 255, blue: Double(value & 255) / 255)
    }
}
